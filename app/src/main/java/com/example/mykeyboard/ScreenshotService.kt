package com.example.mykeyboard

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.DisplayMetrics
import android.view.Display
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/**
 * خدمة إمكانية وصول: لقطة الشاشة + زر عائم 📄 ينسخ نصوص الشاشة (تعليقات، منشورات...).
 * القراءة تتم فقط عند ضغط الزر، ولا تُحفظ أو تُرسل أي بيانات.
 */
class ScreenshotService : AccessibilityService() {

    private var wm: WindowManager? = null
    private var floatView: TextView? = null
    private var floatView2: TextView? = null    // زر الترجمة العائم
    private var translateMode = false
    private var panelView: View? = null
    private var floatAddedAt = 0L
    private val ui = Handler(Looper.getMainLooper())
    private var shot: Bitmap? = null
    private var busy = false
    private var ocrBusy = false
    private var tl = "ar"          // لغة الترجمة الهدف
    private val tlList = listOf(
        "ar" to "عربي", "en" to "English", "tr" to "Türkçe", "fa" to "فارسی", "ckb" to "کوردی"
    )
    // الترجمة الحية
    private var liveOn = false
    private var liveBox: RectF? = null
    private var livePanel: View? = null
    private var liveTv: TextView? = null
    private var lastSmall: IntArray? = null
    private var lastLiveSrc = ""
    private var liveFails = 0
    @Volatile private var wantCopy = false
    @Volatile private var wantTr = false
    // ترجمة الصوت
    private var audioOn = false
    private var recognizer: SpeechRecognizer? = null
    // لغة المصدر: (الاسم، كود الترجمة، ملف قراءة الصور، كود الصوت)
    private class Src(val name: String, val code: String, val ocr: String, val speech: String)
    private val srcList = listOf(
        Src("English", "en", "eng", "en-US"), Src("Türkçe", "tr", "tur", "tr-TR"),
        Src("فارسی", "fa", "fas", "fa-IR"), Src("عربي", "ar", "ara+eng", "ar-IQ"),
        Src("Русский", "ru", "rus", "ru-RU"), Src("Français", "fr", "fra", "fr-FR"),
        Src("Español", "es", "spa", "es-ES"), Src("Deutsch", "de", "deu", "de-DE"),
        Src("한국어", "ko", "kor", "ko-KR"), Src("中文", "zh-CN", "chi_sim", "zh-CN"),
        Src("हिन्दी", "hi", "hin", "hi-IN")
    )
    private var srcCode = "en"
    private fun src() = srcList.firstOrNull { it.code == srcCode } ?: srcList[0]
    private fun nextSrc() {
        srcCode = srcList[(srcList.indexOf(src()) + 1) % srcList.size].code
        getSharedPreferences("float_prefs", Context.MODE_PRIVATE).edit().putString("src", srcCode).apply()
    }
    private var audioSeq = 0
    private var audioShown = 0
    private var audioBusy = false
    private var audioPending: String? = null
    private var audioErrors = 0
    private val cache = android.util.LruCache<String, String>(200)

    /** هل الدائرة فعلاً ظاهرة (مو بس محفوظة بالذاكرة)؟ */
    private fun floatAlive(): Boolean {
        val v = floatView ?: floatView2 ?: return false
        return v.isAttachedToWindow || SystemClock.uptimeMillis() - floatAddedAt < 2000
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        try {
            val fp = getSharedPreferences("float_prefs", Context.MODE_PRIVATE)
            tl = fp.getString("tl", "ar") ?: "ar"
            srcCode = fp.getString("src", "en") ?: "en"
            wantCopy = fp.getBoolean("on", false)
            wantTr = fp.getBoolean("tr_on", false)
            if (wantCopy || wantTr) showFloat()
        } catch (e: Exception) {
        }
    }

    // كل ما تتبدل نافذة (تفتح برنامج) نتأكد الدائرة موجودة، وإذا النظام شالها نرجعها
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if ((wantCopy || wantTr) && !floatAlive()) showFloat()
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        removeViews()
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        removeViews()
        if (instance === this) instance = null
        super.onDestroy()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun removeViews() {
        liveOn = false
        stopRecognizer()
        try { livePanel?.let { wm?.removeView(it) } } catch (e: Exception) { }
        livePanel = null
        Ocr.release()
        try { panelView?.let { wm?.removeView(it) } } catch (e: Exception) { }
        try { floatView?.let { wm?.removeView(it) } } catch (e: Exception) { }
        try { floatView2?.let { wm?.removeView(it) } } catch (e: Exception) { }
        panelView = null
        floatView = null
        floatView2 = null
    }

