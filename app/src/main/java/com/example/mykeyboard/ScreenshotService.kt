package com.example.mykeyboard

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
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
    private var panelView: View? = null
    private var floatAddedAt = 0L
    @Volatile private var wantFloat = false

    /** هل الدائرة فعلاً ظاهرة (مو بس محفوظة بالذاكرة)؟ */
    private fun floatAlive(): Boolean {
        val v = floatView ?: return false
        return v.isAttachedToWindow || SystemClock.uptimeMillis() - floatAddedAt < 2000
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        try {
            wantFloat = getSharedPreferences("float_prefs", Context.MODE_PRIVATE).getBoolean("on", false)
            if (wantFloat) showFloat()
        } catch (e: Exception) {
        }
    }

    // كل ما تتبدل نافذة (تفتح برنامج) نتأكد الدائرة موجودة، وإذا النظام شالها نرجعها
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (wantFloat && !floatAlive()) showFloat()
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
        try { panelView?.let { wm?.removeView(it) } } catch (e: Exception) { }
        try { floatView?.let { wm?.removeView(it) } } catch (e: Exception) { }
        panelView = null
        floatView = null
    }

    // ================= الزر العائم =================

    private fun showFloat() {
        if (floatView != null) {
            if (floatAlive()) return
            // النظام أسقط النافذة: ننظّف ونعيد الإضافة
            try { wm?.removeView(floatView) } catch (e: Exception) { }
            floatView = null
        }
        val w = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        wm = w
        val tv = TextView(this).apply {
            text = "📄"
            textSize = 22f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xE61F6F8B.toInt())
            }
        }
        val lp = WindowManager.LayoutParams(
            dp(50), dp(50),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(8); y = dp(220)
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
                    if (!moved) togglePanel()
                    true
                }
                else -> false
            }
        }
        try {
            w.addView(tv, lp)
            floatView = tv
            floatAddedAt = SystemClock.uptimeMillis()
        } catch (e: Exception) {
            floatView = null
        }
    }

    private fun hideFloat() {
        removeViews()
    }

    // ================= وضع التحديد (مربع أو ضغطة على نص) =================

    private class Entry(val text: String, val rect: Rect)

    private fun togglePanel() {
        if (panelView != null) { closePanel(); return }
        val w = wm ?: return
        val entries = readScreenEntries()   // نقرأ قبل ظهور الطبقة

        val root = FrameLayout(this)
        val sv = SelectView(entries)
        root.addView(sv, FrameLayout.LayoutParams(-1, -1))

        fun btn(label: String, bg: Int, click: () -> Unit) = TextView(this).apply {
            text = label; textSize = 14f; gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(bg) }
            layoutParams = LinearLayout.LayoutParams(0, dp(42), 1f).apply { setMargins(dp(3), 0, dp(3), 0) }
            setOnClickListener { click() }
        }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(0xEE1E1E22.toInt()) }
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }
        bar.addView(btn("✕ إغلاق", 0xFF55555C.toInt()) { closePanel() })
        bar.addView(btn("📋 الكل", 0xFF55555C.toInt()) {
            val all = entries.joinToString("\n\n") { it.text }
            if (all.isEmpty()) toast("ما لقيت نص بالشاشة") else { copy(all); closePanel() }
        })
        bar.addView(btn("✔ نسخ المربع", 0xFF1F6F8B.toInt()) {
            val t = sv.textInBox()
            when {
                t == null -> toast("ارسم مربع أولاً: اسحب بإصبعك على الشاشة")
                t.isEmpty() -> toast("ما لقيت نص داخل المربع")
                else -> { copy(t); closePanel() }
            }
        })
        val hint = TextView(this).apply {
            text = "اسحب لرسم مربع (تكبّره وتصغّره من الزوايا) • أو اضغط على أي نص لنسخه"
            textSize = 12f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(0xCC1E1E22.toInt()) }
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        val top = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        top.addView(bar, LinearLayout.LayoutParams(-1, -2))
        top.addView(hint, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(4) })
        root.addView(top, FrameLayout.LayoutParams(-1, -2).apply {
            gravity = Gravity.TOP
            topMargin = dp(36); leftMargin = dp(8); rightMargin = dp(8)
        })

        sv.onTapCopy = { t -> copy(t); closePanel() }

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

        fun floatOn(): Boolean = instance?.floatAlive() == true

        /** يظهر/يخفي الزر العائم ويتذكر الحالة */
        fun setFloat(on: Boolean): Boolean {
            val s = instance ?: return false
            s.wantFloat = on
            if (on) s.showFloat() else s.hideFloat()
            try {
                s.getSharedPreferences("float_prefs", Context.MODE_PRIVATE).edit().putBoolean("on", on).apply()
            } catch (e: Exception) {
            }
            return true
        }
    }
}
