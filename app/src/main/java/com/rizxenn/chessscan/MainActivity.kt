package com.rizxenn.chessscan

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private val reqCapture = 1001

    private var mode = Config.MODE_BOTH
    private var timeIdx = 1
    private lateinit var etUrl: EditText
    private lateinit var etKey: EditText
    private val modeChips = ArrayList<Button>()
    private val timeChips = ArrayList<Button>()
    private lateinit var badgeOverlay: TextView
    private lateinit var badgeNotif: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Ui.BG
        window.navigationBarColor = Ui.BG
        mode = Config.mode(this)
        timeIdx = Config.timeIdx(this)
        setContentView(buildUi())
        refreshChips()
    }

    override fun onResume() {
        super.onResume()
        refreshBadges()
    }

    private fun dp(v: Float) = Ui.dp(this, v)

    private fun card(): LinearLayout {
        val c = LinearLayout(this)
        c.orientation = LinearLayout.VERTICAL
        c.background = Ui.rounded(this, Ui.CARD, 16f, Ui.STROKE)
        c.setPadding(dp(16f), dp(14f), dp(16f), dp(16f))
        return c
    }

    private fun label(text: String, size: Float = 12f, color: Int = Ui.MUTED, bold: Boolean = false): TextView {
        val t = TextView(this)
        t.text = text
        t.textSize = size
        t.setTextColor(color)
        if (bold) t.typeface = Typeface.DEFAULT_BOLD
        return t
    }

    private fun gap(h: Float): View {
        val v = View(this)
        v.layoutParams = LinearLayout.LayoutParams(1, dp(h))
        return v
    }

    private fun addCard(parent: LinearLayout, c: View) {
        val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lp.topMargin = dp(12f)
        parent.addView(c, lp)
    }

    private fun buildUi(): View {
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(dp(16f), dp(24f), dp(16f), dp(28f))

        // header
        val head = LinearLayout(this)
        head.orientation = LinearLayout.VERTICAL
        head.addView(label("RIZXENN Scan", 28f, Ui.TEXT, true))
        head.addView(label("Analisis papan catur langsung dari layar. Tiga langkah terbaik + peluang menang.", 13f))
        col.addView(head)

        // izin
        val perm = card()
        perm.addView(label("STATUS", 11f, Ui.ACCENT, true))
        perm.addView(gap(8f))
        badgeOverlay = label("", 14f, Ui.TEXT)
        badgeNotif = label("", 14f, Ui.TEXT)
        perm.addView(badgeOverlay)
        perm.addView(gap(4f))
        perm.addView(badgeNotif)
        perm.addView(gap(14f))
        val go = bigButton("MULAI", Ui.GREEN) { start() }
        perm.addView(go)
        perm.addView(gap(8f))
        perm.addView(bigButton("HENTIKAN", Ui.BTN) {
            stopService(Intent(this, ScanService::class.java))
            Toast.makeText(this, "Dihentikan", Toast.LENGTH_SHORT).show()
        })
        addCard(col, perm)

        // pengaturan
        val set = card()
        set.addView(label("PENGATURAN", 11f, Ui.ACCENT, true))
        set.addView(gap(10f))
        set.addView(label("Mesin analisis"))
        set.addView(gap(6f))
        set.addView(chipRow(arrayOf("Railway + lokal", "Lokal saja", "Railway saja"), modeChips) { mode = it; refreshChips() })
        set.addView(gap(12f))
        set.addView(label("Waktu analisis per langkah"))
        set.addView(gap(6f))
        set.addView(chipRow(Array(Config.TIME_NAMES.size) { "${Config.TIME_NAMES[it]} ${Config.TIME_MS[it] / 1000.0}s".replace(".0s", "s") },
            timeChips) { timeIdx = it; refreshChips() })
        set.addView(gap(12f))
        set.addView(label("Alamat server Railway"))
        set.addView(gap(6f))
        etUrl = field(Config.url(this), "https://nama-app.up.railway.app", false)
        set.addView(etUrl)
        set.addView(gap(10f))
        set.addView(label("Kunci API (kosongkan jika server tanpa kunci)"))
        set.addView(gap(6f))
        etKey = field(Config.apiKey(this), "opsional", true)
        set.addView(etKey)
        set.addView(gap(14f))
        set.addView(bigButton("SIMPAN", Ui.BLUE) {
            val url = etUrl.text.toString().trim()
            if (mode != Config.MODE_LOCAL && !(url.startsWith("http://") || url.startsWith("https://"))) {
                Toast.makeText(this, "Alamat harus diawali http:// atau https://", Toast.LENGTH_LONG).show()
            } else {
                Config.save(this, mode, url, etKey.text.toString(), timeIdx)
                Toast.makeText(this, "Tersimpan. Berlaku saat MULAI berikutnya.", Toast.LENGTH_LONG).show()
            }
        })
        addCard(col, set)

        // cara pakai
        val how = card()
        how.addView(label("CARA PAKAI", 11f, Ui.ACCENT, true))
        how.addView(gap(8f))
        val steps = arrayOf(
            "Tekan MULAI, izinkan tampil di atas aplikasi lain, lalu izinkan rekam layar.",
            "Buka aplikasi atau situs catur. Panel kecil muncul di layar.",
            "Tekan ATUR, geser dan tarik sudut kotak sampai kisi pas dengan papan, lalu KUNCI.",
            "Di posisi awal permainan tekan KALIBRASI sekali.",
            "Tekan ON. Tiga panah muncul: hijau = terbaik, biru = kedua, kuning = ketiga.",
            "Persen = peluang hasil baik (menang + setengah seri). Tombol ▾ melipat panel."
        )
        for ((i, s) in steps.withIndex()) {
            val r = LinearLayout(this)
            r.orientation = LinearLayout.HORIZONTAL
            val n = label((i + 1).toString(), 12f, Color.WHITE, true)
            n.gravity = Gravity.CENTER
            n.background = Ui.rounded(this, Ui.BLUE, 10f)
            r.addView(n, LinearLayout.LayoutParams(dp(20f), dp(20f)))
            val t = label(s, 13f, Ui.TEXT)
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            lp.leftMargin = dp(10f)
            r.addView(t, lp)
            how.addView(r)
            how.addView(gap(8f))
        }
        how.addView(label("Jangan taruh panel di atas papan. Ganti tema atau aplikasi catur = kalibrasi ulang (ada 3 slot PROFIL).", 12f))
        addCard(col, how)

        val sv = ScrollView(this)
        sv.setBackgroundColor(Ui.BG)
        sv.isFillViewport = true
        sv.addView(col)
        return sv
    }

    private fun field(value: String, hint: String, secret: Boolean): EditText {
        val e = EditText(this)
        e.setText(value)
        e.hint = hint
        e.setTextColor(Ui.TEXT)
        e.setHintTextColor(Ui.MUTED)
        e.textSize = 14f
        e.isSingleLine = true
        e.inputType = if (secret) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        e.background = Ui.rounded(this, Ui.BG, 10f, Ui.STROKE)
        e.setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
        return e
    }

    private fun chipRow(names: Array<String>, store: ArrayList<Button>, pick: (Int) -> Unit): LinearLayout {
        val r = LinearLayout(this)
        r.orientation = LinearLayout.HORIZONTAL
        for ((i, n) in names.withIndex()) {
            val b = Button(this)
            b.text = n
            b.isAllCaps = false
            b.textSize = 12f
            b.minWidth = 0
            b.minimumWidth = 0
            b.minHeight = 0
            b.minimumHeight = 0
            b.setPadding(dp(4f), dp(9f), dp(4f), dp(9f))
            b.setOnClickListener { pick(i) }
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            lp.setMargins(dp(2f), 0, dp(2f), 0)
            r.addView(b, lp)
            store.add(b)
        }
        return r
    }

    private fun refreshChips() {
        for ((i, b) in modeChips.withIndex()) styleChip(b, i == mode)
        for ((i, b) in timeChips.withIndex()) styleChip(b, i == timeIdx)
    }

    private fun styleChip(b: Button, on: Boolean) {
        b.background = Ui.rounded(this, if (on) Ui.BLUE else Ui.BG, 10f, if (on) Ui.BLUE else Ui.STROKE)
        b.setTextColor(if (on) Color.WHITE else Ui.MUTED)
    }

    private fun bigButton(text: String, color: Int, click: () -> Unit): Button {
        val b = Button(this)
        b.text = text
        b.isAllCaps = false
        b.textSize = 15f
        b.typeface = Typeface.DEFAULT_BOLD
        b.setTextColor(Color.WHITE)
        b.background = Ui.rounded(this, color, 12f)
        b.setPadding(dp(8f), dp(14f), dp(8f), dp(14f))
        b.setOnClickListener { click() }
        return b
    }

    private fun refreshBadges() {
        val ov = Settings.canDrawOverlays(this)
        badgeOverlay.text = (if (ov) "●  " else "○  ") + "Tampil di atas aplikasi lain: " + (if (ov) "diizinkan" else "belum")
        badgeOverlay.setTextColor(if (ov) Ui.GREEN else Ui.AMBER)
        val nt = Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        badgeNotif.text = (if (nt) "●  " else "○  ") + "Notifikasi: " + (if (nt) "diizinkan" else "belum (disarankan)")
        badgeNotif.setTextColor(if (nt) Ui.GREEN else Ui.AMBER)
    }

    private fun start() {
        if (!Settings.canDrawOverlays(this)) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            Toast.makeText(this, "Izinkan 'Tampil di atas aplikasi lain', lalu tekan MULAI lagi", Toast.LENGTH_LONG).show()
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
        }
        Config.save(this, mode, etUrl.text.toString(), etKey.text.toString(), timeIdx)
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        @Suppress("DEPRECATION")
        startActivityForResult(mpm.createScreenCaptureIntent(), reqCapture)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == reqCapture) {
            if (resultCode == RESULT_OK && data != null) {
                val i = Intent(this, ScanService::class.java)
                i.putExtra(ScanService.EXTRA_CODE, resultCode)
                i.putExtra(ScanService.EXTRA_DATA, data)
                startForegroundService(i)
                Toast.makeText(this, "Aktif. Buka aplikasi catur.", Toast.LENGTH_LONG).show()
                moveTaskToBack(true)
            } else {
                Toast.makeText(this, "Izin rekam layar ditolak", Toast.LENGTH_LONG).show()
            }
        }
    }
}
