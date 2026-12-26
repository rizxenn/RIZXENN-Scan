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
import com.rizxenn.chessscan.core.EngineInfo
import com.rizxenn.chessscan.core.Feed
import com.rizxenn.chessscan.core.Position
import com.rizxenn.chessscan.core.Profile
import com.rizxenn.chessscan.core.Recognizer
import com.rizxenn.chessscan.core.Tracker
import com.rizxenn.chessscan.core.UciEngine
import java.io.File
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

class ScanService : Service() {
    companion object {
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        private const val CHANNEL = "rizxenn_scan"
        private val STRENGTHS = intArrayOf(1000, 2000, 4000, 8000)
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
    private val tracker = Tracker()
    private var profile: Profile? = null
    private var profileSlot = 1
    private var strengthIdx = 1
    private var analyzeOpponent = false
    private var showArrow = true

    @Volatile private var scanning = false
    @Volatile private var busy = false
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
        engine?.shutdown()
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
        strengthIdx = p.getInt("strength", 1).coerceIn(0, STRENGTHS.size - 1)
        analyzeOpponent = p.getBoolean("opp", false)
        showArrow = p.getBoolean("arrow", true)
    }

    private fun saveSettings() {
        prefs().edit().putInt("slot", profileSlot).putInt("strength", strengthIdx)
            .putBoolean("opp", analyzeOpponent).putBoolean("arrow", showArrow).apply()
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
        pv.status.setOnTouchListener { _, e ->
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
            strengthIdx = (strengthIdx + 1) % STRENGTHS.size
            saveSettings(); refreshLabels()
        }
        pv.onProfile = {
            profileSlot = profileSlot % 3 + 1
            profile = loadProfile(profileSlot)
            tracker.reset()
            saveSettings(); refreshLabels()
            setStatus(if (profile == null) "Profil $profileSlot kosong. Kalibrasi di posisi awal." else "Profil $profileSlot dimuat.")
        }
        fv.showArrow = showArrow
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
            p.setButtonColor(p.btnOn, if (scanning) Color.rgb(190, 60, 60) else Color.rgb(40, 150, 90))
            p.btnArrow.text = if (showArrow) "PANAH: ON" else "PANAH: TDK"
            p.btnOpp.text = if (analyzeOpponent) "LAWAN: YA" else "LAWAN: TDK"
            p.btnStrength.text = "KUAT: ${STRENGTHS[strengthIdx] / 1000}s"
            p.btnProfile.text = "PROFIL $profileSlot" + if (profile == null) "*" else ""
            p.btnAtur.text = if (frame?.mode == FrameView.Mode.ADJUST) "KUNCI" else "ATUR"
        }
    }

    private fun setStatus(text: String) {
        lastText = text
        main.post { panel?.status?.text = text }
    }

    // ------------------------------------------------------------------ engine

    private fun startEngine() {
        val path = applicationInfo.nativeLibraryDir + "/libstockfish.so"
        if (!File(path).exists()) {
            setStatus("libstockfish.so tidak ada di APK (build Stockfish gagal?)")
            return
        }
        val e = UciEngine(path)
        if (!e.start()) {
            setStatus("Stockfish gagal jalan: ${e.error}")
            return
        }
        engine = e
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
        if (busy) { setStatus("Sedang sibuk, coba lagi."); return }
        busy = true
        val rect = fv.screenRect()
        val rough = floatArrayOf(rect.left, rect.top, rect.right, rect.bottom)
        setStatus("Kalibrasi… jangan sentuh layar")
        fv.suppressAll = true
        fv.invalidate()
        pv.alpha = 0f
        val c0 = cap.frameCounter
        workerHandler?.post {
            try {
                cap.waitForFrameAfter(c0, 600)
                try { Thread.sleep(60) } catch (_: InterruptedException) {}
                val reg = grabAround(cap, rough)
                main.post { fv.suppressAll = false; fv.invalidate(); pv.alpha = 1f }
                if (reg == null) { setStatus("Belum ada gambar layar. Coba lagi."); return@post }
                val local = floatArrayOf(rough[0] - reg.x0, rough[1] - reg.y0, rough[2] - reg.x0, rough[3] - reg.y0)
                val w = local[2] - local[0]
                val grid = Recognizer.gridFit(reg.px, reg.w, reg.h, local)
                val fine = Recognizer.refineBox(reg.px, reg.w, reg.h, grid, w * 0.015f, 3)
                val px = Recognizer.resample(reg.px, reg.w, reg.h, fine[0], fine[1], fine[2], fine[3])
                val res = Recognizer.calibrate(px)
                val cal = res.calibration
                if (cal == null) {
                    setStatus(res.error ?: "Kalibrasi gagal")
                    return@post
                }
                prefs().edit().putString("profile_$profileSlot", cal.profile.serialize()).apply()
                profile = cal.profile
                tracker.setOrientation(cal.flipped)
                val sb = floatArrayOf(fine[0] + reg.x0, fine[1] + reg.y0, fine[2] + reg.x0, fine[3] + reg.y0)
                baseBox = sb
                fineBox = null
                main.post { fv.setScreenRect(sb[0], sb[1], sb[2], sb[3]) }
                refreshLabels()
                setStatus("Kalibrasi OK (profil $profileSlot, ${if (cal.flipped) "hitam" else "putih"} di bawah). Tekan ON.")
            } catch (e: Throwable) {
                setStatus("Kalibrasi error: ${e.message}")
            } finally {
                busy = false
                main.post { fv.suppressAll = false; fv.invalidate(); pv.alpha = 1f }
            }
        }
    }

    // ------------------------------------------------------------------ pemindaian

    private fun startScanning() {
        val fv = frame ?: return
        if (profile == null) {
            setStatus("Profil kosong. Buka papan di posisi awal lalu tekan KALIBRASI.")
            return
        }
        if (engine == null) {
            setStatus("Stockfish belum siap: ${lastText}")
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
        engine?.cancel()
        main.post { frame?.setArrow(-1, -1); frame?.borderColor = Color.rgb(0, 200, 255) }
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
            if (scanning) workerHandler?.postDelayed(this, 250)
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

        // panah kita sendiri bisa menutupi bidak: sembunyikan sebentar lalu baca ulang
        if (result.unknown > 0 && fv.showArrow && fv.arrowFrom >= 0) {
            val c0 = cap.frameCounter
            main.post { fv.suppressArrow = true; fv.invalidate() }
            cap.waitForFrameAfter(c0, 400)
            try { Thread.sleep(40) } catch (_: InterruptedException) {}
            reg = grabAround(cap, base) ?: reg
            result = readRegion(prof, reg, base, true)
            main.post { fv.suppressArrow = false; fv.invalidate() }
        }

        when (val f = tracker.feed(result.cells)) {
            is Feed.Unreadable -> {
                unreadable++
                if (unreadable == 3) setStatus("Papan tidak terbaca. Cek kotak (ATUR) atau kalibrasi ulang.")
                main.post { fv.borderColor = Color.rgb(230, 70, 70) }
                if (unreadable % 6 == 5) refit(reg, base)
            }
            is Feed.Unstable -> {}
            is Feed.NoChange -> {
                unreadable = 0
                main.post { fv.borderColor = Color.rgb(60, 210, 120) }
            }
            is Feed.Changed -> {
                unreadable = 0
                main.post { fv.borderColor = Color.rgb(60, 210, 120) }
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
        main.post { frame?.setArrow(-1, -1) }
        val e = engine
        if (e == null) { setStatus("Stockfish belum siap"); return }
        val myTurn = pos.stm == pos.myColor
        if (!myTurn && !analyzeOpponent) {
            e.cancel()
            setStatus("Giliran lawan…")
            return
        }
        setStatus("Menganalisis…")
        e.analyse(pos.fen, STRENGTHS[strengthIdx]) { info -> onEngineInfo(pos, info) }
    }

    private fun onEngineInfo(pos: Position, info: EngineInfo) {
        val mv = info.move ?: return
        if (mv.length < 4) return
        val from = Tracker.parseSquare(mv.substring(0, 2))
        val to = Tracker.parseSquare(mv.substring(2, 4))
        if (from !in 0..63 || to !in 0..63) return
        val sf = pos.toScreen(from)
        val st = pos.toScreen(to)
        val side = if (pos.stm == 'w') "Putih" else "Hitam"
        val text = "$side: $mv   ${info.scoreText()}   d${info.depth}" + if (info.final) "  ✓" else ""
        lastText = text
        main.post {
            frame?.setArrow(sf, st)
            panel?.status?.text = text
        }
    }
}
