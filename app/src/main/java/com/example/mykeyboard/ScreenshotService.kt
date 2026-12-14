package com.example.mykeyboard

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.ScrollView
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

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        try {
            if (getSharedPreferences("float_prefs", Context.MODE_PRIVATE).getBoolean("on", false)) showFloat()
        } catch (e: Exception) {
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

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
        if (floatView != null) return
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
        } catch (e: Exception) {
            Toast.makeText(this, "تعذّر إظهار الزر العائم", Toast.LENGTH_SHORT).show()
        }
    }

    private fun hideFloat() {
        removeViews()
    }

    // ================= قائمة النصوص =================

    private fun togglePanel() {
        if (panelView != null) { closePanel(); return }
        val w = wm ?: return
        val texts = readScreenTexts()   // نقرأ قبل ظهور القائمة

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(0xFF1E1E22.toInt())
                cornerRadii = floatArrayOf(dp(16).toFloat(), dp(16).toFloat(), dp(16).toFloat(), dp(16).toFloat(), 0f, 0f, 0f, 0f)
            }
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val hint = TextView(this).apply {
            setTextColor(0xFFBBBBBB.toInt()); textSize = 12f
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }

        fun fill(items: List<String>) {
            list.removeAllViews()
            hint.text = if (items.isEmpty()) "ما لقيت نص بالشاشة. مرّر للتعليق المطلوب واضغط 🔄"
            else "اضغط على أي نص لنسخه"
            items.forEach { t ->
                list.addView(TextView(this).apply {
                    text = t
                    textSize = 15f
                    maxLines = 6
                    ellipsize = TextUtils.TruncateAt.END
                    setTextColor(Color.WHITE)
                    textDirection = View.TEXT_DIRECTION_FIRST_STRONG
                    textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                    background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(0xFF33333A.toInt()) }
                    setPadding(dp(10), dp(8), dp(10), dp(8))
                    layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(3), 0, dp(3)) }
                    setOnClickListener { copy(t) }
                })
            }
        }

        var current = texts
        fun btn(label: String, bg: Int, click: () -> Unit) = TextView(this).apply {
            text = label; textSize = 14f; gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(bg) }
            layoutParams = LinearLayout.LayoutParams(0, dp(40), 1f).apply { setMargins(dp(3), 0, dp(3), 0) }
            setOnClickListener { click() }
        }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        head.addView(btn("✕ إغلاق", 0xFF55555C.toInt()) { closePanel() })
        head.addView(btn("🔄 تحديث", 0xFF55555C.toInt()) { current = readScreenTexts(); fill(current) })
        head.addView(btn("📋 نسخ الكل", 0xFF1F6F8B.toInt()) {
            if (current.isNotEmpty()) copy(current.joinToString("\n\n"))
        })
        box.addView(head)
        box.addView(hint)
        fill(current)
        box.addView(ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
            addView(list)
        })

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            (resources.displayMetrics.heightPixels * 0.55f).toInt(),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.BOTTOM }
        try {
            w.addView(box, lp)
            panelView = box
        } catch (e: Exception) {
        }
    }

    private fun closePanel() {
        try { panelView?.let { wm?.removeView(it) } } catch (e: Exception) { }
        panelView = null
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

    /** يجمع كل النصوص الظاهرة بالشاشة الحالية (عربي وإنجليزي وغيره) بترتيبها */
    fun readScreenTexts(): List<String> {
        val out = LinkedHashSet<String>()
        var count = 0
        fun add(s: CharSequence?) {
            val t = s?.toString()?.replace("‏", "")?.replace("‎", "")?.trim()
            if (!t.isNullOrEmpty()) out.add(t)
        }
        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 80 || count > 6000) return
            count++
            val pkg = n.packageName?.toString()
            if (pkg == packageName || pkg == "com.android.systemui") return
            if (!n.isPassword && !n.isEditable) {
                val tx = n.text
                if (!tx.isNullOrBlank()) {
                    add(tx)
                } else {
                    // كثير من البرامج (فيسبوك وغيره) تضع نص التعليق بوصف العنصر
                    val cd = n.contentDescription
                    if (!cd.isNullOrBlank() && (!n.isClickable || cd.length >= 25)) add(cd)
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
        return out.toList()
    }

    companion object {
        @Volatile
        var instance: ScreenshotService? = null

        fun shoot(): Boolean {
            val s = instance ?: return false
            return s.performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)
        }

        fun floatOn(): Boolean = instance?.floatView != null

        /** يظهر/يخفي الزر العائم ويتذكر الحالة */
        fun setFloat(on: Boolean): Boolean {
            val s = instance ?: return false
            if (on) s.showFloat() else s.hideFloat()
            try {
                s.getSharedPreferences("float_prefs", Context.MODE_PRIVATE).edit().putBoolean("on", on).apply()
            } catch (e: Exception) {
            }
            return true
        }
    }
}
