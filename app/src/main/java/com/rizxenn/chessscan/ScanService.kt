package com.rizxenn.chessscan

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.Toast
import com.rizxenn.chessscan.core.Calibration
import com.rizxenn.chessscan.core.Chess
import com.rizxenn.chessscan.core.Analysis
import com.rizxenn.chessscan.core.AnalysisRouter
import com.rizxenn.chessscan.core.Backend
import com.rizxenn.chessscan.core.RemoteEngine
import com.rizxenn.chessscan.core.Feed
import com.rizxenn.chessscan.core.Position
import com.rizxenn.chessscan.core.Profile
import com.rizxenn.chessscan.core.Recognizer
import com.rizxenn.chessscan.core.Tracker
import com.rizxenn.chessscan.core.UciEngine
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

class ScanService : Service() {
    companion object {
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        private const val CHANNEL = "rizxenn_scan"
        private const val SCAN_INTERVAL_MS = 200L
        private const val HEARTBEAT_MS = 4000L
    }

    private lateinit var wm: WindowManager
    private val main = Handler(Looper.getMainLooper())
    private var worker: HandlerThread? = null
    private var workerHandler: Handler? = null

    private var projection: MediaProjection? = null
    private var capture: ScreenCapture? = null
    private var frame: FrameView? = null
    private var frameParams: WindowManager.LayoutParams? = null
    private var panel: PanelView? = null
    private var panelParams: WindowManager.LayoutParams? = null

    private var engine: UciEngine? = null
    private var router: AnalysisRouter? = null
    private var sched: ScheduledExecutorService? = null
    @Volatile private var currentPos: Position? = null
    @Volatile private var lastClean = 0L
    @Volatile private var refreshPending = false
    private val tracker = Tracker()
    private var profile: Profile? = null
    private var profileSlot = 1
    private var strengthIdx = 1
    private var analyzeOpponent = false
    private var showArrow = true

    @Volatile private var scanning = false
    @Volatile private var busy = false
    @Volatile private var calibrating = false
    private var baseBox: FloatArray? = null   // kotak papan di koordinat layar
    private var fineBox: FloatArray? = null   // hasil penyelarasan halus terakhir
    private var scanCount = 0
    private var unreadable = 0
    private var started = false
    private var lastText = ""

    override fun onBind(intent: Intent?): IBinder? = null