    // ================= الزر العائم =================

    /** يضيف/يشيل كل زر عائم حسب حالته، كل واحد مستقل عن الثاني */
    private fun showFloat() {
        val w = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        wm = w
        if ((floatView != null || floatView2 != null) && !floatAlive()) {
            // النظام أسقط النافذة: ننظّف ونعيد الإضافة
            try { floatView?.let { w.removeView(it) } } catch (e: Exception) { }
            try { floatView2?.let { w.removeView(it) } } catch (e: Exception) { }
            floatView = null; floatView2 = null
        }
        if (wantCopy && floatView == null) {
            floatView = addFloat(w, "📄", 0xE61F6F8B.toInt(), dp(220)) { translateMode = false; togglePanel() }
            floatAddedAt = SystemClock.uptimeMillis()
        } else if (!wantCopy) {
            floatView?.let { try { w.removeView(it) } catch (e: Exception) { } }
            floatView = null
        }
        if (wantTr && floatView2 == null) {
            floatView2 = addFloat(w, "🌐", 0xE6B3651F.toInt(), dp(284)) { translateMode = true; togglePanel() }
            floatAddedAt = SystemClock.uptimeMillis()
        } else if (!wantTr) {
            floatView2?.let { try { w.removeView(it) } catch (e: Exception) { } }
            floatView2 = null
        }
        if (liveOn || audioOn) setFloatsVisible(false)
    }

