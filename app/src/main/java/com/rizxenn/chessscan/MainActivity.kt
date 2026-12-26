package com.rizxenn.chessscan

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private val reqCapture = 1001

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildUi())
    }

    private fun buildUi(): View {
        val d = resources.displayMetrics.density
        val pad = (20 * d).toInt()
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(pad, pad, pad, pad)

        val title = TextView(this)
        title.text = "RIZXENN Scan"
        title.textSize = 26f
        title.setTextColor(Color.BLACK)
        col.addView(title)

        val info = TextView(this)
        info.textSize = 15f
        info.setPadding(0, (12 * d).toInt(), 0, (16 * d).toInt())
        info.text = "Menganalisis papan catur dari layar HP dan berjalan di latar belakang.\n\n" +
            "Cara pakai:\n" +
            "1. Tekan MULAI, izinkan tampil di atas aplikasi lain, lalu izinkan rekam layar (pilih seluruh layar).\n" +
            "2. Buka aplikasi / situs catur. Panel kecil muncul di layar.\n" +
            "3. Tekan ATUR, geser dan tarik sudut kotak sampai garis kisi pas dengan papan.\n" +
            "4. Mulai game baru (posisi awal), tekan KALIBRASI sekali. Aplikasi mempelajari bentuk bidak dari tema papan itu.\n" +
            "5. Tekan ON. Panah oranye menunjukkan langkah terbaik saat giliranmu.\n\n" +
            "Jangan taruh panel di atas papan. Ganti tema/aplikasi catur = kalibrasi ulang (ada 3 slot PROFIL)."
        col.addView(info)

        val start = Button(this)
        start.text = "MULAI"
        start.setOnClickListener { start() }
        col.addView(start)

        val stop = Button(this)
        stop.text = "HENTIKAN"
        stop.setOnClickListener {
            stopService(Intent(this, ScanService::class.java))
            Toast.makeText(this, "Dihentikan", Toast.LENGTH_SHORT).show()
        }
        col.addView(stop)

        val sv = ScrollView(this)
        sv.addView(col)
        return sv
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