    // ------------------------------------------------------------------ siklus hidup

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null || started) return START_NOT_STICKY
        started = true
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        startAsForeground()
        val code = intent.getIntExtra(EXTRA_CODE, 0)
        @Suppress("DEPRECATION")
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(EXTRA_DATA, Intent::class.java)
        else intent.getParcelableExtra(EXTRA_DATA)
        if (data == null) {
            toast("Izin rekam layar tidak diterima")
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val proj = mpm.getMediaProjection(code, data)
            proj.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    main.post { stopSelf() }
                }
            }, main)
            projection = proj
            capture = ScreenCapture(proj)
        } catch (e: Exception) {
            toast("Gagal memulai tangkap layar: ${e.message}")
            stopSelf()
            return START_NOT_STICKY
        }
        val wt = HandlerThread("rizxenn-worker")
        wt.start()
        worker = wt
        workerHandler = Handler(wt.looper)
        loadSettings()
        profile = loadProfile(profileSlot)
        addOverlays()
        workerHandler?.post { startEngine() }
        refreshLabels()
        setStatus(if (profile == null) "Profil kosong. Buka papan di posisi awal lalu tekan KALIBRASI." else "Siap. Pas-kan kotak (ATUR) lalu tekan ON.")
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scanning = false
        try { frame?.let { wm.removeView(it) } } catch (_: Exception) {}
        try { panel?.let { wm.removeView(it) } } catch (_: Exception) {}
        frame = null
        panel = null
        router?.cancel()
        engine?.shutdown()
        sched?.shutdownNow()
        capture?.release()
        try { projection?.stop() } catch (_: Exception) {}
        worker?.quitSafely()
        super.onDestroy()
    }

    private fun startAsForeground() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "RIZXENN Scan", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, CHANNEL)
            .setContentTitle("RIZXENN Scan aktif")
            .setContentText("Analisis papan catur berjalan")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        else startForeground(1, n)
    }

    // ------------------------------------------------------------------ pengaturan

    private fun prefs() = getSharedPreferences("scan", Context.MODE_PRIVATE)

    private fun loadSettings() {
        val p = prefs()
        profileSlot = p.getInt("slot", 1).coerceIn(1, 3)
        strengthIdx = Config.timeIdx(this)
        analyzeOpponent = p.getBoolean("opp", false)
        showArrow = p.getBoolean("arrow", true)
    }

    private fun saveSettings() {
        prefs().edit().putInt("slot", profileSlot).putInt("mt_idx", strengthIdx)
            .putBoolean("opp", analyzeOpponent).putBoolean("arrow", showArrow).apply()
    }

    private fun saveBox(box: FloatArray) {
        prefs().edit().putFloat("box_l", box[0]).putFloat("box_t", box[1])
            .putFloat("box_r", box[2]).putFloat("box_b", box[3]).apply()
    }

    private fun loadBox(): FloatArray? {
        val p = prefs()
        if (!p.contains("box_l")) return null
        val b = floatArrayOf(p.getFloat("box_l", 0f), p.getFloat("box_t", 0f),
            p.getFloat("box_r", 0f), p.getFloat("box_b", 0f))
        return if (b[2] - b[0] > 100f && b[3] - b[1] > 100f) b else null
    }

    private fun loadProfile(slot: Int): Profile? = Profile.parse(prefs().getString("profile_$slot", null))

    private fun toast(msg: String) {
        main.post { Toast.makeText(applicationContext, msg, Toast.LENGTH_LONG).show() }
    }

    // ------------------------------------------------------------------ overlay

    private fun addOverlays() {
        val fv = FrameView(this)
        val fp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        )
        fp.gravity = Gravity.TOP or Gravity.START
        if (Build.VERSION.SDK_INT >= 28) {
            fp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        wm.addView(fv, fp)
        frame = fv
        frameParams = fp

        val pv = PanelView(this)
        val d = resources.displayMetrics.density
        val pp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        )
        pp.gravity = Gravity.TOP or Gravity.START
        pp.x = (8 * d).toInt()
        pp.y = (60 * d).toInt()
        wm.addView(pv, pp)
        panel = pv
        panelParams = pp

        // seret panel lewat teks status; ketuk = lipat/buka
        var downX = 0f
        var downY = 0f
        var startPx = 0
        var startPy = 0
        var moved = false
        pv.header.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startPx = pp.x; startPy = pp.y; moved = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (abs(dx) > 8 * d || abs(dy) > 8 * d) moved = true
                    if (moved) {
                        pp.x = startPx + dx.toInt()
                        pp.y = startPy + dy.toInt()
                        try { wm.updateViewLayout(pv, pp) } catch (_: Exception) {}
                    }
                }
                MotionEvent.ACTION_UP -> if (!moved) pv.toggleCollapsed()
            }
            true
        }

        pv.onAtur = { toggleAdjust() }
        pv.onToggle = { if (scanning) stopScanning() else startScanning() }
        pv.onCalibrate = { calibrate() }
        pv.onClose = { stopSelf() }
        pv.onFlip = {
            tracker.toggleOrientation()
            setStatus("Papan dibalik. Menunggu bacaan berikutnya…")
        }
        pv.onArrow = {
            showArrow = !showArrow
            frame?.showArrow = showArrow
            frame?.invalidate()
            saveSettings(); refreshLabels()
        }
        pv.onOpponent = {
            analyzeOpponent = !analyzeOpponent
            saveSettings(); refreshLabels()
            val cur = tracker.current()
            if (scanning && cur != null) onPosition(cur)
        }
        pv.onStrength = {
            strengthIdx = (strengthIdx + 1) % Config.TIME_MS.size
            saveSettings(); refreshLabels()
        }
        pv.onProfile = {
            if (calibrating) {
                setStatus("Tunggu kalibrasi selesai.")
            } else {
                profileSlot = profileSlot % 3 + 1
                profile = loadProfile(profileSlot)
                tracker.reset()
                saveSettings(); refreshLabels()
                setStatus(if (profile == null) "Profil $profileSlot kosong. Kalibrasi di posisi awal." else "Profil $profileSlot dimuat.")
            }
        }
        fv.showArrow = showArrow
        loadBox()?.let { b -> fv.post { fv.setScreenRect(b[0], b[1], b[2], b[3]) } }
    }

    private fun setTouchable(touchable: Boolean) {
        val fp = frameParams ?: return
        val fv = frame ?: return
        fp.flags = if (touchable) fp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        else fp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        try { wm.updateViewLayout(fv, fp) } catch (_: Exception) {}
    }

    private fun toggleAdjust() {
        val fv = frame ?: return
        if (fv.mode == FrameView.Mode.ADJUST) {
            fv.mode = FrameView.Mode.PASS
            setTouchable(false)
            val r = fv.screenRect()
            saveBox(floatArrayOf(r.left, r.top, r.right, r.bottom))
            setStatus("Kotak dikunci.")
        } else {
            if (scanning) stopScanning()
            fv.mode = FrameView.Mode.ADJUST
            setTouchable(true)
            setStatus("Atur kotak: geser, tarik sudut, samakan dengan kisi papan.")
        }
        refreshLabels()
    }

    private fun refreshLabels() {
        main.post {
            val p = panel ?: return@post
            p.btnOn.text = if (scanning) "OFF" else "ON"
            p.setButtonColor(p.btnOn, if (scanning) Ui.RED else Ui.GREEN)
            p.btnArrow.text = if (showArrow) "PANAH ✓" else "PANAH ✗"
            p.setButtonColor(p.btnArrow, if (showArrow) Ui.BLUE else Ui.BTN)
            p.btnOpp.text = if (analyzeOpponent) "LAWAN ✓" else "LAWAN ✗"
            p.setButtonColor(p.btnOpp, if (analyzeOpponent) Ui.BLUE else Ui.BTN)
            p.btnStrength.text = Config.TIME_NAMES[strengthIdx]
            p.btnProfile.text = "PROFIL $profileSlot" + if (profile == null) "*" else ""
            p.btnAtur.text = if (frame?.mode == FrameView.Mode.ADJUST) "KUNCI" else "ATUR"
        }
    }

    private fun setStatus(text: String) {
        lastText = text
        main.post { panel?.setStatus(text) }
    }

    // ------------------------------------------------------------------ engine

    private fun startEngine() {
        val mode = Config.mode(this)
        val sc = Executors.newScheduledThreadPool(1)
        sched = sc
        var localBackend: Backend? = null
        if (mode != Config.MODE_REMOTE) {
            val path = applicationInfo.nativeLibraryDir + "/libstockfish.so"
            if (!File(path).exists()) {
                if (mode == Config.MODE_LOCAL) setStatus("libstockfish.so tidak ada di APK (build Stockfish gagal?)")
            } else {
                val cores = Runtime.getRuntime().availableProcessors().coerceIn(2, 8)
                val e = UciEngine(path, threads = cores, hashMb = 128, multipv = 3)
                if (e.start()) {
                    engine = e
                    localBackend = object : Backend {
                        override val label = "Lokal"
                        override fun start(fen: String, movetime: Int, multipv: Int,
                                           onUpdate: (Analysis) -> Unit, onFail: (String) -> Unit) {
                            e.analyse(fen, movetime, onUpdate)
                        }
                        override fun cancel() = e.cancel()
                    }
                } else if (mode == Config.MODE_LOCAL) {
                    setStatus("Stockfish gagal jalan: ${e.error}")
                }
            }
        }
        var remoteBackend: Backend? = null
        if (mode != Config.MODE_LOCAL) {
            val re = RemoteEngine(Config.url(this), Config.apiKey(this))
            remoteBackend = object : Backend {
                @Volatile private var h: RemoteEngine.Handle? = null
                override val label = "Railway"
                override fun start(fen: String, movetime: Int, multipv: Int,
                                   onUpdate: (Analysis) -> Unit, onFail: (String) -> Unit) {
                    h?.cancel()
                    h = re.analyse(fen, movetime, multipv, onUpdate, onFail)
                }
                override fun cancel() { h?.cancel() }
            }
        }
        if (remoteBackend == null && localBackend == null) {
            setStatus("Tidak ada mesin yang siap. Cek pengaturan.")
            return
        }
        val r = AnalysisRouter(remoteBackend, localBackend, sc)
        r.onResult = { a -> onAnalysis(a) }
        r.onNotice = { n -> setStatus(n) }
        router = r
    }

    // ------------------------------------------------------------------ geometri layar

    private fun screenSize(): Point {
        val dm = getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val display = dm.getDisplay(Display.DEFAULT_DISPLAY)
        val pt = Point()
        @Suppress("DEPRECATION")
        display.getRealSize(pt)
        return pt
    }

    private fun ensureCapture(): ScreenCapture? {
        val cap = capture ?: return null
        val s = screenSize()
        cap.ensure(s.x, s.y, resources.displayMetrics.densityDpi)
        return cap
    }

    /** Ambil potongan layar yang memuat [box] ditambah margin. */
    private fun grabAround(cap: ScreenCapture, box: FloatArray): RegionPixels? {
        val m = 0.14f * (box[2] - box[0])
        return cap.grab(floor(box[0] - m).toInt(), floor(box[1] - m).toInt(),
            floor(box[2] + m).toInt() + 1, floor(box[3] + m).toInt() + 1)
    }

    // ------------------------------------------------------------------ kalibrasi

    private fun calibrate() {
        val fv = frame ?: return
        val pv = panel ?: return
        val cap = ensureCapture() ?: return
        // Jangan tolak hanya karena scanning jalan: busy dipakai scanRunnable tiap
        // 200ms, jadi menekan KALIBRASI saat ON hampir selalu kena. Hentikan
        // scanning, lalu antre kalibrasi di workerHandler yang sama — tugas ini
        // jalan setelah scan yang sedang berjalan selesai, bukan ditolak.
        if (calibrating) { setStatus("Kalibrasi sedang jalan…"); return }
        calibrating = true
        if (scanning) stopScanning()
        val rect = fv.screenRect()
        val rough = floatArrayOf(rect.left, rect.top, rect.right, rect.bottom)
        setStatus("Kalibrasi… jangan sentuh layar")
        fv.suppressAll = true
        fv.invalidate()
        pv.alpha = 0f
        val c0 = cap.frameCounter
        val posted = workerHandler?.post {
            busy = true
            try {
                cap.waitForFrameAfter(c0, 600)
                try { Thread.sleep(60) } catch (_: InterruptedException) {}
                val scr = screenSize()
                val reg = cap.grab(0, 0, scr.x, scr.y)
                main.post { fv.suppressAll = false; fv.invalidate(); pv.alpha = 1f }
                if (reg == null) { setStatus("Belum ada gambar layar. Coba lagi."); return@post }
                // Coba kotak pengguna dulu, lalu cari papan di seluruh layar:
                // kotak bawaan sering tidak pas (papan selebar layar, posisi beda tiap aplikasi).
                val candidates = ArrayList<FloatArray>()
                candidates.add(rough)
                val minDim = minOf(scr.x, scr.y).toFloat()
                for (frac in floatArrayOf(1.0f, 0.96f, 0.92f, 0.88f, 0.84f)) {
                    val size = minDim * frac
                    val x0 = (scr.x - size) / 2f
                    var y0 = 0f
                    while (y0 + size <= scr.y + 1f) {
                        candidates.add(floatArrayOf(x0, y0, x0 + size, y0 + size))
                        y0 += size / 16f
                    }
                }
                var cal: Calibration? = null
                var fine: FloatArray? = null
                var lastError: String? = null
                for (cand in candidates) {
                    val local = floatArrayOf(cand[0] - reg.x0, cand[1] - reg.y0, cand[2] - reg.x0, cand[3] - reg.y0)
                    val w = local[2] - local[0]
                    val grid = Recognizer.gridFit(reg.px, reg.w, reg.h, local)
                    val f = Recognizer.refineBox(reg.px, reg.w, reg.h, grid, w * 0.015f, 3)
                    val px = Recognizer.resample(reg.px, reg.w, reg.h, f[0], f[1], f[2], f[3])
                    val res = Recognizer.calibrate(px)
                    if (res.calibration != null) { cal = res.calibration; fine = f; break }
                    lastError = res.error
                }
                if (cal == null || fine == null) {
                    setStatus((lastError ?: "Kalibrasi gagal") +
                        " Kalibrasi hanya bisa di posisi awal permainan; kalau profil sudah ada, langsung tekan ON saja.")
                    return@post
                }
                prefs().edit().putString("profile_$profileSlot", cal.profile.serialize()).apply()
                profile = cal.profile
                tracker.setOrientation(cal.flipped)
                val sb = floatArrayOf(fine[0] + reg.x0, fine[1] + reg.y0, fine[2] + reg.x0, fine[3] + reg.y0)
                baseBox = sb
                fineBox = null
                saveBox(sb)
                main.post { fv.setScreenRect(sb[0], sb[1], sb[2], sb[3]) }
                refreshLabels()
                setStatus("Kalibrasi OK (profil $profileSlot, ${if (cal.flipped) "hitam" else "putih"} di bawah). Tekan ON.")
            } catch (e: Throwable) {
                setStatus("Kalibrasi error: ${e.message}")
            } finally {
                busy = false
                calibrating = false
                main.post { fv.suppressAll = false; fv.invalidate(); pv.alpha = 1f }
            }
        } ?: false
        if (!posted) {
            calibrating = false
            fv.suppressAll = false; fv.invalidate(); pv.alpha = 1f
            setStatus("Kalibrasi gagal dimulai. Coba lagi.")
        }
    }

    // ------------------------------------------------------------------ pemindaian

    private fun startScanning() {
        val fv = frame ?: return
        if (calibrating) { setStatus("Tunggu kalibrasi selesai, lalu tekan ON."); return }
        if (profile == null) {
            setStatus("Profil kosong. Buka papan di posisi awal lalu tekan KALIBRASI.")
            return
        }
        if (router == null) {
            setStatus("Mesin belum siap: ${lastText}")
        }
        if (fv.mode == FrameView.Mode.ADJUST) {
            fv.mode = FrameView.Mode.PASS
            setTouchable(false)
        }
        val rect = fv.screenRect()
        baseBox = floatArrayOf(rect.left, rect.top, rect.right, rect.bottom)
        fineBox = null
        unreadable = 0
        tracker.reset()
        scanning = true
        refreshLabels()
        setStatus("Memindai papan…")
        workerHandler?.post(scanRunnable)
    }

    private fun stopScanning() {
        scanning = false
        router?.cancel()
        currentPos = null
        main.post {
            frame?.clearArrows(); frame?.borderColor = Color.rgb(0, 200, 255)
            panel?.clearLines(); panel?.setDot(Ui.ACCENT); panel?.setSummary("Berhenti")
        }
        refreshLabels()
        setStatus("Pemindaian berhenti.")
    }

    private val scanRunnable = object : Runnable {
        override fun run() {
            if (!scanning) return
            if (!busy) {
                busy = true
                try {
                    scanOnce()
                } catch (e: Throwable) {
                    setStatus("Error: ${e.message}")
                } finally {
                    busy = false
                }
            }
            if (scanning) workerHandler?.postDelayed(this, SCAN_INTERVAL_MS)
        }
    }

    private fun scanOnce() {
        val cap = ensureCapture() ?: return
        val base = baseBox ?: return
        val prof = profile ?: return
        val fv = frame ?: return
        var reg = grabAround(cap, base) ?: run { setStatus("Menunggu gambar layar…"); return }
        scanCount++
        var result = readRegion(prof, reg, base, fineBox == null || scanCount % 8 == 0)
        if (result.unknown > 0) result = readRegion(prof, reg, base, true)

        // Petak yang tertutup panah kita sendiri tidak dibaca: dianggap sama seperti papan stabil.
        // Kalau petak lain berubah (atau sudah lama tidak dicek), sembunyikan panah sebentar dan baca ulang yang bersih.
        var needClean = false
        if (fv.showArrow && fv.hasArrows()) {
            val st = tracker.stableScreen()
            if (st != null) {
                val covered = fv.coveredCells()
                val masked = result.cells.copyOf()
                var outside = false
                for (i in 0 until 64) {
                    // sel 'x' (mis. sorotan langkah terakhir) bukan bukti papan berubah
                    if (covered[i]) masked[i] = st[i] else if (masked[i] != 'x' && masked[i] != st[i]) outside = true
                }
                val now = System.currentTimeMillis()
                if (outside || now - lastClean > HEARTBEAT_MS) needClean = true
                else result = Reading(masked, 0)
            }
        }
        if (needClean) lastClean = System.currentTimeMillis()

        // panah kita sendiri bisa menutupi bidak: sembunyikan sebentar lalu baca ulang
        if ((needClean || result.unknown > 0) && fv.showArrow && fv.hasArrows()) {
            val c0 = cap.frameCounter
            main.post { fv.suppressArrow = true; fv.invalidate() }
            try {
                cap.waitForFrameAfter(c0, 400)
                try { Thread.sleep(40) } catch (_: InterruptedException) {}
                reg = grabAround(cap, base) ?: reg
                result = readRegion(prof, reg, base, true)
            } finally {
                main.post { fv.suppressArrow = false; fv.invalidate() }
            }
        }

        when (val f = tracker.feed(result.cells)) {
            is Feed.Unreadable -> {
                unreadable++
                if (unreadable == 2) {
                    // papan sedang berubah tapi belum terbaca: panah lama sudah tidak berlaku
                    currentPos = null
                    refreshPending = true
                    router?.cancel()
                    main.post { fv.clearArrows(); panel?.clearLines(); panel?.setSummary("Membaca papan…") }
                }
                if (unreadable == 3) setStatus("Papan tidak terbaca. Cek kotak (ATUR) atau kalibrasi ulang.")
                main.post { fv.borderColor = Color.rgb(230, 70, 70); panel?.setDot(Ui.RED) }
                if (unreadable % 6 == 5) refit(reg, base)
            }
            is Feed.Unstable -> {
                // papan terdeteksi berubah: panah lama sudah basi. Bersihkan sekarang agar scan
                // berikutnya tidak ter-mask panah sendiri (kalau tidak, bacaan ter-mask = papan
                // lama menghapus pending Tracker dan posisi baru tidak pernah diterima).
                // Analisis lama dibatalkan agar tidak menggambar ulang panah basi; kalau ternyata
                // papan kembali ke posisi stabil, NoChange menganalisis ulang (refreshPending).
                if (fv.hasArrows() || currentPos != null) {
                    currentPos = null
                    refreshPending = true
                    router?.cancel()
                    main.post { fv.clearArrows(); panel?.clearLines(); panel?.setSummary("Membaca papan…") }
                }
            }
            is Feed.NoChange -> {
                unreadable = 0
                if (refreshPending) {
                    refreshPending = false
                    tracker.current()?.let { onPosition(it) }
                }
                main.post { fv.borderColor = Color.rgb(60, 210, 120); panel?.setDot(Ui.GREEN) }
            }
            is Feed.Changed -> {
                unreadable = 0
                main.post { fv.borderColor = Color.rgb(60, 210, 120); panel?.setDot(Ui.GREEN) }
                onPosition(f.position)
            }
        }
    }

    private class Reading(val cells: CharArray, val unknown: Int)

    private fun readRegion(prof: Profile, reg: RegionPixels, base: FloatArray, refine: Boolean): Reading {
        val local = floatArrayOf(base[0] - reg.x0, base[1] - reg.y0, base[2] - reg.x0, base[3] - reg.y0)
        val w = local[2] - local[0]
        val prev = fineBox
        val fine = if (!refine && prev != null) {
            floatArrayOf(prev[0] - reg.x0, prev[1] - reg.y0, prev[2] - reg.x0, prev[3] - reg.y0)
        } else {
            val f = Recognizer.refineBox(reg.px, reg.w, reg.h, local, w * 0.01f, 2)
            fineBox = floatArrayOf(f[0] + reg.x0, f[1] + reg.y0, f[2] + reg.x0, f[3] + reg.y0)
            f
        }
        val px = Recognizer.resample(reg.px, reg.w, reg.h, fine[0], fine[1], fine[2], fine[3])
        val r = Recognizer.read(prof, px)
        return Reading(r.cells, r.unknown)
    }

    /** Kotak bergeser jauh: cari ulang kisi papan di sekitar kotak lama. */
    private fun refit(reg: RegionPixels, base: FloatArray) {
        val local = floatArrayOf(base[0] - reg.x0, base[1] - reg.y0, base[2] - reg.x0, base[3] - reg.y0)
        val g = Recognizer.gridFit(reg.px, reg.w, reg.h, local)
        if (abs(g[2] - g[0] - (local[2] - local[0])) < 0.15f * (local[2] - local[0])) {
            baseBox = floatArrayOf(g[0] + reg.x0, g[1] + reg.y0, g[2] + reg.x0, g[3] + reg.y0)
            fineBox = null
        }
    }

    // ------------------------------------------------------------------ analisis

    private fun onPosition(pos: Position) {
        refreshPending = false
        currentPos = null
        main.post { frame?.clearArrows(); panel?.clearLines() }
        val r = router
        if (r == null) { setStatus("Mesin belum siap"); return }
        val myTurn = pos.stm == pos.myColor
        if (!myTurn && !analyzeOpponent) {
            r.cancel()
            setStatus("Giliran lawan…")
            main.post { panel?.setSummary("Giliran lawan") }
            return
        }
        currentPos = pos
        setStatus("Menganalisis…")
        main.post { panel?.setSummary("Menganalisis…") }
        r.analyse(pos.fen, Config.TIME_MS[strengthIdx], 3)
    }

    /** "e2e4" -> "e2-e4" (atau "e2xe4" kalau menangkap); rokade dan promosi diberi bentuk yang mudah dibaca. */
    private fun fmtMove(pos: Position, uci: String): String {
        if (uci.length < 4) return uci
        val from = uci.substring(0, 2)
        val to = uci.substring(2, 4)
        val fi = Tracker.parseSquare(from)
        val piece = if (fi in 0..63) pos.board[fi] else ' '
        if (piece == 'K' || piece == 'k') {
            if (from == "e1" && to == "g1" || from == "e8" && to == "g8") return "O-O"
            if (from == "e1" && to == "c1" || from == "e8" && to == "c8") return "O-O-O"
        }
        val promo = if (uci.length > 4) " =" + uci[4].uppercaseChar() else ""
        val cap = fi in 0..63 && Tracker.parseSquare(to) in 0..63 && pos.board[Tracker.parseSquare(to)] != ' '
        return "$from${if (cap) "x" else "-"}$to$promo"
    }

    private fun onAnalysis(a: Analysis) {
        val pos = currentPos ?: return
        val arrows = ArrayList<IntArray>()
        val rows = ArrayList<LineData>()
        for ((i, l) in a.lines.withIndex()) {
            if (i >= 3) break
            val mv = l.move
            if (mv.length < 4) continue
            if (!Chess.isLegalUci(pos.fen, mv)) continue // langkah mustahil (bacaan papan salah): jangan digambar
            val from = Tracker.parseSquare(mv.substring(0, 2))
            val to = Tracker.parseSquare(mv.substring(2, 4))
            if (from !in 0..63 || to !in 0..63) continue
            arrows.add(intArrayOf(pos.toScreen(from), pos.toScreen(to)))
            rows.add(LineData(i, fmtMove(pos, mv), l.scoreText(), l.chance(), l.winPct(), l.drawPct(), l.lossPct()))
        }
        if (rows.isEmpty()) return
        val side = if (pos.stm == 'w') "Putih" else "Hitam"
        val text = "$side jalan · d${a.depth} · ${a.source}" + if (a.final) " ✓" else ""
        lastText = text
        val sum = "${rows[0].move}  ${String.format(java.util.Locale.US, "%.0f%%", rows[0].chance)}"
        main.post {
            frame?.setArrows(arrows)
            panel?.showLines(rows)
            panel?.setStatus(text)
            panel?.setSummary(sum)
            panel?.setDot(Ui.GREEN)
        }
    }
}
