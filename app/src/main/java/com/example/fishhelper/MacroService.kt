package com.example.fishhelper

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.util.Random

@Suppress("DEPRECATION")
class MacroService : Service() {
    companion object {
        const val ACTION_STOP = "com.example.fishhelper.STOP"
    }

    private lateinit var wm: WindowManager
    private lateinit var prefs: Prefs
    private var projection: MediaProjection? = null
    private var capture: ScreenCapture? = null
    private val ui = Handler(Looper.getMainLooper())

    private var panel: LinearLayout? = null
    private var menu: LinearLayout? = null
    private var statusView: TextView? = null
    private var startBtn: Button? = null

    @Volatile private var running = false
    private var worker: Thread? = null
    private var tBite: Bitmap? = null
    private var tRelic: Bitmap? = null
    private var tRod: Bitmap? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        if (projection != null) return START_NOT_STICKY

        prefs = Prefs(this)
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        startAsForeground()

        val code = intent?.getIntExtra("code", 0) ?: 0
        val data = intent?.getParcelableExtra<Intent>("data")
        if (data == null) { stopSelf(); return START_NOT_STICKY }

        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val proj = mpm.getMediaProjection(code, data)
        proj.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { ui.post { stopSelf() } }
        }, ui)
        projection = proj
        capture = ScreenCapture(this, proj)
        showPanel()
        return START_NOT_STICKY
    }

    private fun startAsForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("fish", "낚시 도우미", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, "fish")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("자동 낚시 도우미 실행 중")
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(1, n)
        }
    }

    private fun btn(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        textSize = 11f
        isAllCaps = false
        minHeight = 0
        minimumHeight = 0
        setPadding(10, 6, 10, 6)
        setOnClickListener { onClick() }
    }

    private fun showPanel() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xCC202020.toInt())
            setPadding(6, 6, 6, 6)
        }
        val status = TextView(this).apply { setTextColor(Color.WHITE); textSize = 11f; text = "대기 중" }
        statusView = status
        val m = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        menu = m

        val sb = btn("▶ 시작") { toggle() }
        startBtn = sb
        m.addView(sb)
        m.addView(btn("호수 지점") {
            showPicker(false, "던질 호수 위치를 한 번 터치하세요") { r ->
                prefs.lakeX = r.left; prefs.lakeY = r.top; toast("호수 지점 저장")
            }
        })
        m.addView(btn("가방 버튼") {
            showPicker(false, "가방(인벤토리) 버튼을 한 번 터치하세요") { r ->
                prefs.bagX = r.left; prefs.bagY = r.top; toast("가방 버튼 저장")
            }
        })
        m.addView(btn("입질 이미지") {
            showPicker(true, "입질 때 눌러야 하는 표시/버튼을 드래그로 감싸세요") { r -> saveTemplate("bite", r) }
        })
        m.addView(btn("렐릭/알 이미지") {
            showPicker(true, "렐릭·알을 들었을 때 나타나는 표시를 드래그로 감싸세요") { r -> saveTemplate("relic", r) }
        })
        m.addView(btn("낚싯대 이미지") {
            showPicker(true, "가방을 열고 내 낚싯대 그림을 드래그로 감싸세요") { r -> saveTemplate("rod", r) }
        })
        m.addView(btn("종료") { stopSelf() })

        root.addView(btn("🎣") { m.visibility = if (m.visibility == View.VISIBLE) View.GONE else View.VISIBLE })
        root.addView(status)
        root.addView(m)

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START; x = 0; y = 0 }
        wm.addView(root, lp)
        panel = root
    }

    private fun showPicker(rect: Boolean, hint: String, done: (Rect) -> Unit) {
        if (running) stopMacro()
        val svc = this@MacroService
        val v = object : View(svc) {
            var sx = 0f; var sy = 0f; var cx = 0f; var cy = 0f; var drag = false
            val line = Paint().apply { color = Color.YELLOW; style = Paint.Style.STROKE; strokeWidth = 4f }
            val txt = Paint().apply { color = Color.WHITE; textSize = 40f }
            override fun onDraw(c: Canvas) {
                c.drawColor(0x44000000)
                c.drawText(hint, 40f, 120f, txt)
                if (drag && rect) {
                    val loc = IntArray(2)
                    getLocationOnScreen(loc)
                    c.drawRect(sx - loc[0], sy - loc[1], cx - loc[0], cy - loc[1], line)
                }
            }
            override fun onTouchEvent(e: MotionEvent): Boolean {
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; cx = sx; cy = sy; drag = true }
                    MotionEvent.ACTION_MOVE -> { cx = e.rawX; cy = e.rawY }
                    MotionEvent.ACTION_UP -> {
                        wm.removeView(this)
                        done(Rect(minOf(sx, cx).toInt(), minOf(sy, cy).toInt(), maxOf(sx, cx).toInt(), maxOf(sy, cy).toInt()))
                        return true
                    }
                }
                invalidate()
                return true
            }
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        wm.addView(v, lp)
    }

    private fun saveTemplate(name: String, r: Rect) {
        if (r.width() < 8 || r.height() < 8) { toast("영역이 너무 작아요. 더 크게 드래그하세요"); return }
        panel?.visibility = View.GONE
        ui.postDelayed({
            val bmp = capture?.grab()
            panel?.visibility = View.VISIBLE
            if (bmp == null) { toast("화면 캡처 실패"); return@postDelayed }
            val x = r.left.coerceIn(0, bmp.width - 1)
            val y = r.top.coerceIn(0, bmp.height - 1)
            val w = minOf(r.width(), bmp.width - x)
            val h = minOf(r.height(), bmp.height - y)
            val crop = Bitmap.createBitmap(bmp, x, y, w, h)
            File(filesDir, "$name.png").outputStream().use { crop.compress(Bitmap.CompressFormat.PNG, 100, it) }
            toast("이미지 등록 완료")
        }, 350)
    }

    private fun loadTpl(name: String): Bitmap? {
        val f = File(filesDir, "$name.png")
        return if (f.exists()) BitmapFactory.decodeFile(f.path) else null
    }

    private fun toggle() { if (running) stopMacro() else startMacro() }

    private fun startMacro() {
        if (TapService.instance == null) { toast("접근성 서비스를 먼저 켜주세요"); return }
        if (prefs.lakeX < 0) { toast("호수 지점을 먼저 지정하세요"); return }
        tBite = loadTpl("bite")
        tRelic = loadTpl("relic")
        tRod = loadTpl("rod")
        if (tBite == null) { toast("입질 이미지를 먼저 등록하세요"); return }
        running = true
        startBtn?.text = "■ 정지"
        worker = Thread { loop() }.also { it.start() }
    }

    private fun stopMacro() {
        running = false
        startBtn?.text = "▶ 시작"
        status("정지됨")
    }

    private fun find(tpl: Bitmap): Matcher.Hit? {
        val bmp = capture?.grab() ?: return null
        return Matcher.find(bmp, tpl, prefs.thresholdPct / 100f)
    }

    private fun sleep(ms: Long) { try { Thread.sleep(ms) } catch (_: InterruptedException) {} }

    private fun loop() {
        val rnd = Random()
        var catches = 0
        while (running) {
            try {
                val tap = TapService.instance ?: run { status("접근성 서비스 꺼짐"); running = false; break }

                val relic = tRelic
                if (relic != null && find(relic) != null) recover(tap)

                val j = prefs.jitterPx
                val cx = prefs.lakeX + (if (j > 0) rnd.nextInt(2 * j + 1) - j else 0)
                val cy = prefs.lakeY + (if (j > 0) rnd.nextInt(2 * j + 1) - j else 0)
                status("던지는 중")
                tap.press(cx, cy, prefs.castHoldMs.toLong())

                status("입질 대기")
                val bite = tBite ?: break
                val t0 = System.currentTimeMillis()
                var hit: Matcher.Hit? = null
                while (running && System.currentTimeMillis() - t0 < prefs.biteTimeoutSec * 1000L) {
                    sleep(150)
                    hit = find(bite)
                    if (hit != null) break
                }

                if (hit == null) { if (running) status("입질 없음 → 다시 던짐"); sleep(500); continue }

                var n = 0
                var h: Matcher.Hit? = hit
                while (running && h != null && n < prefs.maxReelTaps) {
                    tap.press(h.x, h.y, 60)
                    n++
                    sleep(prefs.reelGapMs.toLong())
                    h = find(bite)
                }
                catches++
                status("낚은 횟수 $catches")
                sleep(prefs.afterCatchMs.toLong())
            } catch (e: Exception) {
                sleep(500)
            }
        }
        ui.post { startBtn?.text = "▶ 시작" }
    }

    private fun recover(tap: TapService) {
        if (prefs.bagX < 0) return
        status("낚싯대 다시 착용")
        tap.press(prefs.bagX, prefs.bagY, 80); sleep(700)
        val rod = tRod
        if (rod != null) {
            val h = find(rod)
            if (h != null) { tap.press(h.x, h.y, 80); sleep(500) }
        }
        tap.press(prefs.bagX, prefs.bagY, 80); sleep(600)
    }

    private fun status(s: String) { ui.post { statusView?.text = s } }
    private fun toast(s: String) { ui.post { Toast.makeText(this, s, Toast.LENGTH_SHORT).show() } }

    override fun onDestroy() {
        running = false
        try { panel?.let { wm.removeView(it) } } catch (_: Exception) {}
        capture?.release()
        try { projection?.stop() } catch (_: Exception) {}
        super.onDestroy()
    }
}