    /** دائرة عائمة قابلة للسحب؛ الضغطة العادية تنفّذ onClick */
    private fun addFloat(w: WindowManager, label: String, color: Int, y0: Int, onClick: () -> Unit): TextView? {
        val tv = TextView(this).apply {
            text = label
            textSize = 22f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(color)
            }
        }
        val lp = WindowManager.LayoutParams(
            dp(50), dp(50),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(8); y = y0
        }
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var dx = 0f; var dy = 0f; var sx = 0; var sy = 0; var moved = false
        tv.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    dx = e.rawX; dy = e.rawY; sx = lp.x; sy = lp.y; moved = false; true
                }
                MotionEvent.ACTION_MOVE -> {
                    val mx = e.rawX - dx; val my = e.rawY - dy
                    if (moved || Math.abs(mx) > slop || Math.abs(my) > slop) {
                        moved = true
                        lp.x = sx + mx.toInt(); lp.y = sy + my.toInt()
                        try { w.updateViewLayout(tv, lp) } catch (ex: Exception) { }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) onClick()
                    true
                }
                else -> false
            }
        }
        return try {
            w.addView(tv, lp)
            tv
        } catch (e: Exception) {
            null
        }
    }

    private fun setFloatsVisible(v: Boolean) {
        val vis = if (v) View.VISIBLE else View.INVISIBLE
        floatView?.visibility = vis
        floatView2?.visibility = vis
    }

    // ================= وضع التحديد (مربع أو ضغطة على نص) =================

    private class Entry(val text: String, val rect: Rect)

    private fun togglePanel() {
        if (panelView != null) { closePanel(); return }
        if (busy) return
        busy = true
        val entries = readScreenEntries()   // نقرأ قبل ظهور الطبقة
        setFloatsVisible(false)              // نخفي الدوائر حتى ما تطلع باللقطة
        ui.postDelayed({
            captureScreen { bmp ->
                setFloatsVisible(true)
                shot = bmp
                busy = false
                openOverlay(entries)
            }
        }, 150)
    }

    /** لقطة شاشة داخلية (أندرويد 11+) تُستخدم لقراءة نص الصور والفيديو */
    private fun captureScreen(cb: (Bitmap?) -> Unit) {
        if (Build.VERSION.SDK_INT < 30) { cb(null); return }
        try {
            takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor,
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(r: AccessibilityService.ScreenshotResult) {
                        var bmp: Bitmap? = null
                        try {
                            val hb = r.hardwareBuffer
                            bmp = Bitmap.wrapHardwareBuffer(hb, r.colorSpace)?.copy(Bitmap.Config.ARGB_8888, false)
                            hb.close()
                        } catch (e: Exception) {
                        }
                        cb(bmp)
                    }
                    override fun onFailure(errorCode: Int) { cb(null) }
                })
        } catch (e: Exception) {
            cb(null)
        }
    }

    private fun realMetrics(): DisplayMetrics {
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        (getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(dm)
        return dm
    }

    /** يقص منطقة المربع (بإحداثيات الشاشة) من لقطة الشاشة */
    private fun cropOf(bmp: Bitmap, box: RectF?): Bitmap {
        val dm = realMetrics()
        val sx = bmp.width.toFloat() / dm.widthPixels
        val sy = bmp.height.toFloat() / dm.heightPixels
        val r = box ?: RectF(0f, 0f, dm.widthPixels.toFloat(), dm.heightPixels.toFloat())
        val x = (r.left * sx).toInt().coerceIn(0, bmp.width - 1)
        val y = (r.top * sy).toInt().coerceIn(0, bmp.height - 1)
        val cw = ((r.right - r.left) * sx).toInt().coerceIn(1, bmp.width - x)
        val ch = ((r.bottom - r.top) * sy).toInt().coerceIn(1, bmp.height - y)
        return Bitmap.createBitmap(bmp, x, y, cw, ch)
    }

    /** يقرأ النص من الصورة داخل المربع (أو كل الشاشة) وينسخه */
    private fun runOcr(box: RectF?) {
        val bmp = shot
        if (bmp == null) {
            toast("قراءة الصور تحتاج أندرويد 11 أو أحدث، وأعد تفعيل الخدمة بعد التحديث")
            return
        }
        if (ocrBusy) return
        ocrBusy = true
        toast("جاري قراءة النص…")
        val crop = cropOf(bmp, box)
        Thread {
            var text = ""
            var failed = false
            try {
                if (!Ocr.ready(this)) {
                    ui.post { toast("جاري تنزيل ملف اللغة (مرة وحدة، يحتاج انترنت)…") }
                    Ocr.download(this)
                }
                text = Ocr.recognize(this, crop)
            } catch (e: Throwable) {
                failed = true
            }
            ui.post {
                ocrBusy = false
                when {
                    failed -> toast("تعذّرت القراءة (تأكد من الانترنت أول مرة)")
                    text.isEmpty() -> toast("ما لقيت نص بالصورة")
                    else -> { copy(text); closePanel() }
                }
            }
        }.start()
    }

    /** ترجمة نص (من عناصر الشاشة، وإذا ما في نص يقرأ الصورة بالـOCR) */
    private fun translateAsync(nodeText: String?, box: RectF?, done: (String) -> Unit) {
        if (ocrBusy) return
        val crop = if (nodeText.isNullOrEmpty()) shot?.let { cropOf(it, box) } else null
        if (nodeText.isNullOrEmpty() && crop == null) {
            toast("ما لقيت نص. قراءة الصور تحتاج أندرويد 11 أو أحدث")
            return
        }
        ocrBusy = true
        val from = src()
        toast("جاري الترجمة…")
        Thread {
            var tr = ""
            var failed = false
            try {
                var src = nodeText ?: ""
                if (src.isEmpty()) {
                    if (!Ocr.ready(this, from.ocr)) {
                        ui.post { toast("جاري تنزيل ملف اللغة (مرة وحدة، يحتاج انترنت)…") }
                        Ocr.download(this, from.ocr)
                    }
                    src = Ocr.recognize(this, crop!!, langs = from.ocr)
                }
                if (src.isNotEmpty()) tr = Net.translate(src, tl)
            } catch (e: Throwable) {
                failed = true
            }
            ui.post {
                ocrBusy = false
                when {
                    failed -> toast("تعذّرت الترجمة (تأكد من الانترنت)")
                    tr.isEmpty() -> toast("ما لقيت نص للترجمة")
                    else -> done(tr)
                }
            }
        }.start()
    }

    // ================= الترجمة الحية (فيديو أو أي شاشة متحركة) =================

    private fun startLive(box: RectF) {
        val w = wm ?: return
        stopLive(false)
        cache.evictAll()
        liveOn = true
        liveBox = RectF(box)
        lastSmall = null; lastLiveSrc = ""; liveFails = 0
        if (!Ocr.ready(this, src().ocr)) toast("جاري تنزيل ملف اللغة (مرة وحدة، يحتاج انترنت)…")
        setFloatsVisible(false)   // حتى ما تدخل بالقراءة

        val tv = TextView(this).apply {
            text = "…الترجمة الحية شغالة"
            textSize = 16f; setTextColor(Color.WHITE); gravity = Gravity.CENTER_VERTICAL
            maxLines = 4; ellipsize = android.text.TextUtils.TruncateAt.END
            textDirection = View.TEXT_DIRECTION_FIRST_STRONG
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        val stop = TextView(this).apply {
            text = "⏹"; textSize = 20f; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
            setOnClickListener { stopLive(true) }
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(0xE6101014.toInt()) }
            addView(stop, LinearLayout.LayoutParams(dp(46), -1))
            addView(tv, LinearLayout.LayoutParams(0, -1, 1f))
        }
        val dm = realMetrics()
        val ph = dp(110)
        val pw = (dm.widthPixels * 0.94f).toInt()
        // اللوحة تطلع خارج المربع (تحته، أو فوقه إذا ما في مكان) حتى ما تدخل بالقراءة
        var py = (box.bottom + dp(8)).toInt()
        if (py + ph > dm.heightPixels - dp(16)) py = (box.top - ph - dp(8)).toInt().coerceAtLeast(dp(16))
        val lp = WindowManager.LayoutParams(
            pw, ph,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (dm.widthPixels - pw) / 2; y = py
        }
        try {
            w.addView(row, lp)
            livePanel = row; liveTv = tv
        } catch (e: Exception) {
            liveOn = false
            setFloatsVisible(true)
            toast("تعذّر تشغيل الترجمة الحية")
            return
        }
        ui.postDelayed({ liveTick() }, 100)
    }

    private fun stopLive(notify: Boolean) {
        val was = liveOn || audioOn
        liveOn = false
        stopRecognizer()
        try { livePanel?.let { wm?.removeView(it) } } catch (e: Exception) { }
        livePanel = null; liveTv = null
        setFloatsVisible(true)
        Ocr.release()
        if (notify && was) toast("انتهت الترجمة الحية")
    }

    private fun smallSig(b: Bitmap): IntArray {
        val sm = Bitmap.createScaledBitmap(b, 24, 12, true)
        val px = IntArray(24 * 12)
        sm.getPixels(px, 0, 24, 0, 0, 24, 12)
        return IntArray(px.size) { (Color.red(px[it]) * 3 + Color.green(px[it]) * 6 + Color.blue(px[it])) / 10 }
    }

    private fun sameSig(a: IntArray, b: IntArray): Boolean {
        var d = 0L
        for (i in a.indices) d += Math.abs(a[i] - b[i])
        return d / a.size < 6
    }

    private fun liveTick() {
        if (!liveOn) return
        captureScreen { bmp ->
            if (!liveOn) return@captureScreen
            if (bmp == null) {
                // التقاط الشاشة له حد زمني؛ نعيد المحاولة ونوقف إذا استمر الفشل
                if (++liveFails >= 6) { toast("تعذّر التقاط الشاشة"); stopLive(false) }
                else ui.postDelayed({ liveTick() }, 1500)
                return@captureScreen
            }
            liveFails = 0
            val box = liveBox ?: return@captureScreen
            val crop = try { cropOf(bmp, box) } catch (e: Exception) { null }
            if (crop == null) { ui.postDelayed({ liveTick() }, 1500); return@captureScreen }
            val small = smallSig(crop)
            val prev = lastSmall
            if (prev != null && sameSig(prev, small)) {
                ui.postDelayed({ liveTick() }, 350)   // الصورة ما تغيّرت
                return@captureScreen
            }
            val from = src()
            Thread {
                var src = ""
                var tr: String? = null
                try {
                    if (!Ocr.ready(this, from.ocr)) Ocr.download(this, from.ocr)
                    // نقرأ لغة المصدر المختارة فقط (أسرع وأدق)
                    src = Ocr.recognize(this, crop, keep = true,
                        langs = from.ocr, fast = true)
                    if (src.length >= 2 && src != lastLiveSrc) {
                        val key = "${from.code}|$tl|$src"
                        tr = cache.get(key) ?: Net.translate(src, tl, from.code).also { cache.put(key, it) }
                    }
                } catch (e: Throwable) {
                }
                ui.post {
                    if (!liveOn) return@post
                    if (tr != null) { lastLiveSrc = src; liveTv?.text = tr }
                    if (tr != null || src.length < 2 || src == lastLiveSrc) lastSmall = small
                    ui.postDelayed({ liveTick() }, 250)
                }
            }.start()
        }
    }

    // ================= ترجمة الصوت الحية (عبر المايكروفون) =================

    private fun startAudio() {
        val w = wm ?: return
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
            != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            toast("اسمح بالمايكروفون وبعدها اضغط 🎧 مرة ثانية")
            startActivity(android.content.Intent(this, MicPermissionActivity::class.java)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            toast("التعرف على الصوت غير متوفر (حدّث تطبيق Google)"); return
        }
        stopLive(false)
        audioOn = true
        audioErrors = 0; audioPending = null; audioBusy = false
        setFloatsVisible(false)
        val tv = TextView(this).apply {
            text = "🎧 أسمع (${src().name})… شغّل الصوت على السماعة"
            textSize = 16f; setTextColor(Color.WHITE); gravity = Gravity.CENTER_VERTICAL
            maxLines = 4
            textDirection = View.TEXT_DIRECTION_FIRST_STRONG
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        val stop = TextView(this).apply {
            text = "⏹"; textSize = 20f; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
            setOnClickListener { stopLive(true) }
        }
        val lang = TextView(this).apply {
            text = src().name; textSize = 12f; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
            setOnClickListener {
                nextSrc()
                text = src().name
                audioSeq++; audioBusy = false; audioPending = null
                listen()
            }
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(0xE6101014.toInt()) }
            addView(stop, LinearLayout.LayoutParams(dp(42), -1))
            addView(tv, LinearLayout.LayoutParams(0, -1, 1f))
            addView(lang, LinearLayout.LayoutParams(dp(62), -1))
        }
        val lp = WindowManager.LayoutParams(
            (realMetrics().widthPixels * 0.94f).toInt(), dp(110),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL; y = dp(48) }
        try {
            w.addView(row, lp)
            livePanel = row; liveTv = tv
        } catch (e: Exception) {
            audioOn = false; setFloatsVisible(true); return
        }
        listen()
    }

    private fun stopRecognizer() {
        audioOn = false
        audioSeq++
        try { recognizer?.destroy() } catch (e: Exception) { }
        recognizer = null
    }

    private fun listen() {
        if (!audioOn) return
        try {
            recognizer?.destroy()
            val r = SpeechRecognizer.createSpeechRecognizer(this)
            recognizer = r
            r.setRecognitionListener(object : RecognitionListener {
                private fun heard(b: android.os.Bundle?) {
                    val t = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    if (!t.isNullOrBlank()) { audioErrors = 0; speechText(t) }
                }
                private fun again(ms: Long) {
                    ui.postDelayed({ if (audioOn && recognizer === r) listen() }, ms)
                }
                override fun onPartialResults(p: android.os.Bundle?) = heard(p)
                override fun onResults(res: android.os.Bundle?) { heard(res); again(50) }
                override fun onError(error: Int) {
                    when {
                        error == 6 || error == 7 -> again(100)
                        ++audioErrors < 5 -> again(700)
                        else -> liveTv?.text = "تعذّر سماع الصوت (رمز $error). تأكد من الإنترنت واللغة"
                    }
                }
                override fun onReadyForSpeech(p: android.os.Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(v: Float) {}
                override fun onBufferReceived(b: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onEvent(t: Int, p: android.os.Bundle?) {}
            })
            r.startListening(android.content.Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, src().speech)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
            })
        } catch (e: Exception) {
            liveTv?.text = "تعذّر تشغيل التعرف على الصوت"
        }
    }

    /** طلب ترجمة واحد بكل مرة، وأحدث نص ينتظر دوره */
    private fun speechText(t: String) {
        if (audioBusy) { audioPending = t; return }
        audioBusy = true
        val seq = audioSeq
        val target = tl
        val from = src().code
        Thread {
            val tr = try { Net.translate(t.takeLast(300), target, from) } catch (e: Exception) { null }
            ui.post {
                if (seq != audioSeq) return@post
                audioBusy = false
                if (!tr.isNullOrEmpty()) liveTv?.text = tr
                val next = audioPending
                audioPending = null
                if (next != null && next != t) speechText(next)
            }
        }.start()
    }

    private fun openOverlay(entries: List<Entry>) {
        val w = wm ?: return

        val root = FrameLayout(this)
        val sv = SelectView(entries)
        root.addView(sv, FrameLayout.LayoutParams(-1, -1))

        fun btn(label: String, bg: Int, click: () -> Unit) = TextView(this).apply {
            text = label; textSize = 13f; gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(bg); setStroke(dp(1), 0x66FFFFFF) }
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply { topMargin = dp(4) }
            setOnClickListener { click() }
        }
        // أزرار عمودية تنبثق من الزر العائم
        val bar = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val row1 = bar; val row2 = bar

        // بطاقة نتيجة الترجمة (تطلع أسفل الشاشة)
        val resultTv = TextView(this).apply {
            textSize = 16f; setTextColor(Color.WHITE)
            textDirection = View.TEXT_DIRECTION_FIRST_STRONG
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            maxLines = 10
            setPadding(dp(6), dp(4), dp(6), dp(6))
        }
        var lastTr = ""
        val copyTr = TextView(this).apply {
            text = "📋 نسخ الترجمة"; textSize = 14f; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
            background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(0xFF1F6F8B.toInt()) }
            layoutParams = LinearLayout.LayoutParams(-1, dp(40))
            setOnClickListener { if (lastTr.isNotEmpty()) { copy(lastTr); closePanel() } }
        }
        val resultBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(0xF01E1E22.toInt()) }
            setPadding(dp(8), dp(8), dp(8), dp(8))
            addView(resultTv)
            addView(copyTr)
            copyTr.text = "✕ إخفاء الترجمة"
            copyTr.setOnClickListener { visibility = View.GONE }
        }
        root.addView(resultBox, FrameLayout.LayoutParams(-1, -2).apply {
            gravity = Gravity.BOTTOM
            leftMargin = dp(8); rightMargin = dp(8); bottomMargin = dp(24)
        })
        val showResult: (String) -> Unit = { t -> lastTr = t; resultTv.text = t; resultBox.visibility = View.VISIBLE; resultBox.bringToFront() }

        row1.addView(btn("✕", 0xFF55555C.toInt()) { closePanel() })
        if (!translateMode) {
        row1.addView(btn("📋", 0xFF55555C.toInt()) {
            val all = entries.joinToString("\n\n") { it.text }
            if (all.isEmpty()) toast("ما لقيت نص بالشاشة") else { copy(all); closePanel() }
        })
        row1.addView(btn("🖼", 0xFF55555C.toInt()) { runOcr(sv.boxRect()) })
        row1.addView(btn("✔", 0xFF1F6F8B.toInt()) {
            val t = sv.textInBox()
            when {
                t == null -> toast("ارسم مربع أولاً: اسحب بإصبعك على الشاشة")
                t.isEmpty() -> runOcr(sv.boxRect())   // ما في نص عادي: نقرأه من الصورة
                else -> { copy(t); closePanel() }
            }
        })
        } else {
        row2.addView(btn("🌐", 0xFF1F6F8B.toInt()) {
            val box = sv.boxRect()
            val t = if (box != null) sv.textInBox() else entries.joinToString("\n") { it.text }
            translateAsync(t, box, showResult)
        })
        row2.addView(btn("🔴", 0xFFB3261E.toInt()) {
            val box = sv.boxRect()
            if (box == null) toast("ارسم مربع حول الكلام المطلوب ترجمته (مثلاً ترجمة الفيديو)")
            else { closePanel(); startLive(box) }
        })
        lateinit var langBtn: TextView
        langBtn = btn("→" + tl.uppercase(), 0xFF55555C.toInt()) {
            val i = tlList.indexOfFirst { it.first == tl }
            tl = tlList[(i + 1) % tlList.size].first
            try { getSharedPreferences("float_prefs", Context.MODE_PRIVATE).edit().putString("tl", tl).apply() } catch (e: Exception) { }
            langBtn.text = "→" + tl.uppercase(); toast("الترجمة إلى: " + (tlList.firstOrNull { it.first == tl }?.second ?: tl))
        }
        row2.addView(langBtn)
        val row3 = bar
        lateinit var srcBtn: TextView
        srcBtn = btn(src().code.take(2).uppercase(), 0xFF55555C.toInt()) { nextSrc(); srcBtn.text = src().code.take(2).uppercase(); toast("لغة المصدر: " + src().name) }
        row3.addView(srcBtn)
        row3.addView(btn("🎧", 0xFF6A3FB5.toInt()) { closePanel(); startAudio() })
        }
        val hint = TextView(this).apply {
            text = if (translateMode) "🌐 ترجمة • 🔴 حية • 🎧 صوت • →AR الهدف • EN المصدر"
                else "📋 الكل • 🖼 من صورة • ✔ المربع • أو اضغط على نص"
            textSize = 12f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(0xCC1E1E22.toInt()) }
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        val top = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        top.addView(hint, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(4) })
        root.addView(top, FrameLayout.LayoutParams(-1, -2).apply {
            gravity = Gravity.TOP
            topMargin = dp(36); leftMargin = dp(8); rightMargin = dp(8)
        })

        // مكان القائمة: تحت الزر، وإذا ما في مكان فوقه
        val anchor = if (translateMode) floatView2 else floatView
        val at = IntArray(2)
        anchor?.getLocationOnScreen(at)
        val dm = realMetrics()
        val count = bar.childCount
        val menuH = count * dp(44)
        val below = at[1] + dp(54) + menuH <= dm.heightPixels - dp(24)
        val menuY = if (below) at[1] + dp(50) else (at[1] - menuH - dp(6)).coerceAtLeast(dp(24))
        val menuX = (at[0] + dp(5)).coerceIn(dp(4), (dm.widthPixels - dp(44)).coerceAtLeast(dp(4)))
        bar.clipChildren = false; root.clipChildren = false
        root.addView(bar, FrameLayout.LayoutParams(-2, -2).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            leftMargin = menuX; topMargin = menuY
        })
        // حركة الانبثاق: كل زر يطلع من مكان الزر العائم بالتتابع
        for (i in 0 until count) {
            val v = bar.getChildAt(i)
            val step = if (below) i else count - 1 - i
            v.alpha = 0f; v.scaleX = 0.3f; v.scaleY = 0.3f
            v.pivotX = dp(20).toFloat()
            v.translationY = (if (below) -1 else 1) * (step + 1) * dp(44).toFloat()
            v.animate().alpha(1f).scaleX(1f).scaleY(1f).translationY(0f)
                .setStartDelay(step * 25L).setDuration(180).start()
        }

        sv.onTapCopy = { t ->
            if (translateMode) translateAsync(t, null, showResult)
            else { copy(t); closePanel() }
        }

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        try {
            w.addView(root, lp)
            panelView = root
        } catch (e: Exception) {
        }
    }

    private fun closePanel() {
        try { panelView?.let { wm?.removeView(it) } } catch (e: Exception) { }
        panelView = null
        shot = null
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()

    /** طبقة التحديد: مربع قابل للتحريك والتكبير، أو ضغطة على نص */
    private inner class SelectView(val entries: List<Entry>) : View(this@ScreenshotService) {
        var onTapCopy: ((String) -> Unit)? = null
        private val loc = IntArray(2)
        private var rect: RectF? = null
        private var mode = 0            // 0 جديد، 1 تحريك، 2 تغيير حجم
        private var ox = 0f; private var oy = 0f      // الزاوية المقابلة أثناء التكبير
        private var downX = 0f; private var downY = 0f
        private var startRect = RectF()
        private var moved = false
        private val slop = ViewConfiguration.get(this@ScreenshotService).scaledTouchSlop
        private val hit = dp(30).toFloat()

        private val dim = Paint().apply { color = 0x55000000 }
        private val outline = Paint().apply {
            style = Paint.Style.STROKE; strokeWidth = dp(1).toFloat(); color = 0x88FFFFFF.toInt()
        }
        private val fill = Paint().apply { color = 0x442FA8D0 }
        private val stroke = Paint().apply {
            style = Paint.Style.STROKE; strokeWidth = dp(2).toFloat(); color = 0xFF2FA8D0.toInt()
        }
        private val handle = Paint().apply { color = 0xFFFFFFFF.toInt() }
        private val handleEdge = Paint().apply {
            style = Paint.Style.STROKE; strokeWidth = dp(2).toFloat(); color = 0xFF2FA8D0.toInt()
        }

        private fun corners(r: RectF) = arrayOf(
            floatArrayOf(r.left, r.top), floatArrayOf(r.right, r.top),
            floatArrayOf(r.right, r.bottom), floatArrayOf(r.left, r.bottom)
        )

        override fun onDraw(c: Canvas) {
            getLocationOnScreen(loc)
            c.drawPaint(dim)
            c.save()
            c.translate(-loc[0].toFloat(), -loc[1].toFloat())
            entries.forEach { c.drawRect(RectF(it.rect), outline) }
            rect?.let { r ->
                c.drawRect(r, fill)
                c.drawRect(r, stroke)
                corners(r).forEach { p ->
                    c.drawCircle(p[0], p[1], dp(9).toFloat(), handle)
                    c.drawCircle(p[0], p[1], dp(9).toFloat(), handleEdge)
                }
            }
            c.restore()
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            getLocationOnScreen(loc)
            val x = e.x + loc[0]
            val y = e.y + loc[1]
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = x; downY = y; moved = false
                    mode = 0
                    rect?.let { r ->
                        val cs = corners(r)
                        for (i in 0..3) {
                            if (Math.hypot((x - cs[i][0]).toDouble(), (y - cs[i][1]).toDouble()) <= hit) {
                                val opp = cs[(i + 2) % 4]
                                ox = opp[0]; oy = opp[1]; mode = 2
                                return true
                            }
                        }
                        if (r.contains(x, y)) { mode = 1; startRect = RectF(r) }
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!moved && (Math.abs(x - downX) > slop || Math.abs(y - downY) > slop)) moved = true
                    if (moved) {
                        when (mode) {
                            0 -> rect = RectF(minOf(downX, x), minOf(downY, y), maxOf(downX, x), maxOf(downY, y))
                            1 -> rect = RectF(startRect).apply { offset(x - downX, y - downY) }
                            2 -> rect = RectF(minOf(ox, x), minOf(oy, y), maxOf(ox, x), maxOf(oy, y))
                        }
                        invalidate()
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved && mode == 0) {
                        // ضغطة بدون سحب: انسخ النص الموجود بهذا المكان
                        val h = entries.filter { it.rect.contains(x.toInt(), y.toInt()) }
                            .minByOrNull { it.rect.width().toLong() * it.rect.height() }
                        if (h != null) onTapCopy?.invoke(h.text)
                        else toast("ما في نص بهذا المكان")
                    }
                }
            }
            return true
        }

        fun boxRect(): RectF? = rect?.let { RectF(it) }

        /** null = ما في مربع، "" = المربع فاضي */
        fun textInBox(): String? {
            val r = rect ?: return null
            val picked = entries.filter {
                val b = RectF(it.rect)
                val cx = b.centerX(); val cy = b.centerY()
                val inter = RectF(b)
                val ok = inter.intersect(r)
                val area = b.width() * b.height()
                r.contains(cx, cy) || (ok && area > 0 && inter.width() * inter.height() >= 0.5f * area)
            }
            return picked.joinToString("\n") { it.text }
        }
    }

    private fun copy(t: String) {
        try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("text", t))
            Toast.makeText(this, "تم النسخ ✔", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "تعذّر النسخ", Toast.LENGTH_SHORT).show()
        }
    }

    // ================= قراءة نص الشاشة =================

    /** يجمع كل النصوص الظاهرة بالشاشة الحالية (عربي وإنجليزي وغيره) مع مكانها */
    private fun readScreenEntries(): List<Entry> {
        val out = ArrayList<Entry>()
        val seen = HashSet<String>()
        val dm = resources.displayMetrics
        val screen = Rect(0, 0, dm.widthPixels, dm.heightPixels)
        var count = 0
        fun add(n: AccessibilityNodeInfo, s: CharSequence?) {
            val t = s?.toString()?.replace("\u200F", "")?.replace("\u200E", "")?.trim()
            if (t.isNullOrEmpty()) return
            val r = Rect()
            n.getBoundsInScreen(r)
            if (r.width() <= 0 || r.height() <= 0 || !Rect.intersects(r, screen)) return
            if (seen.add("$t|${r.flattenToString()}")) out.add(Entry(t, r))
        }
        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 80 || count > 6000) return
            count++
            val pkg = n.packageName?.toString()
            if (pkg == packageName || pkg == "com.android.systemui") return
            if (!n.isPassword && !n.isEditable) {
                val tx = n.text
                if (!tx.isNullOrBlank()) {
                    add(n, tx)
                } else {
                    // كثير من البرامج (فيسبوك وغيره) تضع نص التعليق بوصف العنصر
                    val cd = n.contentDescription
                    if (!cd.isNullOrBlank() && (!n.isClickable || cd.length >= 25)) add(n, cd)
                }
            }
            for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
        }
        try {
            val roots = ArrayList<AccessibilityNodeInfo>()
            rootInActiveWindow?.let { roots.add(it) }
            if (roots.isEmpty()) windows?.forEach { win -> win.root?.let { roots.add(it) } }
            roots.forEach { walk(it, 0) }
        } catch (e: Exception) {
        }
        return out
    }

    companion object {
        @Volatile
        var instance: ScreenshotService? = null

        fun shoot(): Boolean {
            val s = instance ?: return false
            return s.performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)
        }

        fun copyFloatOn(): Boolean = instance?.let { it.wantCopy && it.floatView != null } == true
        fun trFloatOn(): Boolean = instance?.let { it.wantTr && it.floatView2 != null } == true

        /** يظهر/يخفي واحد من الزرين ويتذكر الحالة */
        fun setFloat(translate: Boolean, on: Boolean): Boolean {
            val s = instance ?: return false
            if (translate) {
                s.wantTr = on
                if (!on) { s.stopLive(false); s.closePanel() }
            } else {
                s.wantCopy = on
                if (!on) s.closePanel()
            }
            s.showFloat()
            try {
                s.getSharedPreferences("float_prefs", Context.MODE_PRIVATE).edit()
                    .putBoolean(if (translate) "tr_on" else "on", on).apply()
            } catch (e: Exception) {
            }
            return true
        }
    }
}
