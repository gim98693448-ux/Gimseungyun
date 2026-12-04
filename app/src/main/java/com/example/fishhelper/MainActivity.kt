package com.example.fishhelper

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

@Suppress("DEPRECATION")
class MainActivity : Activity() {
    private lateinit var prefs: Prefs
    private lateinit var info: TextView
    private val fields = mutableListOf<Pair<EditText, (Int) -> Unit>>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)

        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(40, 60, 40, 40) }
        setContentView(ScrollView(this).apply { addView(col) })

        col.addView(TextView(this).apply { text = "🎣 자동 낚시 도우미"; textSize = 22f })
        info = TextView(this).apply { textSize = 13f; setPadding(0, 16, 0, 16) }
        col.addView(info)

        col.addView(button("① 다른 앱 위에 표시 허용") {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        })
        col.addView(button("② 접근성 서비스 켜기 (자동 터치용)") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })

        col.addView(TextView(this).apply { text = "설정"; textSize = 16f; setPadding(0, 24, 0, 4) })
        addField(col, "던질 때 누르는 시간(ms)", prefs.castHoldMs) { prefs.castHoldMs = it }
        addField(col, "던질 위치 흔들림(px)", prefs.jitterPx) { prefs.jitterPx = it }
        addField(col, "입질 대기 최대(초)", prefs.biteTimeoutSec) { prefs.biteTimeoutSec = it }
        addField(col, "이미지 일치 허용 오차(%)", prefs.thresholdPct) { prefs.thresholdPct = it }
        addField(col, "낚은 뒤 쉬는 시간(ms)", prefs.afterCatchMs) { prefs.afterCatchMs = it }
        addField(col, "낚을 때 터치 간격(ms)", prefs.reelGapMs) { prefs.reelGapMs = it }
        addField(col, "낚을 때 최대 터치 횟수", prefs.maxReelTaps) { prefs.maxReelTaps = it }

        col.addView(button("③ 시작 (화면 캡처 허용)") {
            saveFields()
            if (!Settings.canDrawOverlays(this)) { toast("①을 먼저 해주세요"); return@button }
            if (TapService.instance == null) { toast("②를 먼저 해주세요"); return@button }
            val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            startActivityForResult(mpm.createScreenCaptureIntent(), 1)
        })

        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
        }
    }

    override fun onResume() {
        super.onResume()
        val ov = if (Settings.canDrawOverlays(this)) "✅" else "❌"
        val ac = if (TapService.instance != null) "✅" else "❌"
        info.text = "다른 앱 위에 표시: $ov\n접근성 서비스: $ac\n\n" +
            "시작하면 화면에 작은 🎣 패널이 떠요. 로블록스를 켠 뒤 패널에서 호수 지점·이미지를 등록하고 ▶ 시작을 누르세요."
    }

    override fun onPause() { saveFields(); super.onPause() }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 1) {
            if (resultCode == RESULT_OK && data != null) {
                val i = Intent(this, MacroService::class.java).putExtra("code", resultCode).putExtra("data", data)
                startForegroundService(i)
                moveTaskToBack(true)
            } else {
                toast("화면 캡처를 허용해야 동작해요")
            }
        }
    }

    private fun addField(col: LinearLayout, label: String, value: Int, set: (Int) -> Unit) {
        col.addView(TextView(this).apply { text = label; textSize = 12f; setTextColor(Color.DKGRAY) })
        val et = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(value.toString())
        }
        col.addView(et)
        fields.add(Pair(et, set))
    }

    private fun saveFields() {
        for ((et, set) in fields) et.text.toString().toIntOrNull()?.let(set)
    }

    private fun button(label: String, onClick: (View) -> Unit) =
        Button(this).apply { text = label; isAllCaps = false; setOnClickListener(onClick) }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
