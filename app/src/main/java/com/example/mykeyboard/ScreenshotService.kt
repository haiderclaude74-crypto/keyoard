package com.example.mykeyboard

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/** خدمة إمكانية وصول: لقطة الشاشة + قراءة نصوص الشاشة لزر "نسخ من الشاشة" (عند الضغط فقط) */
class ScreenshotService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    /** يجمع كل النصوص الظاهرة بالشاشة الحالية (تعليقات، منشورات...) بترتيبها */
    fun readScreenTexts(): List<String> {
        val out = LinkedHashSet<String>()
        var count = 0
        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 60 || count > 4000) return
            count++
            val pkg = n.packageName?.toString()
            if (pkg == packageName || pkg == "com.android.systemui") return
            if (n.isVisibleToUser && !n.isEditable && !n.isPassword) {
                val tx = n.text?.toString()?.trim()
                val cd = n.contentDescription?.toString()?.trim()
                if (!tx.isNullOrEmpty()) out.add(tx)
                else if (!cd.isNullOrEmpty() && cd.length >= 25) out.add(cd)
            }
            for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
        }
        try {
            val roots = ArrayList<AccessibilityNodeInfo>()
            rootInActiveWindow?.let { roots.add(it) }
            if (roots.isEmpty()) windows?.forEach { w -> w.root?.let { roots.add(it) } }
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
    }
}
