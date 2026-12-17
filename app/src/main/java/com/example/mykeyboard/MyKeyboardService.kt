package com.example.mykeyboard

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.inputmethodservice.InputMethodService
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.TextUtils
import android.text.style.RelativeSizeSpan
import android.text.style.SuperscriptSpan
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.core.view.inputmethod.EditorInfoCompat
import androidx.core.view.inputmethod.InputConnectionCompat
import androidx.core.view.inputmethod.InputContentInfoCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URL
import java.util.Collections
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.min
import android.app.Activity
import android.app.AlertDialog
import android.graphics.Typeface
import android.provider.Settings
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.Switch

class Pal(
    val bg: Int, val key: Int, val special: Int, val text: Int, val sub: Int,
    val panel: Int, val shadow: Int, val accent: Int
)

/** تعريف شكل الكيبورد: samRow = الصف السفلي بنمط سامسونج، arVar = ترتيب الأحرف العربية الافتراضي (-1 بدون تغيير) */
class KbStyleDef(val name: String, val samRow: Boolean, val arVar: Int)

val KB_STYLES = listOf(
    KbStyleDef("🍎 آيفون", false, 6),
    KbStyleDef("📱 سامسونج", true, 5),
    KbStyleDef("⬜ مسطّح", false, -1),
    KbStyleDef("🔵 جيبورد", true, 5),
    KbStyleDef("💡 نيون", true, 5),
    KbStyleDef("🔮 زجاجي", false, 6),
    KbStyleDef("⚪ دائري", true, 5),
    KbStyleDef("⌨️ ميكانيكي", false, 6),
    KbStyleDef("✨ بدون إطار", true, 5),
    KbStyleDef("🌈 متدرج", true, 5)
)

/** شفّافة: تطلب صلاحية الصور مرة واحدة ثم تُغلق (الكيبورد نفسه لا يستطيع طلبها) */
class MediaPermissionActivity : android.app.Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 23) {
            val p = if (Build.VERSION.SDK_INT >= 33) android.Manifest.permission.READ_MEDIA_IMAGES
            else android.Manifest.permission.READ_EXTERNAL_STORAGE
            requestPermissions(arrayOf(p), 2)
        } else {
            finish()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        finish()
    }
}

class MyKeyboardService : InputMethodService() {

    /** علامة تميّز أزرار الكيبورد (لالتقاط اللمسات القريبة منها) */
    private val KEY_TAG = "kbKey"

    companion object {
        const val AR = 0
        const val EN = 1
        const val SYM = 2

        const val P_KEYS = 0
        const val P_GIF = 1
        const val P_TR = 2
        const val P_FONT = 3
        const val P_CLIP = 4
        const val P_VOICE = 5
        const val P_ATTACH = 6
        const val P_VAULT = 7

        const val TAB_EMOJI = 0
        const val TAB_SYM = 1
        const val TAB_KAO = 2
        const val TAB_GIF = 3
        const val TAB_STK = 4

        /** الأشكال التي تستخدم ألوان المفاتيح المسطّحة الموحّدة (مثل سامسونج) */
        val FLAT_PAL_STYLES = setOf(1, 3, 4, 6, 8, 9)
        val SELECT_BG = 0xFFF57C00.toInt()
        val ACCENTS = intArrayOf(
            0xFF007AFF.toInt(), 0xFF34C759.toInt(), 0xFFAF52DE.toInt(),
            0xFFFF2D55.toInt(), 0xFFFF9500.toInt(), 0xFF00A6A6.toInt()
        )
        /** أزرار سامسونج المدوّرة بالكامل */
        val SAM_ROUND = setOf(
            "::DEL", "::ENTER", "::NBACK", "::NSYM", "::NAR", "::NSPACE", "::NENTER"
        )
        const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    }

    private val ui = Handler(Looper.getMainLooper())
    private val io = Executors.newFixedThreadPool(4)
    private lateinit var prefs: SharedPreferences
    private lateinit var root: LinearLayout
    private lateinit var content: LinearLayout

    private var pal = Pal(0, 0, 0, 0, 0, 0, 0, 0)
    private var bgCache: Bitmap? = null
    private var bgStamp = 0L
    private var preview: PopupWindow? = null

    // الحالة
    private var mode = AR
    private var lastLetterMode = AR
    private var shift = false
    private var capsLock = false          // ضغطتين على ⇧ = كل الأحرف كابتل
    private var lastShiftTap = 0L
    private var panel = P_KEYS
    private var showSettings = false
    private var editMode = false
    private var setTab = 0
    private var setScroll = 0
    private var selId: String? = null
    private var activeStyle: Style? = null

    // إعدادات جديدة
    private var fontScale = 1f
    private var sugOn = true
    private var hapticOn = true
    private val toolIds = listOf("set", "clip", "font", "tr", "mic", "shot", "attach", "vault", "rec")
    private val toolOrder = toolIds.toMutableList()
    private val hiddenTools = HashSet<String>()
    private val hiddenKeys = HashSet<String>()
    private fun isHidden(id: String) = hiddenKeys.contains("${lk()}|$id")
    private var soundOn = false
    private var trLang = "en"
    private val merged = HashMap<String, MutableList<String>>()
    private val saveRun = Runnable { savePrefs() }

    // الكتابة داخل الكيبورد (للترجمة وبحث GIF)
    private val kbBuf = StringBuilder()
    private var bufView: TextView? = null
    private var bufHint = ""
    private var cachedPanel: View? = null
    private var cachedKind = -1
    private var altPopup: PopupWindow? = null
    private var curDownId = ""

    // اللوحة الموحدة (سمايلات / رموز / تعبيرية / GIF)
    private var hubTab = 0
    private var emojiCat = 0
    private var symCat = 0
    private var voiceLang = "ar-IQ"
    private var voiceActive = false
    private var recognizer: android.speech.SpeechRecognizer? = null
    private var voiceStatus: TextView? = null
    private var voicePartial: TextView? = null
    private val recentEmoji = ArrayList<String>()
    private var numRow = false
    private var hideHints = false

    // شكل الكيبورد: 0 آيفون، 1 سامسونج، 2 مسطّح
    private var kbStyle = 1
    private var samPage = 0          // سامسونج: 0 لوحة أرقام، 1 رموز
    private var samAr = false        // لوحة الأرقام بالأرقام العربية ١٢٣

    // إظهار الاقتراحات أثناء الكتابة فقط
    private var typingMode = false
    private var toolbarView: View? = null
    private val idleRun = Runnable { typingMode = false; applyTopMode() }

    // الترجمة التلقائية داخل الحقل
    private var trAuto = false
    private val trSeg = StringBuilder()
    private val trRun = Runnable { flushTranslate(false) }
    // كشف اللصق من خارج الكيبورد (لصق من قائمة الحقل)
    private var lastTouchAt = 0L
    private var ownEditUntil = 0L
    private var inputStartAt = 0L
    private var snapAfter = ""

    // المحفظة (سجل النسخ)
    private val clips = ArrayList<String>()
    private var clipMgr: ClipboardManager? = null
    // نص انحذف من المحفظة وما نريده يرجع تلقائياً (لأنه بعده موجود بحافظة النظام)
    private var clipIgnored = ""
    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener { onClipChanged() }

    // الكلمة/النص المنسوخ حديثاً: يظهر بالشريط العلوي مكان الكلمات المقترحة، وبالضغط عليه يتلصق
    private var clipSug: String? = null
    private var clipSugAt = 0L
    private var clipChip: TextView? = null
    private val clipExpireRun = Runnable { clipSug = null; refreshClipChip() }
    private var clipSugUndo = false   // true = النص ممسوح (إرجاع)، false = نص منسوخ (لصق)

    // الاقتراحات وذاكرة الكلمات
    private var fieldNoSug = false
    private var sugBar: LinearLayout? = null
    private var sugViews: List<TextView> = emptyList()
    private val sugCur = arrayOf("", "", "")
    private val dict = HashMap<String, Int>()
    private val bigrams = HashMap<String, Int>()
    // قواميس جاهزة (عراقي / عربي / إنجليزي) من مجلد assets، مرتّبة من الأشيع للأقل
    @Volatile private var baseWords: List<String> = emptyList()
    @Volatile private var baseNext: Map<String, List<String>> = emptyMap()
    // مفاتيح مخصصة (سمايل/كلمة) تظهر كصف فوق الأحرف
    private val customKeys = mutableListOf<String>()
    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "ext") onExternalPrefs()
    }
    private var dictDirty = 0

    // الإعدادات المحفوظة
    private var heightScale = 1f
    private var gapDp = 5
    private var padL = 0
    private var padR = 0
    private var padB = 0
    private var needsRender = true      // الواجهة تحتاج إعادة رسم قبل ما تظهر
    private var fieldSig = ""           // خصائص حقل الكتابة اللي مرسوم عليه الكيبورد
    private var touchSens = 50          // حساسية اللمس 0..100 (50 = العادي)
    private var lpDelay = 380           // مدة الضغطة المطوّلة بالملّي ثانية
    private var arVar = 0
    private var enVar = 0
    private val layouts = HashMap<Int, MutableList<MutableList<String>>>()
    private val params = HashMap<String, FloatArray>()

    // GIF
    private var gifGen = 0
    private var gifStrip: LinearLayout? = null
    private var gifStatus: TextView? = null
    private var lastGifQuery: String? = null
    private var gifQueryFromField = false
    private val gifRun = Runnable {
        if (panel == P_GIF && (hubTab == TAB_GIF || hubTab == TAB_STK)) {
            val q = fieldQuery()
            if (q != lastGifQuery) loadGifs(q, true)   // فارغ = الرائج
        }
    }

    /** نص البحث = آخر ما كُتب في حقل النص الفعلي (قبل المؤشر) */
    private fun fieldQuery(): String = try {
        (currentInputConnection?.getTextBeforeCursor(60, 0)?.toString() ?: "")
            .replace('\n', ' ').trim().takeLast(50).trim()
    } catch (e: Exception) { "" }

    // الترجمة
    private var trSource = ""
    private var trWasSel = false
    private var trResult = ""
    private var trGen = 0
    private var trOut: TextView? = null

    private val iraqiMap = mapOf(
        "ج" to "چ", "ك" to "گ", "ب" to "پ", "ف" to "ڤ", "ز" to "ژ"
    )

    private val arVariants = listOf(
        "قياسي" to listOf("ضصثقفغعهخحجد", "شسيبلاتنمكطذ", "ئءؤرىةوزظ"),
        "أبجدي" to listOf("ابتثجحخدذرزس", "شصضطظعغفقكل", "منهويةىءئؤ"),
        "أبجد هوز" to listOf("ابجدهوزحطيء", "كلمنسعفصقرش", "تثخذضظغةىئؤ"),
        "عراقي" to listOf("ضصثقفغعهخحجچ", "شسيبپلاتنمكگ", "دذطرزژوةڤ"),
        "مبسط" to listOf("ضصقفغعهخحج", "شسيبلاتنمك", "دطرةوز"),
        // مثل الصورة: (الحرف الأول يظهر أقصى اليمين)
        "سامسونج" to listOf("جحخهعغفقثصض", "طكمنتالبيسش", "دظزوةىرؤءذ"),
        // مثل آيفون: ض ص ق ف غ ع ه خ ح ج / ش س ي ب ل ا ت ن م ك / ظ ط ذ د ز ر و ة ث
        "آيفون" to listOf("جحخهعغفقصض", "كمنتالبيسش", "ثةورزدذطظ")
    )

    // أحرف تُدمج تلقائياً (ضغطة مطولة) لبعض الترتيبات: رقم الترتيب -> (الحرف -> المدموج معه)
    private val arMerges: Map<Int, Map<String, List<String>>> = mapOf(
        3 to mapOf(
            "ا" to listOf("ء", "أ", "إ", "آ"), "و" to listOf("ؤ"),
            "ي" to listOf("ئ", "ى"), "ط" to listOf("ظ")
        ),
        4 to mapOf(
            "ا" to listOf("ء", "أ", "إ", "آ"), "و" to listOf("ؤ"),
            "ي" to listOf("ئ", "ى"), "ط" to listOf("ظ"),
            "د" to listOf("ذ"), "ت" to listOf("ث")
        ),
        // آيفون: الهمزات والحروف الإضافية بالضغط المطوّل
        6 to mapOf(
            "ا" to listOf("أ", "إ", "آ", "ء", "ٱ"), "و" to listOf("ؤ"),
            "ي" to listOf("ئ", "ى"), "ج" to listOf("چ"), "ب" to listOf("پ"),
            "ف" to listOf("ڤ"), "ك" to listOf("گ"), "ز" to listOf("ژ"),
            "ه" to listOf("ھ"), "ة" to listOf("ه")
        ),
        // أرقام ورموز بالضغط المطوّل مثل الصورة
        5 to mapOf(
            "ض" to listOf("١", "1"), "ص" to listOf("٢", "2"), "ث" to listOf("٣", "3"),
            "ق" to listOf("٤", "4"), "ف" to listOf("٥", "5"), "غ" to listOf("٦", "6"),
            "ع" to listOf("٧", "7"), "ه" to listOf("٨", "8"), "خ" to listOf("٩", "9"),
            "ح" to listOf("٠", "0"), "ج" to listOf("@", "چ"), "ء" to listOf("أ"),
            "ش" to listOf("ڜ"), "س" to listOf("\$"), "ي" to listOf("ئ"), "ب" to listOf("پ"),
            "ل" to listOf("لا"), "ا" to listOf("أ", "إ", "آ"), "ت" to listOf("#"),
            "ن" to listOf("("), "م" to listOf(")"), "ك" to listOf("گ"), "ط" to listOf("/"),
            "ذ" to listOf("*"), "ؤ" to listOf("\""), "ر" to listOf("'"), "ى" to listOf("ئ"),
            "ة" to listOf(":"), "و" to listOf("؛"), "ز" to listOf("ژ"), "ظ" to listOf("!"),
            "د" to listOf("؟"), "ف" to listOf("٥", "5", "ڤ")
        )
    )

    /** كل التخطيطات العربية تأخذ الأرقام والرموز بالضغط المطوّل مثل سامسونج، فوق ما لها من دمج خاص */
    private fun arMergesFor(i: Int): Map<String, List<String>> {
        val own = arMerges[i] ?: emptyMap()
        if (i == 5 || i == 6) return own   // سامسونج وآيفون لهما دمجهما الخاص فقط
        val out = LinkedHashMap<String, MutableList<String>>()
        own.forEach { (k, v) -> out[k] = v.toMutableList() }
        (arMerges[5] ?: emptyMap()).forEach { (k, v) ->
            val l = out.getOrPut(k) { mutableListOf() }
            v.forEach { if (it !in l) l.add(it) }
        }
        return out
    }

    private val enVariants = listOf(
        "QWERTY" to listOf("qwertyuiop", "asdfghjkl", "zxcvbnm"),
        "AZERTY" to listOf("azertyuiop", "qsdfghjklm", "wxcvbn"),
        "QWERTZ" to listOf("qwertzuiop", "asdfghjkl", "yxcvbnm"),
        "ABC" to listOf("abcdefghij", "klmnopqrs", "tuvwxyz"),
        "Dvorak" to listOf("pyfgcrl", "aoeuidhtns", "qjkxbmwvz"),
        "Colemak" to listOf("qwfpgjluy", "arstdhneio", "zxcvbkm")
    )
    private val symRows = listOf("£€°•[]{}<>", "@#$%&-+()/", "!?:;'\"*=_~")

    // ================= دورة الحياة =================

    override fun onCreate() {
        super.onCreate()
        prefs = getSharedPreferences("kb", MODE_PRIVATE)
        loadPrefs()
        loadCustomKeys()
        loadDict()
        loadBaseDict()
        loadClips()
        prefs.edit().remove("cmd").apply()
        prefs.registerOnSharedPreferenceChangeListener(prefListener)
        try {
            clipMgr = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipMgr?.addPrimaryClipChangedListener(clipListener)
        } catch (e: Exception) {
        }
        cleanCache()
        ScreenRecordService.onChange = {
            ui.post { try { if (::root.isInitialized) renderAll() } catch (e: Exception) { } }
        }
    }

    override fun onDestroy() {
        ScreenRecordService.onChange = null
        try { prefs.unregisterOnSharedPreferenceChangeListener(prefListener) } catch (e: Exception) { }
        try { clipMgr?.removePrimaryClipChangedListener(clipListener) } catch (e: Exception) { }
        stopVoice()
        saveDict(true)
        io.shutdownNow()
        super.onDestroy()
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::root.isInitialized) renderAll()
    }

    override fun onCreateInputView(): View {
        root = object : LinearLayout(this) {
            // ملاحظة: السحب للمسح صار فقط على زر المسح نفسه (انظر key())
            override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
                lastTouchAt = SystemClock.uptimeMillis()
                return false
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        content = object : LinearLayout(this) {
            private var snapX = 0f
            private var snapY = 0f

            // الحساسية العالية: اللمسة اللي تقع بالفراغ بين الأزرار تنحسب لأقرب زر
            override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
                if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                    val s = gapSnap(this, ev.x, ev.y)
                    snapX = s.first
                    snapY = s.second
                }
                if (snapX == 0f && snapY == 0f) return super.dispatchTouchEvent(ev)
                val moved = MotionEvent.obtain(ev)
                moved.offsetLocation(snapX, snapY)
                val handled = super.dispatchTouchEvent(moved)
                moved.recycle()
                return handled
            }
        }.apply { orientation = LinearLayout.VERTICAL }
        renderAll()
        return root
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        val hadShift = shift
        shift = false; capsLock = false
        // فتح جديد للكيبورد: يرجع دائماً لوحة الأحرف (مو أرقام/سمايلات)
        if (!restarting) resetPanels()
        fieldNoSug = computeNoSug(info)
        trSeg.setLength(0)
        ui.removeCallbacks(trRun)
        inputStartAt = SystemClock.uptimeMillis()
        // القراءة من التطبيق تنتظر رده (وبتقسيم الشاشة ممكن يتأخر ويعلّق الكيبورد)، فنقرأ فقط إذا الترجمة شغّالة
        snapAfter = if (!trActive()) "" else
            try { currentInputConnection?.getTextAfterCursor(300, 0)?.toString() ?: "" } catch (e: Exception) { "" }
        if (!::root.isInitialized) return
        // بعض التطبيقات تعيد تشغيل الإدخال أثناء الكتابة: إعادة رسم الأزرار وقتها تضيّع الضغطة،
        // فنعيد الرسم فقط إذا تغيّر شي فعلاً
        val sig = "${info?.inputType}|${info?.imeOptions}|$fieldNoSug"
        if (!restarting || needsRender || hadShift || sig != fieldSig) {
            fieldSig = sig
            renderAll()
        } else {
            updateSuggestions()
        }
    }

    /** يرجّع الكيبورد للأحرف: يُغلق أي لوحة (سمايلات، ترجمة، ضبط...) عند إخفاء الكيبورد */
    private fun resetPanels() {
        needsRender = true
        vaultUnlocked = false; vaultSettingPin = false; pinBuf.setLength(0); pinFirst = null; pinMsg = ""; recoveryMode = false; recCodeToShow = null
        stopVoice()
        panel = P_KEYS
        // لوحة الأرقام/الرموز (سامسونج) ترجع للأحرف
        if (mode == SYM) mode = lastLetterMode
        samPage = 0
        shift = false
        showSettings = false
        editMode = false
        selId = null
        kbBuf.setLength(0)
        cachedPanel = null
        cachedKind = -1
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        resetPanels()
        dismissPreview()
        saveDict()
        super.onFinishInputView(finishingInput)
    }

    override fun onWindowHidden() {
        resetPanels()
        dismissPreview()
        super.onWindowHidden()
    }

    override fun onWindowShown() {
        super.onWindowShown()
        // ما نرسم مرتين: onStartInputView يرسم عادةً قبل ظهور النافذة
        if (::root.isInitialized && needsRender) renderAll()
    }

    override fun onUpdateSelection(
        oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int,
        candidatesStart: Int, candidatesEnd: Int
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        if (::root.isInitialized) {
            detectPaste(oldSelStart, oldSelEnd, newSelStart, newSelEnd)
            updateSuggestions()
            if (panel == P_GIF && (hubTab == TAB_GIF || hubTab == TAB_STK)) {
                ui.removeCallbacks(gifRun)
                ui.postDelayed(gifRun, 600)
            }
        }
    }

    /** إذا انلصق نص من خارج الكيبورد والترجمة التلقائية شغّالة، يترجمه مثل المكتوب */
    private fun detectPaste(oS: Int, oE: Int, nS: Int, nE: Int) {
        if (!trActive()) return
        val ic = currentInputConnection ?: return
        val after = try { ic.getTextAfterCursor(300, 0)?.toString() ?: "" } catch (e: Exception) { return }
        val prevAfter = snapAfter
        snapAfter = after
        if (nS != nE || oS < 0 || nS - oS < 2) return
        val now = SystemClock.uptimeMillis()
        if (now - lastTouchAt < 700 || now < ownEditUntil || now - inputStartAt < 800) return
        val n = nS - oS
        if (n > 3000) return
        // الإدراج يترك النص بعد المؤشر كما هو؛ أما تحريك المؤشر فيغيّره
        if (after != prevAfter) return
        val ins = try { ic.getTextBeforeCursor(n, 0)?.toString() } catch (e: Exception) { null } ?: return
        if (ins.length != n || ins.isBlank()) return
        trSeg.setLength(0)
        trSeg.append(ins)
        trGen++
        ui.removeCallbacks(trRun)
        ui.postDelayed(trRun, 250)
    }

    private fun computeNoSug(info: EditorInfo?): Boolean {
        val t = info?.inputType ?: return false
        val cls = t and InputType.TYPE_MASK_CLASS
        val v = t and InputType.TYPE_MASK_VARIATION
        if (cls != InputType.TYPE_CLASS_TEXT) return true
        if (v == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
            v == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
            v == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
            v == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
            v == InputType.TYPE_TEXT_VARIATION_URI
        ) return true
        return (t and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) != 0
    }

    // ================= المظهر =================

    private fun isNight() =
        (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES

    /** 1 = نهاري، 2 = ليلي، 3 = صورة */
    private fun themeKind(): Int = when (prefs.getInt("theme", 0)) {
        1 -> 1
        2 -> 2
        3 -> if (loadBg() != null) 3 else 1
        else -> if (isNight()) 2 else 1
    }

    private fun loadBg(): Bitmap? {
        val f = File(filesDir, "kbbg.jpg")
        if (!f.exists()) return null
        val stamp = f.lastModified()
        if (bgCache == null || stamp != bgStamp) {
            bgCache = try { BitmapFactory.decodeFile(f.path) } catch (e: Exception) { null }
            bgStamp = stamp
        }
        return bgCache
    }

    private fun computePal(): Pal {
        val acc = ACCENTS[prefs.getInt("accent", 0).coerceIn(0, ACCENTS.size - 1)]
        // سامسونج: كل المفاتيح بنفس اللون الغامق/الفاتح مع إطار رفيع
        if (kbStyle in FLAT_PAL_STYLES) {
            when (themeKind()) {
                2 -> return Pal(
                    0xFF18181A.toInt(), 0xFF262628.toInt(), 0xFF262628.toInt(), Color.WHITE,
                    0xFFA8A8AD.toInt(), 0xFF202022.toInt(), 0xFF000000.toInt(), acc
                )
                1 -> return Pal(
                    0xFFE9EAEC.toInt(), Color.WHITE, Color.WHITE, 0xFF1B1B1D.toInt(),
                    0xFF5F6368.toInt(), 0xFFDDDFE3.toInt(), 0xFFB0B3B8.toInt(), acc
                )
            }
        }
        return when (themeKind()) {
            2 -> Pal(
                0xFF2A2A2C.toInt(), 0xFF6A6A6D.toInt(), 0xFF4A4A4D.toInt(), Color.WHITE,
                0xFFC7C7CC.toInt(), 0xFF1C1C1E.toInt(), 0xFF0A0A0B.toInt(), acc
            )
            3 -> Pal(
                0x00000000, 0xD9FFFFFF.toInt(), 0xB3AEB4BE.toInt(), Color.BLACK,
                0xFF2C2C2E.toInt(), 0xDDF2F2F7.toInt(), 0x66000000, acc
            )
            else -> Pal(
                0xFFD1D4DA.toInt(), Color.WHITE, 0xFFADB3BC.toInt(), Color.BLACK,
                0xFF3C3C43.toInt(), 0xFFE8EAEE.toInt(), 0xFF898A8D.toInt(), acc
            )
        }
    }

    private fun makeBackground(): Drawable {
        if (themeKind() == 3) {
            val b = loadBg()
            if (b != null) return BgDrawable(b)
        }
        return ColorDrawable(pal.bg)
    }

    private fun applyPadding() {
        root.setPadding(dp(3 + padL), dp(4), dp(3 + padR), dp(6 + padB))
    }

    // ================= الحفظ والتحميل =================

    private fun loadCustomKeys() {
        customKeys.clear()
        try {
            val a = JSONArray(prefs.getString("customKeys", "[]") ?: "[]")
            for (i in 0 until a.length()) {
                val t = a.getString(i)
                if (t.isNotEmpty()) customKeys.add(t)
            }
        } catch (e: Exception) {
        }
    }

    /** يقرأ القواميس الجاهزة بخيط خلفي حسب اختيار المستخدم */
    private fun loadBaseDict() {
        val srcs = mutableListOf<String>()
        if (prefs.getBoolean("dictIq", true)) srcs.add(DICT_IQ)
        if (prefs.getBoolean("dictAr", true)) srcs.add(DICT_AR)
        if (prefs.getBoolean("dictEn", true)) srcs.add(DICT_EN)
        io.execute {
            val words = LinkedHashSet<String>()
            val next = HashMap<String, MutableList<String>>()
            for (src in srcs) {
                try {
                    src.lineSequence().let { lines ->
                        for (line in lines) {
                            val t = line.trim()
                            if (t.isEmpty() || t.startsWith("#")) continue
                            val ws = t.lowercase().split(" ").filter { it.isNotEmpty() }
                            ws.forEach { words.add(it) }
                            for (i in 0 until ws.size - 1) {
                                val l = next.getOrPut(ws[i]) { ArrayList() }
                                if (ws[i + 1] !in l) l.add(ws[i + 1])
                            }
                        }
                    }
                } catch (e: Exception) {
                }
            }
            baseWords = words.toList()
            baseNext = next
        }
    }

    /** تغييرات جاءت من شاشة الإعدادات الكاملة: نعيد القراءة ونرسم الكيبورد فوراً (معاينة حيّة) */
    private fun onExternalPrefs() {
        try {
            recentEmoji.clear()
            loadPrefs()
            loadCustomKeys()
            loadBaseDict()
            val cmd = (prefs.getString("cmd", "") ?: "").substringBefore(":")
            if (cmd.isNotEmpty()) {
                when (cmd) {
                    "edit" -> { panel = P_KEYS; showSettings = false; editMode = true; selId = null }
                    "reset" -> resetAll()
                    "cleardict" -> { dict.clear(); bigrams.clear(); dictDirty = 1; saveDict() }
                }
                prefs.edit().remove("cmd").apply()
            }
            if (::root.isInitialized) renderAll()
        } catch (e: Exception) {
        }
    }

    private fun openSettingsApp() {
        try {
            startActivity(Intent(this, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            toast("تعذّر فتح الإعدادات")
        }
    }

    /** يكتب المفتاح المخصص: الكلمة بعدها مسافة، والسمايل بدون مسافة */
    private fun typeCustom(t: String) {
        type(t)
        if (t.any { it.isLetter() }) type(" ")
    }

    private fun loadPrefs() {
        heightScale = prefs.getFloat("hs", 1f).coerceIn(0.5f, 1.6f)
        gapDp = prefs.getInt("gap", 5).coerceIn(0, 16)
        padL = prefs.getInt("padL", 0).coerceAtLeast(0)
        padR = prefs.getInt("padR", 0).coerceAtLeast(0)
        padB = prefs.getInt("padB", 0).coerceAtLeast(0)
        touchSens = prefs.getInt("touchSens", 50).coerceIn(0, 100)
        lpDelay = prefs.getInt("lpDelay", 380).coerceIn(150, 700)
        arVar = prefs.getInt("arVar", 0).coerceIn(0, arVariants.size - 1)
        enVar = prefs.getInt("enVar", 0).coerceIn(0, enVariants.size - 1)
        if (!prefs.getBoolean("mig5", false)) {
            arVar = 5
            prefs.edit().putInt("arVar", 5).putBoolean("mig5", true).apply()
        }
        if (!prefs.getBoolean("mig6", false)) {
            arVar = 6
            prefs.edit().putInt("arVar", 6).putBoolean("mig6", true).apply()
        }
        kbStyle = prefs.getInt("kbStyle", 0).coerceIn(0, KB_STYLES.size - 1)
        samAr = prefs.getBoolean("samAr", false)
        // ترحيل لمرة واحدة: الشكل الافتراضي سامسونج + ترتيب الأحرف مثل الصورة
        if (!prefs.getBoolean("mig9", false)) {
            kbStyle = 1
            arVar = 5
            prefs.edit().putInt("kbStyle", 1).putInt("arVar", 5).putBoolean("mig9", true).apply()
        }
        prefs.getString("recentEmoji", "")?.split(" ")?.filter { it.isNotEmpty() }?.let { recentEmoji.addAll(it) }
        fontScale = prefs.getFloat("fs", 1f).coerceIn(0.6f, 1.5f)
        sugOn = prefs.getBoolean("sug", true)
        hapticOn = prefs.getBoolean("hap", true)
        voiceLang = prefs.getString("voiceLang", "ar-IQ") ?: "ar-IQ"
        prefs.getString("tbHidden", null)?.split(",")?.filter { it in toolIds && it != "set" }?.let {
            hiddenTools.clear(); hiddenTools.addAll(it)
        }
        try {
            prefs.getString("hiddenK", null)?.let { js ->
                val a = JSONArray(js)
                hiddenKeys.clear()
                for (i in 0 until a.length()) hiddenKeys.add(a.getString(i))
            }
        } catch (e: Exception) {
            hiddenKeys.clear()
        }
        prefs.getString("tbOrder", null)?.split(",")?.filter { it in toolIds }?.distinct()?.let { saved ->
            val full = saved + toolIds.filter { it !in saved }
            toolOrder.clear(); toolOrder.addAll(full)
        }
        soundOn = prefs.getBoolean("snd", false)
        numRow = prefs.getBoolean("numRow", false)
        hideHints = prefs.getBoolean("hideHints", false)
        trLang = prefs.getString("trLang", "en") ?: "en"
        try {
            prefs.getString("layouts3", null)?.let { s ->
                val o = JSONObject(s)
                o.keys().forEach { k ->
                    val ra = o.getJSONArray(k)
                    val rows = mutableListOf<MutableList<String>>()
                    for (i in 0 until ra.length()) {
                        val r = ra.getJSONArray(i)
                        val l = mutableListOf<String>()
                        for (j in 0 until r.length()) l.add(r.getString(j))
                        rows.add(l)
                    }
                    layouts[k.toInt()] = rows
                }
            }
            // زر تغيير اللغة انحذف: تبديل اللغة صار بالسحب يمين/يسار على المسافة
            val mig10 = !prefs.getBoolean("mig10", false)
            layouts.values.forEach { rows ->
                rows.forEach { r ->
                    r.removeAll { it == "::LANG" }
                    if (mig10) {
                        // حذف @?! والفاصلة من الصف السفلي وإضافة زر السمايل إن ناقص
                        r.removeAll { it == "::SYM2" || it == "::COMMA" }
                        val si = r.indexOf("::SYM")
                        if (si >= 0 && "::SPACE" in r && "::EMOJI" !in r && "::NUM" !in r) r.add(si + 1, "::EMOJI")
                    }
                }
                rows.removeAll { it.isEmpty() }
            }
            if (mig10) prefs.edit().putBoolean("mig10", true).apply()
            // ترحيل لمرة واحدة: زر السمايل يم زر الأرقام دائماً، وحذف صف 🌐/🎤 القديم
            if (!prefs.getBoolean("mig7", false)) {
                layouts.remove(106)
                layouts.values.forEach { rows ->
                    rows.removeAll { r -> r.any { it == "::FILL" || it == "::MIC" } }
                    rows.forEach { r ->
                        val si = r.indexOf("::SYM")
                        if (si >= 0 && "::EMOJI" !in r) r.add(si + 1, "::EMOJI")
                    }
                }
                prefs.edit().putBoolean("mig7", true).apply()
            }
            // ترحيل: صف الرموز الجديد (بدل الأرقام) - نعيد بناء تخطيط الرموز المحفوظ
            if (!prefs.getBoolean("mig13", false)) {
                layouts.keys.removeAll { it % 1000 >= 300 }
                prefs.edit().putBoolean("mig13", true).apply()
            }
            // ترحيل: رجوع زر السمايل بلوحة الأحرف (الاستبدال بـ123 يصير فقط داخل الرموز)
            if (!prefs.getBoolean("mig12", false)) {
                layouts.forEach { (k, rows) ->
                    if (k % 1000 < 300) rows.forEach { r ->
                        val ni = r.indexOf("::NUM")
                        if (ni >= 0 && "::EMOJI" !in r) r[ni] = "::EMOJI"
                    }
                }
                prefs.edit().putBoolean("mig12", true).apply()
            }
            // ترحيل نهائي: نمسح تخطيط الرموز القديم (فيه صف الأرقام) ونحفظ الحذف فعلياً بالتخزين،
            // لأن القراءة من شاشة الإعدادات كانت ترجّع النسخة القديمة المخزّنة
            if (!prefs.getBoolean("mig14", false)) {
                layouts.keys.removeAll { it % 1000 >= 300 }
                layouts.forEach { (k, rows) ->
                    if (k % 1000 < 300) rows.forEach { r ->
                        val ni = r.indexOf("::NUM")
                        if (ni >= 0 && "::EMOJI" !in r) r[ni] = "::EMOJI"
                    }
                }
                val lj = JSONObject()
                for ((m, rows) in layouts) {
                    val ra = JSONArray()
                    rows.forEach { r -> ra.put(JSONArray(r)) }
                    lj.put(m.toString(), ra)
                }
                prefs.edit().putString("layouts3", lj.toString()).putBoolean("mig14", true).apply()
            }
            prefs.getString("params3", null)?.let { s ->
                val o = JSONObject(s)
                o.keys().forEach { k ->
                    val a = o.getJSONArray(k)
                    params[k] = floatArrayOf(a.getDouble(0).toFloat(), a.getDouble(1).toFloat())
                }
            }
            prefs.getString("merged3", null)?.let { s ->
                val o = JSONObject(s)
                o.keys().forEach { k ->
                    val a = o.getJSONArray(k)
                    val l = mutableListOf<String>()
                    for (i in 0 until a.length()) l.add(a.getString(i))
                    merged[k] = l
                }
            }
            // ترحيل لمرة واحدة: كل التخطيطات العربية تُبنى من جديد بشكل سامسونج
            if (!prefs.getBoolean("mig8", false)) {
                layouts.keys.removeAll { it in 100..106 }
                merged.keys.removeAll { (it.substringBefore("|").toIntOrNull() ?: 0) in 100..106 }
                prefs.edit().putBoolean("mig8", true).apply()
            }
        } catch (e: Exception) {
            layouts.clear()
            params.clear()
            merged.clear()
        }
    }

    private fun savePrefs() {
        val lj = JSONObject()
        for ((m, rows) in layouts) {
            val ra = JSONArray()
            rows.forEach { r -> ra.put(JSONArray(r)) }
            lj.put(m.toString(), ra)
        }
        val pj = JSONObject()
        for ((k, v) in params) {
            pj.put(k, JSONArray().put(v[0].toDouble()).put(v[1].toDouble()))
        }
        val mj = JSONObject()
        for ((k, v) in merged) mj.put(k, JSONArray(v))
        prefs.edit()
            .putString("layouts3", lj.toString())
            .putString("merged3", mj.toString())
            .putFloat("fs", fontScale)
            .putBoolean("sug", sugOn)
            .putBoolean("hap", hapticOn)
            .putString("voiceLang", voiceLang)
            .putString("tbOrder", toolOrder.joinToString(","))
            .putString("tbHidden", hiddenTools.joinToString(","))
            .putString("hiddenK", JSONArray(hiddenKeys.toList()).toString())
            .putBoolean("snd", soundOn)
            .putBoolean("numRow", numRow)
            .putBoolean("hideHints", hideHints)
            .putString("params3", pj.toString())
            .putFloat("hs", heightScale)
            .putInt("gap", gapDp)
            .putInt("padL", padL)
            .putInt("padR", padR)
            .putInt("padB", padB)
            .putInt("arVar", arVar)
            .putInt("enVar", enVar)
            .putInt("kbStyle", kbStyle)
            .putBoolean("samAr", samAr)
            .apply()
    }

    private fun resetAll() {
        layouts.clear()
        params.clear()
        merged.clear()
        fontScale = 1f
        heightScale = 1f
        gapDp = 5
        padL = 0; padR = 0; padB = 0
        touchSens = 50; lpDelay = 380
        arVar = 5; enVar = 0
        kbStyle = 1; samPage = 0; samAr = false
        numRow = false
        hideHints = false
        selId = null
        toolOrder.clear(); toolOrder.addAll(toolIds)
        hiddenTools.clear(); hiddenKeys.clear()
        savePrefs()
    }

    private fun giphyKey(): String {
        val k = (prefs.getString("giphy", "") ?: "").trim()
        if (k.isNotEmpty()) return k
        return if (Config.GIPHY_KEY.startsWith("PUT_")) "" else Config.GIPHY_KEY
    }

    // ================= تخطيط الأزرار =================

    /** مفتاح التخطيط: تخطيطات سامسونج لها مفاتيح منفصلة (+1000) حتى ما تختلط مع آيفون */
    private fun samRow(): Boolean = KB_STYLES.getOrNull(kbStyle)?.samRow ?: false

    private fun lk(): Int = (if (samRow()) 1000 else 0) + when (mode) {
        AR -> 100 + arVar
        EN -> 200 + enVar
        else -> 300
    }

    private fun defaultLayoutFor(key: Int): MutableList<MutableList<String>> {
        val sam = key >= 1000
        val k = key % 1000
        fun chars(s: String) = s.map { it.toString() }.toMutableList()
        val rows = mutableListOf<MutableList<String>>()
        if (k >= 300) {
            rows.add(chars(symRows[0]))
            rows.add(chars(symRows[1]))
            rows.add((chars(symRows[2]) + "::DEL").toMutableList())
        } else {
            val isAr = k < 200
            val src = if (isAr) arVariants[(k - 100).coerceIn(0, arVariants.size - 1)].second
            else enVariants[(k - 200).coerceIn(0, enVariants.size - 1)].second
            if (isAr) arMergesFor(k - 100).forEach { (t, ex) -> merged["$key|$t"] = ex.toMutableList() }
            // نخزّن الترتيب كما يظهر على الشاشة (من اليسار لليمين)
            fun v(s: String) = if (isAr) chars(s).reversed().toMutableList() else chars(s)
            val compact = isAr   // كل العربي بدون صف أرقام وبدون Shift مثل سامسونج
            if (!compact) rows.add(chars("1234567890"))
            rows.add(v(src[0]))
            rows.add(v(src[1]))
            if (compact) rows.add((v(src[2]) + "::DEL").toMutableList())
            else rows.add((listOf("::SHIFT") + v(src[2]) + "::DEL").toMutableList())
        }
        // صف سفلي موحّد لكل الأشكال: 123 | سمايل | مسافة | . | إدخال (بدون @?! وبدون فاصلة)
        if (sam && k >= 300) {
            rows.add(mutableListOf("::SYM", "::NUM", "::SPACE", "::DOT", "::ENTER"))
        } else if (k == 106 && !sam) {
            // صف سفلي: 123 | سمايل | مسافة | تشكيل | إدخال
            rows.add(mutableListOf("::SYM", "::EMOJI", "::SPACE", "::HARAKA", "::ENTER"))
        } else {
            rows.add(mutableListOf("::SYM", "::EMOJI", "::SPACE", "::DOT", "::ENTER"))
        }
        return rows
    }

    private fun layoutFor(k: Int = lk()) = layouts.getOrPut(k) { defaultLayoutFor(k) }

    private fun param(id: String) = params.getOrPut("${lk()}|$id") { floatArrayOf(1f, 1f) }

    private fun find(id: String): Pair<Int, Int>? {
        val rows = layoutFor()
        for (r in rows.indices) {
            val i = rows[r].indexOf(id)
            if (i >= 0) return Pair(r, i)
        }
        return null
    }

    private fun moveH(d: Int) {
        val id = selId ?: return
        val (r, i) = find(id) ?: return
        val row = layoutFor()[r]
        val j = i + d
        if (j !in row.indices) return
        Collections.swap(row, i, j)
        savePrefs(); renderContent()
    }

    private fun moveV(d: Int) {
        val id = selId ?: return
        val (r, i) = find(id) ?: return
        val rows = layoutFor()
        rows[r].removeAt(i)
        val t = r + d
        when {
            t < 0 -> rows.add(0, mutableListOf(id))
            t >= rows.size -> rows.add(mutableListOf(id))
            else -> rows[t].add(min(i, rows[t].size), id)
        }
        rows.removeAll { it.isEmpty() }
        savePrefs(); renderContent()
    }

    private fun resize(dw: Float, dh: Float) {
        val id = selId ?: return
        val p = param(id)
        p[0] = (p[0] + dw).coerceIn(0.4f, 3f)
        p[1] = (p[1] + dh).coerceIn(0.4f, 3f)
        savePrefs(); renderContent()
    }

    private fun setVariant(i: Int) {
        val base = if (mode == SYM) lastLetterMode else mode
        if (base == AR) arVar = i else enVar = i
        selId = null
        savePrefs()
        renderAll()
    }

    // ================= الرسم العام =================

    private fun renderAll() {
        needsRender = false
        dismissPreview()
        cachedPanel = null
        cachedKind = -1
        sugViews = emptyList()
        sugBar = null
        clipChip = null
        typingMode = false
        ui.removeCallbacks(idleRun)
        pal = computePal()
        root.background = makeBackground()
        applyPadding()
        root.removeAllViews()
        val tb = toolbar()
        toolbarView = tb
        root.addView(tb)
        if (sugActive()) root.addView(suggestionBar())
        applyTopMode()
        if (editMode && !showSettings && panel == P_KEYS) root.addView(editPanel())
        root.addView(content)
        renderContent()
        updateSuggestions()
    }

    private fun renderContent() {
        dismissPreview()
        content.removeAllViews()
        if (showSettings && panel == P_KEYS) {
            content.addView(settingsPage())
            return
        }
        if (panel != P_VOICE) stopVoice()
        when (panel) {
            P_KEYS -> renderKeys()
            P_GIF, P_TR -> {
                val old = cachedPanel
                val pv: View = if (old != null && cachedKind == panel) old else {
                    val nv = if (panel == P_GIF) hubPanel() else translatePanel()
                    cachedPanel = nv
                    cachedKind = panel
                    nv
                }
                content.addView(pv)
                if (panel == P_TR || hubTab == TAB_GIF || hubTab == TAB_STK) renderKeys()
            }
            P_FONT -> content.addView(fontsPanel())
            P_CLIP -> { captureClip(); content.addView(clipPanel()) }
            P_VOICE -> content.addView(voicePanel())
            P_ATTACH -> content.addView(attachPanel())
            P_VAULT -> content.addView(vaultPanel())
        }
    }

    private fun togglePanel(p: Int) {
        panel = if (panel == p) P_KEYS else p
        vaultAdd = false; vaultSelect = false; vaultSel.clear(); vaultConfirmDel = false
        if (panel != P_VAULT) { vaultUnlocked = false; vaultSettingPin = false; pinBuf.setLength(0); pinFirst = null; recoveryMode = false; recCodeToShow = null }
        showSettings = false
        editMode = false
        selId = null
        kbBuf.setLength(0)
        renderAll()
    }

    private fun backToKeys() {
        vaultUnlocked = false; recoveryMode = false; recCodeToShow = null
        panel = P_KEYS
        kbBuf.setLength(0)
        showSettings = false
        editMode = false
        selId = null
        savePrefs()
        renderAll()
    }

    private fun toolbar(): View {
        // نرتّب الأزرار يدوياً (من اليسار لليمين) حتى يكون رجوع والسمايلات بأقصى اليمين
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        toolOrder.filter { it !in hiddenTools }.forEach { id ->
            when (id) {
                "set" -> row.addView(toolBtn("⚙", false, 1f) { openSettingsApp() })
                "clip" -> row.addView(toolBtn("📋", panel == P_CLIP, 1f) { togglePanel(P_CLIP) })
                "num" -> row.addView(toolBtn("123", panel == P_KEYS && mode == SYM && samPage == 0, 1f) { openNumbers() })
                "font" -> row.addView(toolBtn("𝓐", panel == P_FONT || activeStyle != null, 1f) { togglePanel(P_FONT) })
                "tr" -> row.addView(toolBtn(if (trAuto) "文A·" + trLang.uppercase() else "文A", trAuto || panel == P_TR, if (trAuto) 1.5f else 1f) {
                    togglePanel(P_TR)
                })
                "mic" -> row.addView(toolBtn("🎤", panel == P_VOICE, 1f) { togglePanel(P_VOICE) })
                "shot" -> row.addView(toolBtn("📸", false, 1f) { takeScreenshot() })
                "attach" -> row.addView(toolBtn("📎", panel == P_ATTACH, 1f) { togglePanel(P_ATTACH) })
                "vault" -> row.addView(toolBtn("🔒", panel == P_VAULT, 1f) { togglePanel(P_VAULT) })
                "rec" -> row.addView(toolBtn(if (ScreenRecordService.running) "⏹" else "🔴", ScreenRecordService.running, 1f) { toggleRecord() })
            }
        }
        if (panel != P_KEYS || showSettings) {
            row.addView(toolBtn("⌨ رجوع", true, 1.2f) { backToKeys() })
        }
        return row
    }

    // ================= زر عائم لنسخ نص أي برنامج =================

    private fun floatIsOn(translate: Boolean) =
        if (translate) ScreenshotService.trFloatOn() else ScreenshotService.copyFloatOn()

    private fun toggleFloat(translate: Boolean) {
        if (ScreenshotService.instance == null) {
            toast("فعّل خدمة \"كيبوردي - لقطة الشاشة\" من إمكانية الوصول (تُستخدم أيضاً لنسخ النص)")
            try {
                startActivity(
                    Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (e: Exception) {
            }
            return
        }
        val on = !floatIsOn(translate)
        ScreenshotService.setFloat(translate, on)
        toast(if (!on) "انغلق الزر العائم" else if (translate) "ظهر زر الترجمة العائم 🌐" else "ظهر زر النسخ العائم 📄")
        ui.postDelayed({ renderAll() }, 300)
    }

    /** يخفي الكيبورد ثم ينفّذ لقطة الشاشة (تُحفظ في المعرض). يحتاج تفعيل الخدمة مرة واحدة */
    private fun takeScreenshot() {
        if (Build.VERSION.SDK_INT < 28) {
            toast("لقطة الشاشة تحتاج أندرويد 9 أو أحدث")
            return
        }
        if (ScreenshotService.instance == null) {
            toast("فعّل خدمة \"كيبوردي - لقطة الشاشة\" من إمكانية الوصول")
            try {
                startActivity(
                    Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (e: Exception) {
            }
            return
        }
        requestHideSelf(0)
        ui.postDelayed({
            if (!ScreenshotService.shoot()) toast("تعذّرت لقطة الشاشة")
        }, 600)
    }

    /** زر تسجيل الشاشة: ضغطة تبدأ (بعد موافقة النظام)، وضغطة ثانية (⏹) توقف وتحفظ بالمعرض */
    private fun toggleRecord() {
        if (ScreenRecordService.running) {
            ScreenRecordService.stop()
            return
        }
        requestHideSelf(0)
        ui.postDelayed({
            try {
                startActivity(Intent(this, ScreenRecordActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (e: Exception) {
                toast("تعذّر بدء تسجيل الشاشة")
            }
        }, 400)
    }

    private fun toolOrderRow(): View {
        val icons = mapOf(
            "set" to "⚙", "clip" to "📋", "num" to "123", "font" to "𝓐",
            "tr" to "文A", "mic" to "🎤", "shot" to "📸", "attach" to "📎", "vault" to "🔒", "rec" to "🔴"
        )
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        toolOrder.forEachIndexed { i, id ->
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            cell.addView(label(icons[id] ?: id, 16f, pal.text).apply { gravity = Gravity.CENTER })
            val arrows = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutDirection = View.LAYOUT_DIRECTION_LTR
            }
            arrows.addView(pill("◀", 1f, pal.key, 32, 13f) {
                if (i > 0) {
                    java.util.Collections.swap(toolOrder, i, i - 1)
                    savePrefs(); renderAll()
                }
            })
            arrows.addView(pill("▶", 1f, pal.key, 32, 13f) {
                if (i < toolOrder.size - 1) {
                    java.util.Collections.swap(toolOrder, i, i + 1)
                    savePrefs(); renderAll()
                }
            })
            cell.addView(arrows)
            if (id != "set") {
                val off = id in hiddenTools
                val eye = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                eye.addView(pill(if (off) "🚫" else "👁", 1f, if (off) SELECT_BG else pal.key, 32, 13f) {
                    if (off) hiddenTools.remove(id) else hiddenTools.add(id)
                    savePrefs(); renderAll()
                })
                cell.addView(eye)
            }
            row.addView(cell)
        }
        return row
    }

    private fun toolBtn(text: String, active: Boolean, weight: Float, click: () -> Unit): TextView =
        TextView(this).apply {
            this.text = text
            gravity = Gravity.CENTER
            textSize = 14f
            setTextColor(if (active) Color.WHITE else pal.text)
            background = if (active) rounded(pal.accent, 16) else null
            layoutParams = LinearLayout.LayoutParams(0, dp(34), weight).apply {
                setMargins(dp(2), dp(2), dp(2), dp(2))
            }
            setOnClickListener {
                fx(it)
                click()
            }
            pressFx(this)
        }

    // ================= لوحة الضبط والتعديل =================

    private val setTabs = listOf("🎨 المظهر", "📐 الحجم", "⌨ الأحرف", "🔘 الأزرار", "📳 التفاعل")

    private fun closeSettings() {
        showSettings = false; editMode = false; selId = null
        savePrefs(); renderAll()
    }

    /** صفحة الضبط: تحلّ مكان الكيبورد بالكامل، مقسّمة إلى تبويبات */
    private fun settingsPage(): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(pal.panel, 12)
            setPadding(dp(8), dp(4), dp(8), dp(4))
            layoutParams = LinearLayout.LayoutParams(MATCH, maxOf(panelHeight(), dp(300)))
        }

        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        head.addView(pill("↺ افتراضي", 1.2f, pal.key, 36, 13f) {
            resetAll(); renderAll()
        })
        head.addView(label("⚙ الضبط", 15f, pal.text).apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, WRAP, 1.4f)
        })
        head.addView(pill("✔ إغلاق", 1.2f, pal.accent, 36, 13f) { closeSettings() })
        box.addView(head)

        box.addView(hScroll(*setTabs.mapIndexed { i, n ->
            chip(n, i == setTab) { setTab = i; setScroll = 0; renderContent() }
        }.toTypedArray()))

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(2), dp(2), dp(2), dp(8))
        }
        val dm = resources.displayMetrics
        val maxSide = (dm.widthPixels / dm.density * 0.45f).toInt()
        val sideStep = (dm.widthPixels / dm.density * 0.25f).toInt()
        val base = if (mode == SYM) lastLetterMode else mode

        when (setTab) {
            0 -> {
                val th = prefs.getInt("theme", 0)
                col.addView(section("شكل الكيبورد"))
                col.addView(hScroll(*KB_STYLES.mapIndexed { i, st ->
                    chip(st.name, kbStyle == i) { setKbStyle(i) }
                }.toTypedArray()))
                col.addView(label("زر 123 يفتح لوحة الأرقام بكل الأشكال. تغيير اللغة: اسحب يمين أو يسار على المسافة. تحريك المؤشر: اضغط مطوّلاً على المسافة ثم حرّك إصبعك", 11f))
                col.addView(section("نمط الكيبورد"))
                col.addView(hScroll(
                    chip("🌗 تلقائي", th == 0) { applyKbTheme(0) },
                    chip("☀️ نهاري", th == 1) { applyKbTheme(1) },
                    chip("🌙 ليلي", th == 2) { applyKbTheme(2) },
                    chip("🖼️ صورة", th == 3) {
                        if (File(filesDir, "kbbg.jpg").exists()) applyKbTheme(3) else openPicker()
                    },
                    chip("📂 تغيير الصورة", false) { openPicker() }
                ))
                val ac = prefs.getInt("accent", 0)
                col.addView(section("لون التمييز"))
                col.addView(hScroll(*ACCENTS.mapIndexed { i, c ->
                    colorChip(c, i == ac) {
                        prefs.edit().putInt("accent", i).apply(); renderAll()
                    }
                }.toTypedArray()))
            }
            1 -> {
                col.addView(label("التغييرات تظهر على الكيبورد بعد الإغلاق", 11f))
                col.addView(section("الحجم"))
                col.addView(sliderRow("↕ الارتفاع", 50, 160, (heightScale * 100).toInt(), { "$it%" }, 1) {
                    heightScale = it / 100f
                })
                col.addView(sliderRow("🔠 الأحرف", 60, 150, (fontScale * 100).toInt(), { "$it%" }, 1) {
                    fontScale = it / 100f
                })
                col.addView(sliderRow("↔ الفراغ", 0, 16, gapDp, { "$it" }, 1) {
                    gapDp = it
                })
                col.addView(section("الهوامش"))
                col.addView(sliderRow("◀ يسار", 0, maxSide, padL, { "$it" }, 1) {
                    padL = it; applyPadding()
                })
                col.addView(sliderRow("▶ يمين", 0, maxSide, padR, { "$it" }, 1) {
                    padR = it; applyPadding()
                })
                col.addView(sliderRow("▼ أسفل", 0, 60, padB, { "$it" }, 1) {
                    padB = it; applyPadding()
                })
                col.addView(section("وضع اليد الواحدة"))
                col.addView(hScroll(
                    chip("كامل", padL == 0 && padR == 0) { padL = 0; padR = 0; savePrefs(); renderAll() },
                    chip("يد يمين", padL > 0 && padR == 0) { padL = sideStep; padR = 0; savePrefs(); renderAll() },
                    chip("يد يسار", padR > 0 && padL == 0) { padL = 0; padR = sideStep; savePrefs(); renderAll() }
                ))
            }
            2 -> {
                val variants = if (base == AR) arVariants.map { it.first } else enVariants.map { it.first }
                val curVar = if (base == AR) arVar else enVar
                col.addView(section(if (base == AR) "ترتيب الأحرف (العربي)" else "ترتيب الأحرف (English)"))
                col.addView(hScroll(*variants.mapIndexed { i, n ->
                    chip(n, i == curVar) { setVariant(i) }
                }.toTypedArray()))
                col.addView(label("لتغيير ترتيب اللغة الأخرى: بدّل اللغة ثم افتح الضبط", 11f))
                col.addView(section("الأرقام والرموز"))
                col.addView(hScroll(
                    chip(if (numRow) "🔢 صف الأرقام: تشغيل" else "🔢 صف الأرقام: إيقاف", numRow) {
                        numRow = !numRow; savePrefs(); renderAll()
                    },
                    chip(if (hideHints) "🙈 الرموز خلف الحرف: مخفية" else "👁 الرموز خلف الحرف: ظاهرة", hideHints) {
                        hideHints = !hideHints; savePrefs(); renderAll()
                    }
                ))
            }
            3 -> {
                col.addView(section("الأزرار العلوية: ◀ ▶ للترتيب  •  👁 للإخفاء/الإظهار"))
                col.addView(toolOrderRow())
                col.addView(section("تعديل مفاتيح الكيبورد"))
                col.addView(hScroll(
                    chip("✏️ تعديل حجم ومكان الأزرار", false) {
                        showSettings = false; editMode = true; selId = null
                        savePrefs(); renderAll()
                    }
                ))
            }
            else -> {
                col.addView(section("الاقتراحات والتفاعل  •  محفوظ: ${dict.size} كلمة"))
                col.addView(hScroll(
                    chip(if (sugOn) "💡 الاقتراحات: تشغيل" else "💡 الاقتراحات: إيقاف", sugOn) {
                        sugOn = !sugOn; savePrefs(); renderAll()
                    },
                    chip(if (hapticOn) "📳 اهتزاز: تشغيل" else "📳 اهتزاز: إيقاف", hapticOn) {
                        hapticOn = !hapticOn; savePrefs(); renderAll()
                    },
                    chip(if (soundOn) "🔊 صوت: تشغيل" else "🔊 صوت: إيقاف", soundOn) {
                        soundOn = !soundOn; savePrefs(); renderAll()
                    }
                ))
                col.addView(section("البيانات"))
                col.addView(hScroll(
                    chip("🗑 مسح الكلمات المحفوظة", false) {
                        dict.clear(); bigrams.clear(); dictDirty = 1; saveDict()
                        toast("تم مسح الكلمات المحفوظة"); renderAll()
                    }
                ))
            }
        }

        val sv = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(MATCH, 0, 1f)
            addView(col)
        }
        sv.viewTreeObserver.addOnScrollChangedListener { setScroll = sv.scrollY }
        sv.post { sv.scrollTo(0, setScroll) }
        box.addView(sv)
        return box
    }

    /** شريط تعديل المفاتيح: يظهر فوق الكيبورد الحقيقي ليختار منه المستخدم الزر */
    private fun editPanel(): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(pal.panel, 12)
            setPadding(dp(8), dp(4), dp(8), dp(4))
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { setMargins(0, dp(2), 0, dp(4)) }
        }
        val btns = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        btns.addView(pill("⚙ للضبط", 1f, pal.key, 36, 13f) {
            editMode = false; selId = null
            savePrefs(); renderAll()
            openSettingsApp()
        })
        btns.addView(pill("✔ تم", 1f, pal.accent, 36, 13f) {
            editMode = false; selId = null
            savePrefs(); renderAll()
        })
        box.addView(btns)
        box.addView(ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(MATCH, dp(110))
            addView(editBar())
        })
        return box
    }

    private fun applyKbTheme(t: Int) {
        prefs.edit().putInt("theme", t).apply()
        renderAll()
    }

    private fun openPicker() {
        try {
            startActivity(
                Intent(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .putExtra("pick_bg", true)
            )
        } catch (e: Exception) {
            toast("افتح تطبيق كيبوردي واختر الصورة منه")
        }
    }

    private fun section(t: String): TextView =
        label(t, 12f).apply { setPadding(0, dp(8), 0, dp(2)) }

    private fun saveSoon() {
        ui.removeCallbacks(saveRun)
        ui.postDelayed(saveRun, 500)
    }

    /** زر يتكرر عند الضغط المطوّل (للزائد والناقص) */
    private fun holdBtn(text: String, step: () -> Unit): TextView {
        val tv = TextView(this)
        tv.text = text
        tv.gravity = Gravity.CENTER
        tv.setTextColor(pal.text)
        tv.textSize = 20f
        tv.background = rounded(pal.key, 8)
        tv.layoutParams = LinearLayout.LayoutParams(dp(38), dp(34)).apply {
            setMargins(dp(2), 0, dp(2), 0)
        }
        val rep = object : Runnable {
            override fun run() {
                step()
                ui.postDelayed(this, 90)
            }
        }
        tv.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    fx(v)
                    v.animate().scaleX(0.9f).scaleY(0.9f).setDuration(50).start()
                    step()
                    ui.postDelayed(rep, 400)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    ui.removeCallbacks(rep)
                    v.animate().scaleX(1f).scaleY(1f).setDuration(100).start()
                }
            }
            true
        }
        return tv
    }

    private fun sliderRow(
        name: String, lo: Int, hi: Int, value: Int,
        fmt: (Int) -> String, step: Int, onChange: (Int) -> Unit
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        var cur = value
        val nameTv = label(name, 13f, pal.text).apply {
            layoutParams = LinearLayout.LayoutParams(dp(66), WRAP)
        }
        val valueTv = label(fmt(value), 13f, pal.text).apply {
            layoutParams = LinearLayout.LayoutParams(dp(44), WRAP)
            gravity = Gravity.CENTER
        }
        val sb = SeekBar(this)
        sb.max = hi - lo
        sb.progress = (value - lo).coerceIn(0, hi - lo)
        sb.layoutParams = LinearLayout.LayoutParams(0, dp(36), 1f)

        fun setValue(nv: Int) {
            val c = nv.coerceIn(lo, hi)
            if (c == cur) return
            cur = c
            sb.progress = c - lo
            valueTv.text = fmt(c)
            onChange(c)
            saveSoon()
        }

        sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                if (fromUser) {
                    cur = p + lo
                    valueTv.text = fmt(cur)
                    onChange(cur)
                }
            }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) { savePrefs() }
        })
        row.addView(nameTv)
        row.addView(holdBtn("−") { setValue(cur - step) })
        row.addView(sb)
        row.addView(holdBtn("+") { setValue(cur + step) })
        row.addView(valueTv)
        return row
    }

    private fun editBar(): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val sel = selId
        col.addView(
            label(
                if (sel == null) "✏️ اضغط على أي زر في الكيبورد لتحديده (المخفية تظهر باهتة)" else "المحدد: ${keyName(sel)}",
                13f, SELECT_BG
            ).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(3), 0, dp(3))
            }
        )
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        fun b(l: String, f: () -> Unit) {
            r.addView(pill(l, 1f, pal.key, 38, 15f) { if (selId != null) f() })
        }
        b("◀") { moveH(-1) }
        b("▶") { moveH(1) }
        b("▲") { moveV(-1) }
        b("▼") { moveV(1) }
        b("↔+") { resize(0.15f, 0f) }
        b("↔−") { resize(-0.15f, 0f) }
        b("↕+") { resize(0f, 0.15f) }
        b("↕−") { resize(0f, -0.15f) }
        col.addView(r)

        val r2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        r2.addView(pill("🔗 ادمج بالأيسر", 1f, pal.key, 38, 12f) {
            if (selId != null) mergeInto(-1) else toast("حدد حرفاً أولاً")
        })
        r2.addView(pill("🔗 ادمج بالأيمن", 1f, pal.key, 38, 12f) {
            if (selId != null) mergeInto(1) else toast("حدد حرفاً أولاً")
        })
        r2.addView(pill("↩ فك الدمج", 1f, pal.key, 38, 12f) {
            if (selId != null) unmerge() else toast("حدد حرفاً أولاً")
        })
        col.addView(r2)

        val r3 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        val selHidden = sel != null && isHidden(sel)
        r3.addView(pill(if (selHidden) "👁 إظهار الزر المحدد" else "🚫 إخفاء الزر المحدد",
            1f, if (selHidden) SELECT_BG else pal.key, 38, 12f) {
            val id = selId
            if (id == null) toast("حدد زراً أولاً") else {
                val k = "${lk()}|$id"
                if (!hiddenKeys.remove(k)) hiddenKeys.add(k)
                savePrefs(); renderAll()
            }
        })
        col.addView(r3)
        return col
    }

    /** يدمج الحرف المحدد داخل الزر المجاور: يختفي ويظهر بالضغط المطوّل على الزر المجاور */
    private fun mergeInto(d: Int) {
        val id = selId ?: return
        if (id.startsWith("::")) { toast("الدمج للأحرف فقط"); return }
        val (r, i) = find(id) ?: return
        val row = layoutFor()[r]
        val j = i + d
        if (j !in row.indices || row[j].startsWith("::")) { toast("ما كو حرف بهذا الاتجاه"); return }
        val target = row[j]
        val lst = merged.getOrPut("${lk()}|$target") { mutableListOf() }
        lst.add(id)
        merged.remove("${lk()}|$id")?.let { lst.addAll(it) }
        row.removeAt(i)
        selId = target
        savePrefs()
        renderAll()
    }

    private fun unmerge() {
        val id = selId ?: return
        val ex = merged.remove("${lk()}|$id")
        if (ex == null) { toast("ما كو أحرف مدموجة بهذا الزر"); return }
        val (r, i) = find(id) ?: return
        layoutFor()[r].addAll(i + 1, ex)
        savePrefs()
        renderAll()
    }

    private fun keyName(id: String): String = when (id) {
        "::SHIFT" -> "Shift"
        "::DEL" -> "حذف"
        "::SYM" -> "@?! اختصارات"
        "::SYM2" -> "@?! رموز"
        "::NUM" -> "123 أرقام"
        "::LANG" -> "🌐 اللغة"
        "::SPACE" -> "مسافة"
        "::ENTER" -> "إدخال"
        "::COMMA" -> "فاصلة"
        "::DOT" -> "نقطة"
        "::EMOJI" -> "😊 سمايل"
        "::MIC" -> "🎤 صوت"
        "::HARAKA" -> "التشكيل"
        "::FILL" -> "فراغ"
        else -> id
    }

    // ================= الأزرار =================

    private val harakat = listOf("\u064E", "\u064F", "\u0650", "\u064B", "\u064C", "\u064D", "\u0651", "\u0652", "\u0670", "\u0640")

    private fun renderKeys() {
        // سامسونج: لوحة أرقام كاملة (4 أعمدة) عند الضغط على 123
        if (mode == SYM && samPage == 0 && !editMode) {
            content.addView(samNumpad())
            return
        }
        // صف الأرقام يُتحكّم به من الإعدادات (يُضاف في الأعلى فقط عند تفعيله)
        if (numRow && mode != SYM && !internalMode()) {
            val nr = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutDirection = View.LAYOUT_DIRECTION_LTR
            }
            "1234567890".forEach { nr.addView(keyFor(it.toString())) }
            content.addView(nr)
        }
        // صف المفاتيح المخصصة (سمايل/كلمات) من شاشة الإعدادات
        if (customKeys.isNotEmpty() && mode != SYM && !internalMode() && !editMode) {
            val cr = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutDirection = View.LAYOUT_DIRECTION_LTR
            }
            customKeys.forEach { t ->
                val emojiOnly = t.none { it.isLetterOrDigit() }
                val wt = if (emojiOnly) 1f else minOf(3f, 0.7f + t.length * 0.16f)
                cr.addView(key("T:$t", t, wt, 0.8f, pal.special, if (emojiOnly) 20f else 14f) { typeCustom(t) })
            }
            content.addView(cr)
        }
        for (r in layoutFor()) {
            if (r.isEmpty()) continue
            // نتجاهل أي صف أرقام مخزّن في التخطيط (خارج وضع الرموز)
            if (mode != SYM && r.all { it.length == 1 && it[0].isDigit() }) continue
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutDirection = View.LAYOUT_DIRECTION_LTR
            }
            r.forEach { id ->
                val hid = isHidden(id)
                if (!hid || editMode) {
                    row.addView(keyFor(id).also { if (hid) it.alpha = 0.3f })
                }
            }
            if (row.childCount > 0) content.addView(row)
        }
    }

    private fun keyFor(id: String): View {
        val p = param(id)
        val w = p[0]
        val h = p[1]
        val sam = samRow()
        return when (id) {
            "::SHIFT" -> key(id, if (capsLock) "⇪" else "⇧", 1.5f * w, h, if (shift) pal.accent else pal.special, 20f) {
                val now = SystemClock.uptimeMillis()
                if (capsLock && shift) {
                    capsLock = false; shift = false
                } else if (shift && now - lastShiftTap < 450) {
                    capsLock = true; shift = true
                } else {
                    capsLock = false
                    shift = !shift
                }
                lastShiftTap = now
                renderContent()
            }
            "::DEL" -> key(id, "⌫", 1.5f * w, h, pal.special, 20f, repeat = true) { deleteOne() }
            "::SYM" -> key(id, symLabel(), (if (sam) 1.25f else 1.4f) * w, h, pal.special, 16f) { toggleSym(1) }
            "::SYM2" -> key(id, "@?!", 1.25f * w, h, pal.special, 13f) { toggleSym(1) }
            "::NUM" -> key(id, if (mode == SYM && samPage == 0) (if (lastLetterMode == AR) "أبج" else "ABC") else "123", 1.25f * w, h, pal.special, 16f) {
                if (mode == SYM && samPage == 0) {
                    mode = lastLetterMode
                } else {
                    if (mode != SYM) lastLetterMode = mode
                    mode = SYM
                    samPage = 0
                }
                shift = false; capsLock = false; selId = null
                renderContent()
            }
            "::EMOJI" -> if (mode == SYM) {
                // داخل الرموز: بدل السمايل يطلع زر الأرقام 123
                key(id, "123", 1.2f * w, h, pal.special, 16f) {
                    samPage = 0; shift = false; capsLock = false; selId = null
                    renderContent()
                }
            } else key(id, "😊", 1.2f * w, h, pal.special, 18f) { togglePanel(P_GIF) }
            "::MIC" -> key(id, "🎤", 1.2f * w, h * 0.85f, pal.special, 17f) { togglePanel(P_VOICE) }
            "::FILL" -> View(this).apply {
                val hPx = (dp(46) * heightScale * h * 0.85f).toInt().coerceAtLeast(dp(18))
                layoutParams = LinearLayout.LayoutParams(0, hPx, 7f * w)
            }
            "::HARAKA" -> {
                val ex = harakat.map { if (it == "\u0640") it else "\u25CC" + it }
                key(id, "\u25CC\u064B", 1.2f * w, h, pal.key, 20f, extras = ex) { type("\u064B") }
            }
            "::COMMA" -> {
                val c = if (mode == AR) "،" else ","
                key(id, c, (if (sam) 1.25f else 1f) * w, h, pal.key, 20f) { type(c) }
            }
            "::DOT", "." -> {
                val arabicNow = mode == AR || (mode == SYM && lastLetterMode == AR)
                val ex = if (arabicNow) harakat.map { if (it == "\u0640") it else "\u25CC" + it } else emptyList()
                key(id, ".", (if (id == "::DOT" && sam) 1.25f else 1f) * w, h, pal.key, 20f, extras = ex) { type(".") }
            }
            "::SPACE" -> {
                // المسافة: اسحب يمين/يسار لتغيير اللغة. اضغط مطوّلاً ثم حرّك = تحريك مؤشر الكتابة
                val lang = if (mode == AR || (mode == SYM && lastLetterMode == AR)) "‹  عربي  ›" else "‹  English  ›"
                key(id, lang, (if (sam) 4.4f else 4f) * w, h, pal.key, 14f) { type(" ") }
            }
            "::ENTER" -> {
                val (txt, isAction) = enterLabel()
                key(id, txt, (if (sam) 1.9f else 1.6f) * w, h, if (isAction) pal.accent else pal.special, 15f) { pressEnter() }
            }
            else -> {
                val s = display(id)
                val ex = merged["${lk()}|$id"]?.map { display(it) } ?: emptyList()
                key(id, s, w, h, pal.key, 22f, preview = true, extras = ex,
                    hint = if (hideHints) "" else ex.take(1).joinToString("")) { type(s) }
            }
        }
    }

    /** تحريك مؤشر الكتابة خطوة يمين (+1) أو يسار (-1) */
    private fun moveCursor(d: Int) {
        sendDownUpKeyEvents(if (d > 0) android.view.KeyEvent.KEYCODE_DPAD_RIGHT else android.view.KeyEvent.KEYCODE_DPAD_LEFT)
    }

    private fun switchLang() {
        if (mode == SYM) {
            // نبقى بنفس الصفحة (أرقام/رموز) ونبدّل لغة الأحرف فقط
            lastLetterMode = if (lastLetterMode == AR) EN else AR
        } else {
            mode = if (mode == AR) EN else AR
            lastLetterMode = mode
        }
        shift = false
        selId = null
        renderContent()
    }

    private fun enterLabel(): Pair<String, Boolean> {
        if (internalMode()) return Pair(if (panel == P_GIF) "🔍" else "ترجم", true)
        val opts = currentInputEditorInfo?.imeOptions ?: 0
        if ((opts and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0) return Pair("↵", false)
        val ar = mode == AR || (mode == SYM && lastLetterMode == AR)
        return when (opts and EditorInfo.IME_MASK_ACTION) {
            EditorInfo.IME_ACTION_SEND -> Pair(if (ar) "إرسال" else "Send", true)
            EditorInfo.IME_ACTION_SEARCH -> Pair("🔍", true)
            EditorInfo.IME_ACTION_GO -> Pair(if (ar) "اذهب" else "Go", true)
            EditorInfo.IME_ACTION_NEXT -> Pair(if (ar) "التالي" else "Next", true)
            EditorInfo.IME_ACTION_DONE -> Pair(if (ar) "تم" else "Done", true)
            else -> Pair("↵", false)
        }
    }

    private fun display(ch: String): String = when {
        mode == AR && shift -> iraqiMap[ch] ?: ch
        mode == EN && shift -> ch.uppercase()
        else -> ch
    }

    private fun symLabel() =
        if (mode == SYM) (if (lastLetterMode == AR) "أبج" else "ABC")
        else "@?!"

    /** زر 123 بالشريط العلوي: يفتح الأرقام، وضغطة ثانية ترجع للأحرف */
    private fun openNumbers() {
        if (mode == SYM && samPage == 0 && panel == P_KEYS && !showSettings) {
            mode = lastLetterMode
        } else {
            if (mode != SYM) lastLetterMode = mode
            mode = SYM
            samPage = 0
        }
        panel = P_KEYS
        showSettings = false
        editMode = false
        selId = null
        shift = false
        renderAll()
    }

    private fun toggleSym(page: Int = 0) {
        if (mode == SYM) {
            mode = lastLetterMode
        } else {
            lastLetterMode = mode
            mode = SYM
            samPage = page
        }
        shift = false
        selId = null
        renderContent()
    }

    /** زر داخل لوحة أرقام سامسونج (حجمه يتحدد بالأوزان داخل الصف/العمود) */
    private fun samCell(
        id: String, text: String, size: Float, bg: Int, vertical: Boolean,
        margin: Boolean = true, repeat: Boolean = false, act: () -> Unit
    ): TextView {
        val v = key(id, text, 1f, 1f, bg, size, repeat = repeat, act = act)
        val g = if (margin) dp(gapDp) / 2 else 0
        v.layoutParams = (if (vertical) LinearLayout.LayoutParams(MATCH, 0, 1f)
        else LinearLayout.LayoutParams(0, MATCH, 1f)).apply { setMargins(g, g, g, g) }
        return v
    }

    /** لوحة أرقام سامسونج: عمود رموز + 3 أعمدة أرقام + عمود (حذف، ١٢٣٤، مسافة، إدخال) */
    private fun samNumpad(): View {
        val g = dp(gapDp) / 2
        val hPx = (dp(46) * heightScale).toInt().coerceAtLeast(dp(18))
        val total = 4 * (hPx + 2 * g)
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            layoutParams = LinearLayout.LayoutParams(MATCH, total)
        }
        fun col(weight: Float) = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, MATCH, weight)
        }
        fun hrow() = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            layoutParams = LinearLayout.LayoutParams(MATCH, 0, 1f)
        }

        // العمود الأيسر: . + × / -  (بدون خلفية، تفصل بينها خطوط)
        val left = col(0.8f)
        val ops = listOf(".", "+", "×", "/", "-")
        ops.forEachIndexed { i, s ->
            val c = samCell("NS$i", s, 22f, 0, true, margin = false) { type(s) }
            c.background = null
            left.addView(c)
            if (i < ops.size - 1) {
                left.addView(View(this).apply {
                    setBackgroundColor(samStroke())
                    layoutParams = LinearLayout.LayoutParams(MATCH, dp(1)).apply {
                        setMargins(dp(8), 0, dp(8), 0)
                    }
                })
            }
        }
        wrap.addView(left)

        // الأعمدة الوسطى: 1-9 ثم (↩ 0 @?!)
        val digits = if (samAr) "١٢٣٤٥٦٧٨٩٠" else "1234567890"
        val mid = col(3f)
        for (r in 0..2) {
            val row = hrow()
            for (c in 0..2) {
                val s = digits[r * 3 + c].toString()
                row.addView(samCell("D$s", s, 24f, pal.key, false) { type(s) })
            }
            mid.addView(row)
        }
        val bottom = hrow()
        bottom.addView(samCell("::NBACK", "↩", 20f, pal.key, false) { toggleSym() })
        val zero = digits[9].toString()
        bottom.addView(samCell("D$zero", zero, 24f, pal.key, false) { type(zero) })
        bottom.addView(samCell("::NSYM", "@?!", 15f, pal.key, false) { samPage = 1; renderContent() })
        mid.addView(bottom)
        wrap.addView(mid)

        // العمود الأيمن
        val right = col(1.1f)
        right.addView(samCell("::DEL", "⌫", 22f, pal.key, true, repeat = true) { deleteOne() })
        right.addView(samCell("::NAR", if (samAr) "1234" else "١٢٣٤", 17f, pal.key, true) {
            samAr = !samAr; savePrefs(); renderContent()
        })
        right.addView(samCell("::NSPACE", if (lastLetterMode == AR) "مسافة" else "space", 13f, pal.key, true) { type(" ") })
        val (etxt, eAction) = enterLabel()
        right.addView(samCell("::NENTER", etxt, 20f, if (eAction) pal.accent else pal.key, true) { pressEnter() })
        wrap.addView(right)
        return wrap
    }

    private fun setKbStyle(s: Int) {
        kbStyle = s
        // الترتيب المناسب لكل شكل (يقدر المستخدم يغيّره بعدين من تبويب الأحرف)
        KB_STYLES[s].arVar.let { if (it >= 0) arVar = it }
        mode = AR
        lastLetterMode = AR
        samPage = 0
        shift = false
        selId = null
        savePrefs()
        renderAll()
    }

    /** أقصى انزلاق للإصبع خارج الزر قبل ما تنلغي الضغطة: 4dp (قليلة) ← 14dp (العادي) ← 34dp (عالية) */
    private fun touchSlack(): Int =
        if (touchSens <= 50) dp(4) + (dp(10) * touchSens / 50)
        else dp(14) + (dp(20) * (touchSens - 50) / 50)

    /**
     * يرجّع الإزاحة اللازمة حتى تدخل اللمسة داخل أقرب زر، أو (0,0) إذا ما تحتاج.
     * تشتغل فقط فوق 50%، وكل ما زادت الحساسية كبرت المسافة الملتقطة (لحد 12dp).
     */
    private fun gapSnap(area: ViewGroup, x: Float, y: Float): Pair<Float, Float> {
        val none = Pair(0f, 0f)
        if (touchSens <= 50 || editMode || showSettings || panel != P_KEYS) return none
        val reach = dp(12) * (touchSens - 50) / 50f
        var best = none
        var bestD = reach * reach
        var onKey = false
        fun scan(g: ViewGroup, ox: Float, oy: Float) {
            for (i in 0 until g.childCount) {
                val c = g.getChildAt(i)
                if (c.visibility != View.VISIBLE) continue
                val l = ox + c.left
                val t = oy + c.top
                if (c.tag == KEY_TAG) {
                    val r = l + c.width
                    val b = t + c.height
                    if (x >= l && x < r && y >= t && y < b) {
                        onKey = true
                    } else {
                        // أقرب نقطة داخل الزر (بمقدار 1 بكسل من الحافة)
                        val nx = x.coerceIn(l + 1f, maxOf(l + 1f, r - 1f))
                        val ny = y.coerceIn(t + 1f, maxOf(t + 1f, b - 1f))
                        val d = (nx - x) * (nx - x) + (ny - y) * (ny - y)
                        if (d <= bestD) {
                            bestD = d
                            best = Pair(nx - x, ny - y)
                        }
                    }
                } else if (c is ViewGroup) {
                    scan(c, l - c.scrollX, t - c.scrollY)
                }
            }
        }
        scan(area, 0f, 0f)
        return if (onKey) none else best
    }

    private fun key(
        id: String, text: String, weight: Float, hMul: Float, bg: Int, size: Float,
        repeat: Boolean = false, preview: Boolean = false,
        extras: List<String> = emptyList(), hint: String = "",
        extraAct: ((String) -> Unit)? = null, act: () -> Unit
    ): TextView {
        val samHint = samRow() && hint.isNotEmpty()
        val v: TextView = if (samHint) {
            HintTextView(
                this, hint, (pal.sub and 0x00FFFFFF) or 0xB4000000.toInt(),
                dp(10).toFloat(), dp(4).toFloat()
            )
        } else TextView(this)
        if (samHint) {
            v.text = text
        } else if (hint.isNotEmpty()) {
            val sp = SpannableStringBuilder(text)
            val st = sp.length
            sp.append(hint)
            sp.setSpan(RelativeSizeSpan(0.5f), st, sp.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            sp.setSpan(SuperscriptSpan(), st, sp.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            v.text = sp
        } else {
            v.text = text
        }
        v.gravity = Gravity.CENTER
        v.setTextColor(
            if (bg == pal.accent || bg == SELECT_BG) Color.WHITE
            else if (kbStyle == 1 && id.startsWith("::") && themeKind() != 3) samTeal()
            else if (kbStyle == 4 && id.startsWith("::")) pal.accent
            else pal.text
        )
        v.textSize = size * (if (preview) fontScale else 1f) * (0.75f + 0.25f * heightScale)
        val isSel = editMode && id == selId
        v.background = keyDrawable(if (isSel) SELECT_BG else bg, id in SAM_ROUND)
        v.isClickable = true
        v.tag = KEY_TAG
        val g = dp(gapDp) / 2
        val hPx = (dp(46) * heightScale * hMul).toInt().coerceAtLeast(dp(18))
        v.layoutParams = LinearLayout.LayoutParams(0, hPx, weight).apply { setMargins(g, g, g, g) }

        var pressed = false
        var lpActive = false
        var lpSel = -1
        var lpX0 = 0
        var lpViews: List<TextView> = emptyList()
        val optW = minOf(dp(40), (resources.displayMetrics.widthPixels - dp(8)) / maxOf(1, extras.size))

        val repeater = object : Runnable {
            override fun run() {
                act()
                ui.postDelayed(this, 50)
            }
        }

        // الضغط المطوّل: يظهر شريط الأحرف المدموجة
        val lpRun = Runnable {
            if (pressed && extras.isNotEmpty() && !lpActive) {
                try {
                    dismissPreview()
                    val rowV = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        layoutDirection = View.LAYOUT_DIRECTION_LTR
                        background = rounded(pal.panel, 10)
                        setPadding(dp(2), dp(2), dp(2), dp(2))
                    }
                    val tvs = extras.map { e ->
                        TextView(this).apply {
                            this.text = e
                            textSize = 22f
                            gravity = Gravity.CENTER
                            setTextColor(pal.text)
                            layoutParams = LinearLayout.LayoutParams(optW, dp(44))
                        }
                    }
                    tvs.forEach { rowV.addView(it) }
                    val w = optW * extras.size + dp(4)
                    val h = dp(48)
                    val pw = PopupWindow(rowV, w, h, false)
                    pw.isTouchable = false
                    pw.isFocusable = false
                    pw.isClippingEnabled = false
                    val loc = IntArray(2)
                    v.getLocationOnScreen(loc)
                    val screenW = resources.displayMetrics.widthPixels
                    val x = (loc[0] + (v.width - w) / 2).coerceIn(0, maxOf(0, screenW - w))
                    // نثبّت الشريط نسبةً للزر نفسه (فوقه مباشرة) حتى ما يتأثر بإزاحة نافذة الكيبورد
                    try {
                        pw.showAsDropDown(v, x - loc[0], -(v.height + h + dp(6)))
                    } catch (e2: Exception) {
                        pw.showAtLocation(v, Gravity.NO_GRAVITY, x, loc[1] - h - dp(6))
                    }
                    altPopup = pw
                    lpX0 = x + dp(2)
                    lpViews = tvs
                    lpSel = -1
                    lpActive = true
                    fx(v)
                } catch (e: Exception) {
                    lpActive = false
                }
            }
        }

        var repStarted = false
        var swiping = false
        var downX = 0f
        var swipeN = 0
        var delDir = 0                      // اتجاه التظليل: أول اتجاه تسحب بيه (1 يمين، -1 يسار)
        var cursorMode = false
        var curAnchor = 0f
        var lastRawX = 0f
        val cursorRun = Runnable {
            if (pressed && !swiping && !lpActive) {
                cursorMode = true
                curAnchor = lastRawX
                v.text = "◂   ▸"
                fx(v)
            }
        }
        val repStart = Runnable {
            if (pressed && !swiping) {
                repStarted = true
                repeater.run()
            }
        }
        val slack = touchSlack()
        val swipeStart = dp(28)
        val swipeStep = dp(40)
        v.setOnTouchListener { view, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    fx(view)
                    if (editMode) {
                        selId = id
                        renderAll()
                    } else {
                        pressed = true
                        curDownId = id
                        repStarted = false
                        swiping = false
                        swipeN = 0
                        delDir = 0
                        downX = ev.rawX
                        view.alpha = 0.8f
                        view.animate().scaleX(0.92f).scaleY(0.92f).setDuration(50).start()
                        if (preview) showPreview(view, text)
                        if (repeat) ui.postDelayed(repStart, (lpDelay - 30).toLong())
                        if (extras.isNotEmpty()) ui.postDelayed(lpRun, lpDelay.toLong())
                        if (id == "::SPACE" || id == "::NSPACE") {
                            cursorMode = false
                            lastRawX = ev.rawX
                            ui.postDelayed(cursorRun, lpDelay.toLong())
                        }
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    if (lpActive) {
                        val rel = ev.rawX - lpX0
                        val idx = if (rel < 0f) -1 else (rel / optW).toInt().let { if (it >= lpViews.size) -1 else it }
                        if (idx != lpSel) {
                            lpSel = idx
                            lpViews.forEachIndexed { i, t ->
                                t.background = if (i == idx) rounded(pal.accent, 8) else null
                                t.setTextColor(if (i == idx) Color.WHITE else pal.text)
                            }
                        }
                    } else if (id == "::SPACE" || id == "::NSPACE") {
                        // سحب أفقي على المسافة = تبديل اللغة (ينفّذ عند رفع الإصبع)
                        lastRawX = ev.rawX
                        if (cursorMode) {
                            // بعد الضغط المطوّل: الحركة تحرّك مؤشر الكتابة
                            val step = dp(10)
                            while (ev.rawX - curAnchor >= step) { curAnchor += step; moveCursor(1) }
                            while (curAnchor - ev.rawX >= step) { curAnchor -= step; moveCursor(-1) }
                        } else if (pressed && !swiping && abs(ev.rawX - downX) >= swipeStart) {
                            swiping = true
                            ui.removeCallbacks(cursorRun)
                            ui.removeCallbacks(lpRun)
                            ui.removeCallbacks(repStart)
                            view.alpha = 1f
                            view.animate().scaleX(1f).scaleY(1f).setDuration(90).start()
                        }
                    } else if (id == "::DEL") {
                        // سحب على زر المسح فقط: يظلل الكلام (كلمة بكلمة، بأي اتجاه)،
                        // ومن ترفع إصبعك ينمسح المظلل ويطلع بالشريط العلوي حتى ترجّعه بالضغط عليه.
                        // الرجوع بالاتجاه المعاكس يقلّل التظليل.
                        if (pressed) {
                            val dx = ev.rawX - downX
                            if (!swiping && abs(dx) >= swipeStart) {
                                swiping = true
                                delDir = if (dx >= 0) 1 else -1
                                ui.removeCallbacks(repStart)
                                ui.removeCallbacks(repeater)
                                delSelBegin()
                            }
                            if (swiping) {
                                val steps = if (abs(dx) < swipeStart) 0
                                else 1 + ((abs(dx) - swipeStart) / swipeStep).toInt()
                                val n = if (dx * delDir >= 0) steps else 0
                                if (n != swipeN) {
                                    swipeN = n
                                    delSelTo(n)
                                    fx(view)
                                }
                            }
                        }
                    } else {
                        val inside = ev.x >= -slack && ev.x <= view.width + slack &&
                                ev.y >= -slack && ev.y <= view.height + slack
                        if (pressed && !inside) {
                            pressed = false
                            view.alpha = 1f
                            view.animate().scaleX(1f).scaleY(1f).setDuration(90).start()
                            dismissPreview()
                            ui.removeCallbacks(repeater)
                            ui.removeCallbacks(lpRun)
                        }
                    }
                }
                MotionEvent.ACTION_UP -> {
                    curDownId = ""
                    ui.removeCallbacks(lpRun)
                    ui.removeCallbacks(cursorRun)
                    ui.removeCallbacks(repeater)
                    ui.removeCallbacks(repStart)
                    view.alpha = 1f
                    view.animate().scaleX(1f).scaleY(1f).setDuration(90).start()
                    dismissPreview()
                    if (cursorMode) {
                        cursorMode = false
                        pressed = false
                        v.text = text
                    } else if (lpActive) {
                        val sel = lpSel
                        lpActive = false
                        lpSel = -1
                        pressed = false
                        if (sel >= 0 && sel < extras.size) {
                            val ea = extraAct
                            if (ea != null) ea(extras[sel]) else type(extras[sel].removePrefix("\u25CC"))
                        } else act()
                    } else if (swiping && (id == "::SPACE" || id == "::NSPACE")) {
                        swiping = false
                        pressed = false
                        fx(view)
                        switchLang()
                    } else if (swiping && id == "::DEL") {
                        swiping = false
                        pressed = false
                        delSelCommit(swipeN)
                        swipeN = 0
                    } else {
                        val was = pressed
                        pressed = false
                        if (was) {
                            if (repeat) {
                                if (!repStarted && !swiping) act()
                            } else {
                                act()
                            }
                        }
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    curDownId = ""
                    if (swiping && id == "::DEL") { swiping = false; swipeN = 0; delSelCancel() }
                    pressed = false
                    lpActive = false
                    if (cursorMode) { cursorMode = false; v.text = text }
                    ui.removeCallbacks(cursorRun)
                    view.alpha = 1f
                    view.animate().scaleX(1f).scaleY(1f).setDuration(90).start()
                    dismissPreview()
                    ui.removeCallbacks(repeater)
                    ui.removeCallbacks(repStart)
                    ui.removeCallbacks(lpRun)
                }
            }
            true
        }
        return v
    }

    private fun showPreview(anchor: View, text: String) {
        try {
            dismissPreview()
            val bubble = TextView(this).apply {
                this.text = text
                textSize = 30f
                gravity = Gravity.CENTER
                setTextColor(pal.text)
                background = keyDrawable(pal.key)
            }
            val w = maxOf(anchor.width + dp(16), dp(54))
            val h = anchor.height + dp(26)
            val pw = PopupWindow(bubble, w, h, false)
            pw.isTouchable = false
            pw.isFocusable = false
            pw.isClippingEnabled = false
            val loc = IntArray(2)
            anchor.getLocationOnScreen(loc)
            pw.showAtLocation(anchor, Gravity.NO_GRAVITY, loc[0] - (w - anchor.width) / 2, loc[1] - h)
            preview = pw
        } catch (e: Exception) {
            preview = null
        }
    }

    private fun dismissPreview() {
        try { preview?.dismiss() } catch (e: Exception) { }
        preview = null
        try { altPopup?.dismiss() } catch (e: Exception) { }
        altPopup = null
    }

    // ================= أدوات واجهة =================

    private fun samTeal(): Int = if (themeKind() == 2) 0xFF27C8DB.toInt() else 0xFF0A8FA0.toInt()

    private fun samStroke(): Int = if (themeKind() == 2) 0xFF3D3D40.toInt() else 0xFFC9CBD0.toInt()

    private fun withAlpha(c: Int, a: Int): Int = (c and 0x00FFFFFF) or (a shl 24)

    private fun lighten(c: Int, f: Float): Int {
        val r = ((c shr 16 and 0xFF) + (255 - (c shr 16 and 0xFF)) * f).toInt()
        val g = ((c shr 8 and 0xFF) + (255 - (c shr 8 and 0xFF)) * f).toInt()
        val b = ((c and 0xFF) + (255 - (c and 0xFF)) * f).toInt()
        return (c and 0xFF000000.toInt()) or (r shl 16) or (g shl 8) or b
    }

    private fun keyDrawable(color: Int, round: Boolean = false): Drawable {
        when (kbStyle) {
            1 -> return GradientDrawable().apply {
                // سامسونج: مفتاح مسطّح بإطار رفيع، والحذف/الإدخال أكثر استدارة
                setColor(color)
                cornerRadius = dp(if (round) 20 else 8).toFloat()
                setStroke(dp(1), samStroke())
            }
            2 -> return GradientDrawable().apply {
                // مسطّح: بدون ظل وزوايا مدوّرة
                setColor(color)
                cornerRadius = dp(10).toFloat()
            }
            3 -> return GradientDrawable().apply {
                // جيبورد: مفاتيح ممتلئة بدون إطار، وأزرار الحذف/الإدخال كبسولة
                setColor(color)
                cornerRadius = dp(if (round) 24 else 10).toFloat()
            }
            4 -> return GradientDrawable().apply {
                // نيون: إطار بلون التمييز
                setColor(color)
                cornerRadius = dp(if (round) 20 else 10).toFloat()
                setStroke(dp(1) + 1, if (color == pal.accent) Color.WHITE else withAlpha(pal.accent, 0xCC))
            }
            5 -> return GradientDrawable().apply {
                // زجاجي: شفاف قليلاً مع حدّ فاتح
                setColor(withAlpha(color, 0xA6))
                cornerRadius = dp(14).toFloat()
                setStroke(dp(1), 0x66FFFFFF)
            }
            6 -> return GradientDrawable().apply {
                // دائري: مفاتيح بيضوية/دائرية بالكامل
                setColor(color)
                cornerRadius = dp(40).toFloat()
            }
            7 -> {
                // ميكانيكي: مفتاح مربّع بحافة سفلية سميكة
                val r = dp(3).toFloat()
                val base = GradientDrawable().apply { setColor(pal.shadow); cornerRadius = r }
                val face = GradientDrawable().apply {
                    setColor(color); cornerRadius = r
                    setStroke(dp(1), withAlpha(pal.shadow, 0x88))
                }
                return LayerDrawable(arrayOf<Drawable>(base, face)).apply {
                    setLayerInset(1, 0, 0, 0, dp(3))
                }
            }
            8 -> return GradientDrawable().apply {
                // بدون إطار: خلفية خفيفة جداً
                setColor(withAlpha(color, if (color == pal.accent) 0xFF else 0x55))
                cornerRadius = dp(12).toFloat()
            }
            9 -> return GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(lighten(color, 0.22f), color)
            ).apply {
                // متدرج: تدرّج عمودي خفيف
                cornerRadius = dp(if (round) 18 else 10).toFloat()
                setStroke(dp(1), withAlpha(pal.shadow, 0x55))
            }
        }
        val r = dp(6).toFloat()
        val shadow = GradientDrawable().apply { setColor(pal.shadow); cornerRadius = r }
        val face = GradientDrawable().apply { setColor(color); cornerRadius = r }
        return LayerDrawable(arrayOf<Drawable>(shadow, face)).apply {
            setLayerInset(1, 0, 0, 0, dp(1))
        }
    }

    private fun pill(text: String, weight: Float, bg: Int, hDp: Int, size: Float, click: () -> Unit): TextView {
        return TextView(this).apply {
            this.text = text
            gravity = Gravity.CENTER
            setTextColor(if (bg == pal.accent || bg == SELECT_BG) Color.WHITE else pal.text)
            textSize = size
            background = rounded(bg)
            layoutParams = LinearLayout.LayoutParams(0, dp(hDp), weight).apply {
                setMargins(dp(2), dp(2), dp(2), dp(2))
            }
            setOnClickListener {
                fx(it)
                click()
            }
            pressFx(this)
        }
    }

    private fun chip(text: String, active: Boolean, click: () -> Unit): TextView {
        return TextView(this).apply {
            this.text = text
            gravity = Gravity.CENTER
            setTextColor(if (active) Color.WHITE else pal.text)
            textSize = 14f
            setPadding(dp(14), 0, dp(14), 0)
            background = rounded(if (active) pal.accent else pal.key)
            layoutParams = LinearLayout.LayoutParams(WRAP, dp(36)).apply {
                setMargins(dp(3), dp(3), dp(3), dp(3))
            }
            setOnClickListener { fx(it); click() }
            pressFx(this)
        }
    }

    private fun colorChip(color: Int, active: Boolean, click: () -> Unit): TextView {
        return TextView(this).apply {
            text = if (active) "✓" else ""
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            textSize = 16f
            background = rounded(color, 18)
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(36)).apply {
                setMargins(dp(3), dp(3), dp(3), dp(3))
            }
            setOnClickListener { fx(it); click() }
            pressFx(this)
        }
    }

    private fun label(text: String, size: Float = 13f, color: Int = pal.sub): TextView =
        TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(color)
        }

    private fun hScroll(vararg views: View): HorizontalScrollView {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        views.forEach { row.addView(it) }
        return HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
        }
    }

    private fun rounded(color: Int, r: Int = 8) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(r).toFloat()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun panelHeight(): Int =
        (dp(46) * heightScale * 5 + dp(gapDp) * 5).toInt().coerceIn(dp(210), dp(380))

    private fun panelBox(onSwipe: ((Int) -> Unit)? = null): LinearLayout {
        val box: LinearLayout = if (onSwipe == null) LinearLayout(this) else object : LinearLayout(this) {
            private var x0 = 0f
            private var y0 = 0f
            private var track = false

            override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        x0 = ev.x; y0 = ev.y
                        // نتجاهل منطقة التبويبات والأقسام (فيها تمرير أفقي خاص بها)
                        track = ev.y > dp(92)
                    }
                    MotionEvent.ACTION_UP -> if (track) {
                        val dx = ev.x - x0
                        val dy = ev.y - y0
                        if (Math.abs(dx) > dp(70) && Math.abs(dx) > 2 * Math.abs(dy)) {
                            val dir = if (dx < 0) 1 else -1
                            val r = super.dispatchTouchEvent(ev)
                            ui.post { onSwipe(dir) }
                            return r
                        }
                    }
                }
                return super.dispatchTouchEvent(ev)
            }
        }
        return box.apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(MATCH, panelHeight())
            background = rounded(pal.panel, 12)
            setPadding(dp(6), dp(4), dp(6), dp(4))
        }
    }

    /** صفحات السمايلات والرموز بالتسلسل: أقسام السمايلات ثم أقسام الرموز ثم الوجوه */
    private fun hubPages(): List<Pair<Int, Int>> {
        val l = mutableListOf<Pair<Int, Int>>()
        l.add(TAB_EMOJI to -1)
        emojiCats.indices.forEach { l.add(TAB_EMOJI to it) }
        symCats.indices.forEach { l.add(TAB_SYM to it) }
        l.add(TAB_KAO to 0)
        return l
    }

    /** dir = 1 للتالي (سحب لليسار)، -1 للسابق (سحب لليمين) */
    private fun hubSwipe(dir: Int) {
        val pages = hubPages()
        val cur = when (hubTab) {
            TAB_EMOJI -> TAB_EMOJI to emojiCat.coerceIn(-1, emojiCats.size - 1)
            TAB_SYM -> TAB_SYM to symCat.coerceIn(0, symCats.size - 1)
            else -> TAB_KAO to 0
        }
        val idx = pages.indexOf(cur)
        if (idx < 0) return
        val n = (idx + dir).coerceIn(0, pages.size - 1)
        if (n == idx) return
        val (t, c) = pages[n]
        hubTab = t
        if (t == TAB_EMOJI) emojiCat = c
        if (t == TAB_SYM) symCat = c
        renderAll()
    }

    // ================= التفاعل (اهتزاز / صوت / حركة) =================

    /** اهتزاز مباشر عبر Vibrator حتى لو "الاهتزاز عند اللمس" مطفأ في إعدادات النظام */
    @Suppress("DEPRECATION")
    private fun buzz(v: View) {
        try {
            val vib: android.os.Vibrator? =
                if (Build.VERSION.SDK_INT >= 31) {
                    (getSystemService(Context.VIBRATOR_MANAGER_SERVICE)
                            as android.os.VibratorManager).defaultVibrator
                } else {
                    getSystemService(Context.VIBRATOR_SERVICE) as? android.os.Vibrator
                }
            if (vib != null && vib.hasVibrator()) {
                if (Build.VERSION.SDK_INT >= 26) {
                    // مدة أطول وشدة كاملة + تحديد النوع كاهتزاز لمس (بعض الأجهزة تتجاهل الاهتزاز القصير أو غير المصنّف)
                    val effect = android.os.VibrationEffect.createOneShot(35, 255)
                    val attrs = android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                    vib.vibrate(effect, attrs)
                } else {
                    vib.vibrate(35)
                }
                return
            }
        } catch (e: Exception) {
        }
        v.performHapticFeedback(
            HapticFeedbackConstants.KEYBOARD_TAP,
            HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING
        )
    }

    private fun fx(v: View) {
        if (hapticOn) buzz(v)
        if (soundOn) {
            try {
                (getSystemService(Context.AUDIO_SERVICE) as AudioManager)
                    .playSoundEffect(AudioManager.FX_KEYPRESS_STANDARD, 0.6f)
            } catch (e: Exception) {
            }
        }
    }

    /** تصغير خفيف عند اللمس ثم رجوع، يعطي إحساس التفاعل */
    private fun pressFx(v: View) {
        v.setOnTouchListener { view, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN ->
                    view.animate().scaleX(0.93f).scaleY(0.93f).setDuration(60).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    view.animate().scaleX(1f).scaleY(1f).setDuration(110).start()
            }
            false
        }
    }

    // ================= الكتابة داخل الكيبورد =================

    private fun internalMode() = false   // الكتابة دائماً في الحقل الفعلي

    private fun compactBox(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { setMargins(0, dp(2), 0, dp(4)) }
        background = rounded(pal.panel, 12)
        setPadding(dp(6), dp(4), dp(6), dp(4))
    }

    /** مربع نص داخل الكيبورد: ما يكتبه المستخدم يظهر هنا وليس بالحقل */
    private fun inputBox(hint: String): TextView {
        val tv = TextView(this)
        tv.textSize = 16f
        tv.minHeight = dp(40)
        tv.maxLines = 3
        tv.gravity = Gravity.CENTER_VERTICAL
        tv.background = GradientDrawable().apply {
            setColor(pal.key)
            cornerRadius = dp(8).toFloat()
            setStroke(dp(2), pal.accent)
        }
        tv.setPadding(dp(8), dp(4), dp(8), dp(4))
        tv.layoutParams = LinearLayout.LayoutParams(0, WRAP, 1f)
        bufHint = hint
        bufView = tv
        refreshBuf()
        return tv
    }

    private fun refreshBuf() {
        val tv = bufView ?: return
        if (kbBuf.isEmpty()) {
            tv.setTextColor(pal.sub)
            tv.text = bufHint
        } else {
            tv.setTextColor(pal.text)
            tv.text = kbBuf.toString().takeLast(160) + "▏"
        }
    }

    private fun smallBtn(text: String, wDp: Int, bg: Int, click: () -> Unit): TextView =
        pill(text, 1f, bg, 40, 16f, click).apply {
            layoutParams = LinearLayout.LayoutParams(dp(wDp), dp(40)).apply {
                setMargins(dp(2), 0, dp(2), 0)
            }
        }

    // ================= الاقتراحات وذاكرة الكلمات =================

    private val seedAr = "السلام عليكم ورحمة الله وبركاته شلونك شلونكم شكو ماكو اكو شنو وين ليش شكد هسه اني انت انتة انتي " +
        "هذا هذه هاي هذولة هواية زين خوش حبيبي حبيبتي يعني بس مرة بعد قبل اليوم باجر امس الان دقيقة ساعة يوم اسبوع شهر سنة " +
        "شكرا مشكور تسلم الله يخليك يعطيك العافية الحمد لله ان شاء الله ماشاء الله جزاك خير بارك فيك اهلا مرحبا صباح مساء " +
        "الخير النور تمام طيب حسنا ممكن لو سمحت اسف عذرا اريد اروح رايح جاي جاية وصلت وصلنا راح اجي اكلت شربت نمت صحيت " +
        "شغل دوام بيت مدرسة جامعة سيارة طريق سوق مطعم مستشفى دكتور صديقي اخوي اختي امي ابوي ولدي بنتي اهلي عائلة موبايل " +
        "تلفون رسالة صورة فيديو مكالمة واتساب انستغرام فيسبوك الانترنت شبكة كهرباء ماي ماء اكل شاي قهوة خبز لحم دجاج سمك " +
        "رز تمر فلوس دينار دولار سعر كلش شوية هواي مو لا نعم ايه كلا اكيد صدك والله بالله عليك عندي عندك عنده عندها وياك " +
        "وياي وياه ويانه منك مني منه منها لان لكن او ثم حتى مع عن على الى من في هل ماذا كيف متى اين لماذا كم الذي التي " +
        "هناك هنا الجمعة السبت الاحد الاثنين الثلاثاء الاربعاء الخميس البصرة بغداد الزبير العراق"

    private val seedEn = "the be to of and in that have it for not on with he as you do at this but his by from they we say her " +
        "she or an will my one all would there their what so up out if about who get which go me when make can like time no " +
        "just him know take people into year your good some could them see other than then now look only come its over think " +
        "also back after use two how our work first well way even new want because any these give day most us is are was " +
        "were been has had did does hello thanks thank please sorry okay yes where why here today tomorrow tonight morning " +
        "night friend home phone message call send love great nice really very much more still need help find tell ask feel " +
        "try leave put mean keep let show hear play run move live believe bring happen write provide sit stand lose pay meet " +
        "include continue set learn change lead understand watch follow stop create speak read allow add spend grow open " +
        "walk win offer remember consider appear buy wait serve expect build stay fall cut reach remain"

    private val seeds: List<String> by lazy {
        (seedAr + " " + seedEn).split(" ").filter { it.isNotEmpty() }.distinct()
    }

    private fun isWordChar(c: Char) = c.isLetter() || c.category == CharCategory.NON_SPACING_MARK

    private fun sugActive() = sugOn && (internalMode() || !fieldNoSug)

    private fun textBefore(): String =
        if (internalMode()) kbBuf.toString().takeLast(60)
        else currentInputConnection?.getTextBeforeCursor(60, 0)?.toString() ?: ""

    /** الكلمة الحالية قبل المؤشر + الكلمة السابقة لها */
    private fun curWordAndPrev(): Pair<String, String> {
        val before = textBefore()
        var i = before.length
        while (i > 0 && isWordChar(before[i - 1])) i--
        val cur = before.substring(i)
        var j = i
        while (j > 0 && before[j - 1].isWhitespace()) j--
        var k = j
        while (k > 0 && isWordChar(before[k - 1])) k--
        val prev = if (j < i) before.substring(k, j) else ""
        return Pair(cur, prev)
    }

    private fun suggest(cur: String, prev: String): List<String> {
        val out = LinkedHashSet<String>()
        val p = prev.lowercase()
        if (cur.isEmpty()) {
            if (p.isNotEmpty()) {
                val pre = "$p "
                bigrams.entries.filter { it.key.startsWith(pre) }
                    .sortedByDescending { it.value }
                    .take(3)
                    .forEach { out.add(it.key.substring(pre.length)) }
                if (out.size < 3) {
                    baseNext[p]?.forEach { if (out.size < 3) out.add(it) }
                }
            }
            if (out.isEmpty()) {
                dict.entries.filter { it.value >= 3 }
                    .sortedByDescending { it.value }
                    .take(3)
                    .forEach { out.add(it.key) }
            }
            return out.toList()
        }
        val lc = cur.lowercase()
        dict.entries.filter { it.key.length > lc.length && it.key.startsWith(lc) }
            .sortedByDescending { it.value + (bigrams["$p ${it.key}"] ?: 0) * 5 }
            .take(3)
            .forEach { out.add(it.key) }
        if (out.size < 3) {
            // القواميس الجاهزة: الأشيع أولاً، ويفضَّل الكلمة اللي تجي بعد الكلمة السابقة
            val nx = baseNext[p]
            if (nx != null) {
                for (w in nx) {
                    if (w.length > lc.length && w.startsWith(lc)) {
                        out.add(w)
                        if (out.size >= 3) break
                    }
                }
            }
            if (out.size < 3) {
                for (w in baseWords) {
                    if (w.length > lc.length && w.startsWith(lc)) {
                        out.add(w)
                        if (out.size >= 3) break
                    }
                }
            }
        }
        if (out.size < 3) {
            for (w in seeds) {
                if (w.length > lc.length && w.startsWith(lc)) {
                    out.add(w)
                    if (out.size >= 3) break
                }
            }
        }
        val cap = cur[0].isUpperCase()
        return out.map { if (cap) it.substring(0, 1).uppercase() + it.substring(1) else it }
    }

    private fun suggestionBar(): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(MATCH, dp(36)).apply { setMargins(0, dp(2), 0, dp(2)) }
            background = rounded(pal.panel, 8)
            visibility = View.GONE
        }
        val slots = List(3) { idx ->
            TextView(this).apply {
                gravity = Gravity.CENTER
                textSize = 16f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(pal.text)
                layoutParams = LinearLayout.LayoutParams(0, MATCH, 1f)
                setOnClickListener {
                    val w = sugCur[idx]
                    if (w.isNotEmpty()) { fx(it); applySuggestion(w) }
                }
                // ضغطة مطولة = حذف الكلمة من الذاكرة
                setOnLongClickListener {
                    val w = sugCur[idx].lowercase()
                    if (w.isNotEmpty() && dict.containsKey(w)) {
                        dict.remove(w)
                        bigrams.keys.removeAll { k -> k.endsWith(" $w") || k.startsWith("$w ") }
                        dictDirty++
                        saveDict()
                        toast("حُذفت من الذاكرة: $w")
                        updateSuggestions()
                    }
                    true
                }
            }
        }
        // الأفضل بالوسط
        bar.addView(slots[1]); bar.addView(slots[0]); bar.addView(slots[2])
        // شريحة النص المنسوخ: تحل مكان الاقتراحات لين تنضغط (تلصق) أو يبدأ المستخدم يكتب
        val chip = TextView(this).apply {
            gravity = Gravity.CENTER
            textSize = 15f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(pal.text)
            setPadding(dp(10), 0, dp(10), 0)
            layoutParams = LinearLayout.LayoutParams(0, MATCH, 1f)
            visibility = View.GONE
            setOnClickListener { fx(it); pasteClipSug() }
            // ضغطة مطولة = إخفاء الشريحة بدون لصق
            setOnLongClickListener {
                clipSug = null
                ui.removeCallbacks(clipExpireRun)
                refreshClipChip()
                true
            }
        }
        bar.addView(chip)
        clipChip = chip
        sugBar = bar
        sugViews = slots
        return bar
    }

    private fun updateSuggestions() {
        if (sugViews.isEmpty() || sugBar == null) return
        val (cur, prev) = curWordAndPrev()
        val list = suggest(cur, prev)
        for (i in 0..2) {
            val w = list.getOrNull(i) ?: ""
            sugCur[i] = w
            sugViews[i].text = w
        }
        refreshClipChip()
    }

    /** النص المنسوخ حديثاً (يبقى 5 دقايق أو لين يُلصق / تبدأ كتابة) */
    private fun clipSugText(): String? {
        val t = clipSug ?: return null
        if (SystemClock.uptimeMillis() - clipSugAt > 5 * 60 * 1000L) {
            clipSug = null
            return null
        }
        return t
    }

    /** يبدّل الشريط العلوي بين شريحة النص المنسوخ والكلمات المقترحة */
    private fun refreshClipChip() {
        val chip = clipChip ?: return
        val t = clipSugText()
        if (t != null) {
            chip.text = (if (clipSugUndo) "↩  " else "📋  ") + t.replace(Regex("\\s+"), " ").take(60)
            chip.visibility = View.VISIBLE
            sugViews.forEach { it.visibility = View.GONE }
        } else {
            chip.visibility = View.GONE
            sugViews.forEach { it.visibility = View.VISIBLE }
        }
        applyTopMode()
    }

    private fun pasteClipSug() {
        val t = clipSug ?: return
        if (internalMode()) {
            kbBuf.append(t)
            refreshBuf()
        } else {
            val ic = currentInputConnection ?: return
            ic.commitText(t, 1)
            if (trActive()) trTyped(t)
        }
        clipSug = null
        ui.removeCallbacks(clipExpireRun)
        markTyping()
        refreshClipChip()
        ui.post { updateSuggestions() }
    }

    private fun readClipText(): String? = try {
        val c = clipMgr?.primaryClip
        if (c == null || c.itemCount == 0) null
        else if (Build.VERSION.SDK_INT >= 33 &&
            c.description.extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true
        ) null
        else c.getItemAt(0).coerceToText(this)?.toString()?.trim()
            ?.takeIf { it.isNotEmpty() && it.length <= 3000 }
    } catch (e: Exception) { null }

    private fun applySuggestion(w: String) {
        val (cur, prev) = curWordAndPrev()
        if (internalMode()) {
            kbBuf.setLength(maxOf(0, kbBuf.length - cur.length))
            kbBuf.append(w).append(' ')
            refreshBuf()
        } else {
            val ic = currentInputConnection ?: return
            if (cur.isNotEmpty()) {
                ic.deleteSurroundingText(cur.length, 0)
                trDeleted(cur.length)
            }
            ic.commitText("$w ", 1)
            if (trActive()) trTyped("$w ")
        }
        if (sugOn) learn(w, prev)
        markTyping()
        ui.post { updateSuggestions() }
    }

    private fun applyTopMode() {
        val sb = sugBar
        val showSug = (typingMode || clipSugText() != null) && sb != null
        toolbarView?.visibility = if (showSug) View.GONE else View.VISIBLE
        sb?.visibility = if (showSug) View.VISIBLE else View.GONE
    }

    /** عند الكتابة: تظهر الاقتراحات مكان الأزرار، وبعد التوقف ترجع الأزرار */
    private fun markTyping() {
        if (sugBar == null) return
        typingMode = true
        applyTopMode()
        ui.removeCallbacks(idleRun)
        ui.postDelayed(idleRun, 1500)
    }

    private fun learn(w0: String, prev0: String) {
        val w = w0.lowercase().trim()
        if (w.length < 2 || w.length > 24 || !w.any { it.isLetter() }) return
        dict[w] = (dict[w] ?: 0) + 1
        val p = prev0.lowercase().trim()
        if (p.length >= 2) {
            val k = "$p $w"
            bigrams[k] = (bigrams[k] ?: 0) + 1
        }
        dictDirty++
        if (dictDirty >= 10) saveDict()
    }

    private fun learnCurrent() {
        if (!sugOn) return
        if (!internalMode() && (fieldNoSug || activeStyle != null)) return
        val (cur, prev) = curWordAndPrev()
        if (cur.isNotEmpty()) learn(cur, prev)
    }

    private fun prune() {
        if (dict.size > 6000) {
            val keep = dict.entries.sortedByDescending { it.value }.take(5000).map { it.key }.toHashSet()
            dict.keys.retainAll(keep)
        }
        if (bigrams.size > 8000) {
            val keep = bigrams.entries.sortedByDescending { it.value }.take(6000).map { it.key }.toHashSet()
            bigrams.keys.retainAll(keep)
        }
    }

    private fun saveDict(sync: Boolean = false) {
        if (dictDirty == 0) return
        dictDirty = 0
        prune()
        val d = HashMap(dict)
        val b = HashMap(bigrams)
        val job = Runnable {
            try {
                val u = JSONObject()
                for ((k, v) in d) u.put(k, v)
                val bb = JSONObject()
                for ((k, v) in b) bb.put(k, v)
                val o = JSONObject()
                o.put("u", u)
                o.put("b", bb)
                File(filesDir, "dict.json").writeText(o.toString())
            } catch (e: Exception) {
            }
        }
        if (sync) job.run() else io.execute(job)
    }

    private fun loadDict() {
        try {
            val f = File(filesDir, "dict.json")
            if (!f.exists()) return
            val o = JSONObject(f.readText())
            o.optJSONObject("u")?.let { u -> u.keys().forEach { k -> dict[k] = u.getInt(k) } }
            o.optJSONObject("b")?.let { b -> b.keys().forEach { k -> bigrams[k] = b.getInt(k) } }
        } catch (e: Exception) {
            dict.clear()
            bigrams.clear()
        }
    }

    // ================= الإدخال =================

    private fun type(s: String) {
        // أي كتابة جديدة تخفي شريحة النص المنسوخ/الممسوح
        if (clipSug != null) { clipSug = null; ui.removeCallbacks(clipExpireRun); refreshClipChip() }
        // الكتابة داخل الكيبورد (بحث GIF فقط)
        if (internalMode()) {
            if (s.isNotEmpty() && !isWordChar(s[0])) learnCurrent()
            kbBuf.append(s)
            refreshBuf()
            markTyping()
            updateSuggestions()
            if (shift && !capsLock) {
                shift = false
                renderContent()
            }
            return
        }
        val ic = currentInputConnection ?: return
        val st = activeStyle
        if (st == null && s.isNotEmpty() && !isWordChar(s[0])) learnCurrent()
        if (st != null && st.local) {
            if (s.isNotEmpty() && s[0].isWhitespace() && st.joiner.isNotEmpty()) {
                val prev = ic.getTextBeforeCursor(st.joiner.length, 0)
                if (prev != null && prev.toString() == st.joiner) {
                    ic.deleteSurroundingText(st.joiner.length, 0)
                }
            }
            ic.commitText(st.applyChar(s), 1)
        } else {
            ic.commitText(s, 1)
            if (trActive()) trTyped(s)
        }
        if (shift && !capsLock) {
            shift = false
            renderContent()
        }
        markTyping()
        ui.post { updateSuggestions() }
    }

    private fun deleteOne() {
        if (internalMode()) {
            if (kbBuf.isNotEmpty()) kbBuf.setLength(kbBuf.length - 1)
            refreshBuf()
            markTyping()
            updateSuggestions()
            return
        }
        val ic = currentInputConnection ?: return
        val selected = ic.getSelectedText(0)
        if (!selected.isNullOrEmpty()) {
            ic.commitText("", 1)
            trReset()
        } else {
            ic.deleteSurroundingText(1, 0)
            trDeleted(1)
        }
        markTyping()
    }

    // ===== المسح بالسحب على زر ⌫: تظليل ثم مسح، والمحذوف يطلع بالشريط العلوي للإرجاع =====

    private var delAnchor = -1          // موقع المؤشر المطلق وقت بداية السحب (-1 = ما نقدر نظلل)
    private var delSnap = ""            // النص قبل المؤشر وقت بداية السحب
    private var delPreSel: String? = null

    private fun delSelBegin() {
        delAnchor = -1; delSnap = ""; delPreSel = null
        if (internalMode()) return
        val ic = currentInputConnection ?: return
        val sel = ic.getSelectedText(0)
        if (!sel.isNullOrEmpty()) { delPreSel = sel.toString(); return }
        delSnap = ic.getTextBeforeCursor(300, 0)?.toString() ?: ""
        try {
            val et = ic.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0)
            if (et != null && et.selectionStart == et.selectionEnd) {
                delAnchor = et.startOffset + et.selectionStart
            }
        } catch (e: Exception) { }
    }

    /** طول آخر n كلمات قبل المؤشر (مع المسافات اللي بينها) */
    private fun delLenFor(n: Int): Int {
        val b = delSnap
        var i = b.length
        repeat(n) {
            while (i > 0 && b[i - 1].isWhitespace()) i--
            while (i > 0 && !b[i - 1].isWhitespace()) i--
        }
        return b.length - i
    }

    /** يظلل آخر n كلمات قبل المؤشر */
    private fun delSelTo(n: Int) {
        if (delPreSel != null || delAnchor < 0) return
        val ic = currentInputConnection ?: return
        val len = delLenFor(n)
        if (len > 0) ic.setSelection(delAnchor - len, delAnchor) else ic.setSelection(delAnchor, delAnchor)
    }

    /** عند رفع الإصبع: يمسح المظلل ويعرضه بالشريط العلوي للإرجاع */
    private fun delSelCommit(n: Int) {
        val ic = currentInputConnection ?: return
        val pre = delPreSel
        if (!pre.isNullOrEmpty()) {
            ic.commitText("", 1)
            trReset()
            showUndo(pre)
            markTyping()
            return
        }
        val len = delLenFor(n)
        if (len <= 0) {
            if (delAnchor >= 0) ic.setSelection(delAnchor, delAnchor)
            return
        }
        val removed = delSnap.substring(delSnap.length - len)
        if (delAnchor >= 0) {
            ic.setSelection(delAnchor - len, delAnchor)
            ic.commitText("", 1)
        } else {
            ic.deleteSurroundingText(len, 0)
        }
        trDeleted(len)
        markTyping()
        showUndo(removed)
    }

    private fun delSelCancel() {
        if (delAnchor >= 0 && delPreSel == null) {
            try { currentInputConnection?.setSelection(delAnchor, delAnchor) } catch (e: Exception) { }
        }
    }

    /** يعرض النص الممسوح بالشريط العلوي 5 ثواني، وبالضغط عليه يرجع */
    private fun showUndo(text: String) {
        if (text.isBlank()) return
        clipSug = text
        clipSugUndo = true
        clipSugAt = SystemClock.uptimeMillis()
        ui.removeCallbacks(clipExpireRun)
        ui.postDelayed(clipExpireRun, 5000L)   // الكلمة الممسوحة تبقى 5 ثواني بالشريط العلوي
        refreshClipChip()
    }

    private fun pressEnter() {
        if (internalMode()) {
            learnCurrent()
            gifSearch()
            return
        }
        learnCurrent()
        if (trActive() && trSeg.isNotBlank()) {
            ui.removeCallbacks(trRun)
            flushTranslate(true)
            return
        }
        doEnter()
    }

    private fun doEnter() {
        val ic = currentInputConnection ?: return
        val info = currentInputEditorInfo
        val opts = info?.imeOptions ?: 0
        val action = opts and EditorInfo.IME_MASK_ACTION
        val noEnterAction = (opts and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0
        if (!noEnterAction && action != EditorInfo.IME_ACTION_NONE &&
            action != EditorInfo.IME_ACTION_UNSPECIFIED
        ) {
            ic.performEditorAction(action)
        } else {
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
        }
    }

    /** النص المحدد، وإن لم يوجد فكل نص الحقل. */
    private fun fieldText(): Pair<String, Boolean> {
        val ic = currentInputConnection ?: return Pair("", false)
        val sel = ic.getSelectedText(0)
        if (!sel.isNullOrEmpty()) return Pair(sel.toString(), true)
        val b = ic.getTextBeforeCursor(5000, 0) ?: ""
        val a = ic.getTextAfterCursor(5000, 0) ?: ""
        return Pair(b.toString() + a.toString(), false)
    }

    private fun replaceFieldText(newText: String, wasSelection: Boolean) {
        val ic = currentInputConnection ?: return
        ownEditUntil = SystemClock.uptimeMillis() + 1500
        if (wasSelection) {
            ic.commitText(newText, 1)
        } else {
            val b = ic.getTextBeforeCursor(5000, 0)?.length ?: 0
            val a = ic.getTextAfterCursor(5000, 0)?.length ?: 0
            ic.deleteSurroundingText(b, a)
            ic.commitText(newText, 1)
        }
    }

    // ================= الزخرفة =================

    private fun fontsPanel(): View {
        val box = panelBox()

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        top.addView(pill("🔄 زخرف النص الحالي", 1.6f, pal.accent, 38, 13f) {
            val st = activeStyle
            if (st == null) {
                toast("اختر زخرفة أولاً")
            } else {
                val (t, sel) = fieldText()
                if (t.isNotEmpty()) replaceFieldText(st.apply(t), sel)
            }
        })
        top.addView(pill("✖ إيقاف", 1f, pal.key, 38, 13f) {
            activeStyle = null
            renderAll()
        })
        box.addView(top)

        val st = activeStyle
        box.addView(
            label(
                if (st != null) "مفعّلة: ${st.name} ← كل ما تكتبه سيُزخرف"
                else "اختر زخرفة ثم اكتب، أو حوّل نصاً موجوداً. (الأطر تُطبَّق على النص مباشرة)",
                12f
            ).apply { setPadding(dp(4), dp(2), dp(4), dp(2)) }
        )

        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        Styles.sections.forEach { (title, list) ->
            grid.addView(label(title, 12f).apply { setPadding(dp(4), dp(8), dp(4), dp(2)) })
            list.chunked(3).forEach { group ->
                val r = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutDirection = View.LAYOUT_DIRECTION_LTR
                }
                group.forEach { s ->
                    val active = activeStyle === s
                    r.addView(pill(s.sample, 1f, if (active) pal.accent else pal.key, 44, 15f) {
                        if (s.local) {
                            activeStyle = if (activeStyle === s) null else s
                            renderAll()
                        } else {
                            val (t, sel) = fieldText()
                            if (t.isNotEmpty()) replaceFieldText(s.apply(t), sel) else toast("اكتب نصاً أولاً")
                        }
                    })
                }
                repeat(3 - group.size) {
                    r.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f) })
                }
                grid.addView(r)
            }
        }
        box.addView(ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(MATCH, 0, 1f)
            addView(grid)
        })
        return box
    }


    // ================= بيانات السمايلات والرموز =================

    private val emojiCats: List<Pair<String, List<String>>> by lazy {
        fun l(s: String) = s.split(" ").filter { it.isNotEmpty() }
        listOf(
            "😀" to l("😀 😃 😄 😁 😆 😅 😂 🤣 🥲 ☺️ 😊 😇 🙂 🙃 😉 😌 😍 🥰 😘 😗 😙 😚 😋 😛 😝 😜 🤪 🤨 🧐 🤓 😎 🥸 🤩 🥳 😏 😒 😞 😔 😟 😕 🙁 ☹️ 😣 😖 😫 😩 🥺 😢 😭 😤 😠 😡 🤬 🤯 😳 🥵 🥶 😱 😨 😰 😥 😓 🤗 🤔 🫣 🤭 🤫 🫡 🤥 😶 😐 😑 😬 🙄 😯 😦 😧 😮 😲 🥱 😴 🤤 😪 😵 🤐 🥴 🤢 🤮 🤧 😷 🤒 🤕 🤑 🤠 😈 👿 👹 👺 🤡 💩 👻 💀 ☠️ 👽 👾 🤖 🎃 😺 😸 😹 😻 😼 😽 🙀 😿 😾"),
            "👋" to l("👋 🤚 🖐️ ✋ 🖖 👌 🤌 🤏 ✌️ 🤞 🫰 🤟 🤘 🤙 👈 👉 👆 🖕 👇 ☝️ 👍 👎 ✊ 👊 🤛 🤜 👏 🙌 👐 🤲 🤝 🙏 ✍️ 💅 🤳 💪 🦾 🦵 🦶 👂 👃 🧠 🫀 🫁 🦷 🦴 👀 👁️ 👅 👄 💋 🩸 👶 🧒 👦 👧 🧑 👱 👨 🧔 👩 🧓 👴 👵 🙍 🙎 🙅 🙆 💁 🙋 🧏 🙇 🤦 🤷 👮 🕵️ 💂 🥷 👷 🤴 👸 👳 👲 🧕 🤵 👰 🤰 🤱 👼 🎅 🤶 🦸 🦹 🧙 🧚 🧛 🧜 🧝 🧞 🧟 💆 💇 🚶 🏃 💃 🕺 👯 🧖 🧘"),
            "❤️" to l("❤️ 🧡 💛 💚 💙 💜 🖤 🤍 🤎 💔 ❣️ 💕 💞 💓 💗 💖 💘 💝 💟 ♥️ 😍 🥰 😘 💋 💌 💐 🌹 🥀 🌺 🌸 🌼 🌷"),
            "🐶" to l("🐶 🐱 🐭 🐹 🐰 🦊 🐻 🐼 🐨 🐯 🦁 🐮 🐷 🐸 🐵 🙈 🙉 🙊 🐒 🐔 🐧 🐦 🐤 🦆 🦅 🦉 🦇 🐺 🐗 🐴 🦄 🐝 🐛 🦋 🐌 🐞 🐜 🐢 🐍 🦎 🐙 🦑 🦐 🦀 🐠 🐟 🐬 🐳 🐋 🦈 🐊 🐅 🐆 🦓 🦍 🐘 🦏 🐪 🐫 🦒 🐃 🐂 🐄 🐎 🐖 🐏 🐑 🐐 🦌 🐕 🐩 🐈 🐓 🦃 🕊️ 🐇 🐁 🐀 🌵 🎄 🌲 🌳 🌴 🌱 🌿 ☘️ 🍀 🍁 🍂 🍃 🌾 🌻 ⭐ 🌟 ✨ ⚡ 🔥 🌈 ☀️ 🌤️ ⛅ ☁️ 🌧️ ⛈️ ❄️ ☃️ 💧 🌊"),
            "🍎" to l("🍏 🍎 🍐 🍊 🍋 🍌 🍉 🍇 🍓 🫐 🍈 🍒 🍑 🥭 🍍 🥥 🥝 🍅 🍆 🥑 🥦 🥒 🌶️ 🌽 🥕 🧄 🧅 🥔 🍠 🥐 🍞 🥖 🥨 🧀 🥚 🍳 🥞 🧇 🥓 🥩 🍗 🍖 🌭 🍔 🍟 🍕 🥪 🌮 🌯 🥙 🍝 🍜 🍲 🍛 🍣 🍱 🍤 🍙 🍚 🍘 🍥 🥟 🍦 🍧 🍨 🍩 🍪 🎂 🍰 🧁 🍫 🍬 🍭 🍮 🍯 🍼 🥛 ☕ 🍵 🧃 🥤 🍺 🍻 🥂 🍷 🥃 🍸 🍹 🍾 🧊 🥄 🍴 🍽️"),
            "⚽" to l("⚽ 🏀 🏈 ⚾ 🥎 🎾 🏐 🏉 🥏 🎱 🏓 🏸 🥅 🏒 🏑 🥍 🏏 ⛳ 🏹 🎣 🥊 🥋 🎽 ⛸️ 🥌 🛹 🛷 ⛷️ 🏂 🏋️ 🤸 🤺 🏇 🧘 🏄 🏊 🚣 🚴 🏆 🥇 🥈 🥉 🏅 🎖️ 🎫 🎟️ 🎪 🎭 🎨 🎬 🎤 🎧 🎼 🎹 🥁 🎷 🎺 🎸 🎻 🎲 🎯 🎳 🎮 🎰 🧩"),
            "🚗" to l("🚗 🚕 🚙 🚌 🚎 🏎️ 🚓 🚑 🚒 🚐 🚚 🚛 🚜 🛵 🏍️ 🚲 🛴 🚨 🚔 🚍 🚘 🚖 ✈️ 🛫 🛬 🚀 🛸 🚁 ⛵ 🚤 🛳️ ⚓ 🚂 🚆 🚇 🚊 🗺️ 🗽 🗼 🏰 🏯 🏟️ 🎡 🎢 🎠 ⛲ 🏖️ 🏝️ 🏜️ 🌋 ⛰️ 🏔️ 🏕️ 🏠 🏡 🏢 🏣 🏥 🏦 🏨 🏪 🏫 🏭 ⛪ 🕌 🕍 🕋 🌅 🌄 🌃 🌉 🌌"),
            "💡" to l("⌚ 📱 💻 ⌨️ 🖥️ 🖨️ 🖱️ 💽 💾 📀 📷 📹 🎥 📞 ☎️ 📟 📺 📻 ⏰ ⏳ 🔋 🔌 💡 🔦 🕯️ 💸 💵 💴 💶 💷 💰 💳 💎 ⚖️ 🔧 🔨 ⚒️ 🛠️ ⛏️ 🔩 ⚙️ 🧲 💣 🔪 🗡️ 🛡️ 🔮 🧿 💈 🔭 🔬 💊 💉 🧬 🦠 🌡️ 🧹 🧺 🧻 🚽 🚿 🛁 🔑 🗝️ 🚪 🛏️ 🛋️ 🎁 🎈 🎀 🎊 🎉 ✉️ 📦 📫 📝 📁 📅 📌 📎 ✂️ 🔒 🔓 🔔 📢 📣 💬 💭 🗯️"),
            "🔣" to l("✅ ❌ ❎ ⭕ ❗ ❓ ❕ ❔ ‼️ ⁉️ 💯 🔞 📵 🚫 ⛔ ⚠️ ♻️ 🔱 ⚜️ ✔️ ☑️ ➕ ➖ ➗ ✖️ 💲 ™️ ©️ ®️ 🔴 🟠 🟡 🟢 🔵 🟣 ⚫ ⚪ 🟤 🔺 🔻 🔶 🔷 ▶️ ⏸️ ⏹️ ⏺️ ⏭️ ⏮️ 🔀 🔁 🔄 ⬆️ ⬇️ ⬅️ ➡️ ↗️ ↘️ ↙️ ↖️ ↕️ ↔️ ☪️ ✡️ ☯️ ☮️"),
            "🏁" to l("🇮🇶 🇸🇦 🇦🇪 🇰🇼 🇶🇦 🇧🇭 🇴🇲 🇾🇪 🇯🇴 🇸🇾 🇱🇧 🇵🇸 🇪🇬 🇱🇾 🇹🇳 🇩🇿 🇲🇦 🇸🇩 🇹🇷 🇮🇷 🇺🇸 🇬🇧 🇫🇷 🇩🇪 🇪🇸 🇮🇹 🇷🇺 🇨🇳 🇯🇵 🇰🇷 🇮🇳 🇵🇰 🇧🇷 🇦🇷 🇨🇦 🇦🇺 🏳️ 🏴 🏁 🚩")
        )
    }

    private val symbolsList: List<String> by lazy {
        ("★ ☆ ♥ ♡ ♦ ♣ ♠ ✓ ✔ ✗ ✘ ➜ → ← ↑ ↓ ↔ ✦ ✧ ☀ ☁ ☂ ☺ ☻ ♪ ♫ ♬ ✆ ✉ ☎ ✂ ✎ ✏ © ® ™ € £ ¥ ₹ ¢ \$ ° ± × ÷ ≠ ≈ ≤ ≥ ∞ √ π Ω µ § ¶ • ◦ ▪ ▫ ■ □ ▲ △ ▼ ▽ ◆ ◇ ○ ● ◎ ☯ ☮ ☪ ♀ ♂ ⚡ ❄ ☘ ❀ ✿ ❁ ❤ ❣ ❥ ‹ › « » “ ” ‘ ’ … ‰ ‼ ⁉ ؟ ، ؛ ٪ ﷺ ﷻ ﴾ ﴿ ۝ ۞ ۩ ﷽")
            .split(" ").filter { it.isNotEmpty() }
    }

    /** روابط مواقع التواصل: الاسم يظهر على الزر، والرابط ينكتب بالحقل (تكمل بعده اسم الحساب أو الرقم) */
    private val socialLinks: Map<String, String> = linkedMapOf(
        "واتساب" to "https://wa.me/964",
        "تيليكرام" to "https://t.me/",
        "انستغرام" to "https://instagram.com/",
        "فيسبوك" to "https://facebook.com/",
        "ماسنجر" to "https://m.me/",
        "تيك توك" to "https://tiktok.com/@",
        "سناب شات" to "https://snapchat.com/add/",
        "يوتيوب" to "https://youtube.com/@",
        "X تويتر" to "https://x.com/",
        "ثريدز" to "https://threads.com/@",
        "لينكدإن" to "https://linkedin.com/in/",
        "بنترست" to "https://pinterest.com/",
        "ديسكورد" to "https://discord.gg/",
        "ريديت" to "https://reddit.com/user/",
        "تويتش" to "https://twitch.tv/",
        "GitHub" to "https://github.com/",
        "@" to "@",
        "#" to "#",
        "_" to "_",
        "https://" to "https://",
        "www." to "www.",
        ".com" to ".com",
        ".iq" to ".iq",
        "@gmail.com" to "@gmail.com",
        "@yahoo.com" to "@yahoo.com",
        "@hotmail.com" to "@hotmail.com",
        "@icloud.com" to "@icloud.com"
    )
    private val SOCIAL_CAT = "🌐 تواصل"

    private val symCats: List<Pair<String, List<String>>> by lazy {
        fun l(t: String) = t.split(" ").filter { it.isNotEmpty() }
        listOf(
            "⭐ عام" to symbolsList,
            SOCIAL_CAT to socialLinks.keys.toList(),
            "✨ بايو" to l("✦ ✧ ✩ ✪ ✫ ✯ ⋆ ˚ ｡ ° ✿ ❀ ꕥ ☾ ☽ ♡ ♥ ღ ➳ ➵ ༄ ༉ ೃ ࿐ ༆ ꧁ ꧂ ༺ ༻ 『 』 「 」 【 】 《 》 〖 〗 ⌜ ⌟ ╰ ╯ ╭ ╮ ∘ • ◦ ● ○ ◉ ◎ ┊ ┆ ︱ ⤷ ↳ ➤ ✎ ✉ ☏ ✆ ⌨ ♛ ♕ ♚ ⚡ ∞ ☯"),
            "♈ أبراج وألعاب" to l("♈ ♉ ♊ ♋ ♌ ♍ ♎ ♏ ♐ ♑ ♒ ♓ ⛎ ♔ ♕ ♖ ♗ ♘ ♙ ♚ ♛ ♜ ♝ ♞ ♟ ♠ ♣ ♥ ♦ ♤ ♧ ♡ ♢ ⚀ ⚁ ⚂ ⚃ ⚄ ⚅"),
            "⌘ تقنية" to l("⌘ ⌥ ⇧ ⌃ ⌫ ⌦ ⏎ ⇥ ⇪ ⎋ ⏏ ⏯ ⏮ ⏭ ⏩ ⏪ ⏸ ⏹ ⏺ ⏻ ⏼ ⭘ ⌚ ⌛ ⏰ ⏱ ⏲ ⏳ ⌨ ✆ ☎ ☏ ✉ ⚙ ⚠ ⚡ ♻ ♿ ⚐ ⚑ ✔ ✘ ☑ ☒ { } [ ] < > | \\ / ~ ^ `"),
            "➜ أسهم" to l("← ↑ → ↓ ↔ ↕ ↖ ↗ ↘ ↙ ⇐ ⇑ ⇒ ⇓ ⇔ ⇕ ➔ ➜ ➝ ➞ ➟ ➠ ➡ ➢ ➣ ➤ ➥ ➦ ➧ ➨ ➩ ➪ ➫ ➬ ➭ ➮ ➯ ➱ ➲ ↩ ↪ ↺ ↻ ⟲ ⟳ ⇄ ⇅ ⇆ ⇇ ⇈ ⇉ ⇊ ▶ ◀ ▷ ◁ » « › ‹ ⤴ ⤵ ↰ ↱ ↲ ↳ ↴ ↵"),
            "❤ قلوب ونجوم" to l("❤ ♥ ♡ ❣ ❥ ❦ ❧ ღ ❢ ❤ ☆ ★ ✪ ✫ ✬ ✭ ✮ ✯ ✰ ✶ ✷ ✸ ✹ ✺ ✡ ✱ ✲ ✳ ✴ ✵ ⭐ ✦ ✧ ❂ ☀ ☼ ⚝ ⛤ ⛥ ⛦ ⛧"),
            "✿ زهور وزخرفة" to l("❀ ❁ ❂ ❃ ✿ ❊ ❋ ✾ ✽ ✻ ✼ ❖ ♔ ♕ ♖ ♗ ♘ ♙ ☙ ☘ ⚘ ⚜ ✠ ✙ ✚ ✛ ✜ ✝ ✞ ✟ ☩ ☨ ☦ ☥ ༺ ༻ ꧁ ꧂ ❝ ❞ ❛ ❜ ❮ ❯ ۞ ۩ ᯽ ꕥ ༒ ᭄ ꦿ"),
            "﷽ إسلامية" to l("﷽ ﷺ ﷻ ﷲ ﴾ ﴿ ۞ ۩ ☪ ☾ ☽ ؏ ؎ ؍ ٭ ۝ ۛ ۚ ۖ ۗ ۘ ۙ ۜ ﷴ ﷵ ﷶ ﷷ ﷸ ﷹ ‎ٰ ٓ ٔ ٕ ً ٌ ٍ َ ُ ِ ّ ْ ـ"),
            "١٢٣ أرقام" to l("٠ ١ ٢ ٣ ٤ ٥ ٦ ٧ ٨ ٩ ۰ ۱ ۲ ۳ ۴ ۵ ۶ ۷ ۸ ۹ ① ② ③ ④ ⑤ ⑥ ⑦ ⑧ ⑨ ⑩ ❶ ❷ ❸ ❹ ❺ ❻ ❼ ❽ ❾ ❿ ⓪ ⑴ ⑵ ⑶ ⑷ ⑸ Ⅰ Ⅱ Ⅲ Ⅳ Ⅴ Ⅵ Ⅶ Ⅷ Ⅸ Ⅹ ⁰ ¹ ² ³ ⁴ ⁵ ⁶ ⁷ ⁸ ⁹ ₀ ₁ ₂ ₃ ₄ ₅ ₆ ₇ ₈ ₉ ½ ⅓ ¼ ¾"),
            "∑ رياضيات" to l("+ − × ÷ = ≠ ≈ ≡ ≤ ≥ < > ± ∓ ∞ √ ∛ ∑ ∏ ∫ ∂ ∆ ∇ ∈ ∉ ∩ ∪ ⊂ ⊃ ⊆ ⊇ ∧ ∨ ¬ ∀ ∃ ∅ ° ′ ″ ‰ π Ω α β γ δ θ λ μ σ φ ω"),
            "\$ عملات" to l("\$ € £ ¥ ₹ ¢ ₩ ₽ ₺ ₪ ₫ ₦ ₱ ฿ ₴ ₸ ₼ ﷼ ¤ ƒ ₿ № ℅ ℗ ℠ ™ © ®"),
            "▲ أشكال" to l("■ □ ▢ ▣ ▤ ▥ ▦ ▧ ▨ ▩ ▪ ▫ ▬ ▭ ▮ ▯ ▰ ▱ ▲ △ ▴ ▵ ▶ ▷ ▸ ▹ ► ▻ ▼ ▽ ▾ ▿ ◀ ◁ ◂ ◃ ◄ ◅ ◆ ◇ ◈ ◉ ◊ ○ ◌ ◍ ◎ ● ◐ ◑ ◒ ◓ ◔ ◕ ◖ ◗ ◘ ◙ ◢ ◣ ◤ ◥ ◦ ◯"),
            "━ خطوط وأقواس" to l("─ ━ │ ┃ ┄ ┅ ┆ ┇ ┈ ┉ ┊ ┋ ┌ ┍ ┎ ┏ ┐ ┑ ┒ ┓ └ ┕ ┖ ┗ ┘ ┙ ┚ ┛ ═ ║ ╔ ╗ ╚ ╝ ╠ ╣ ╦ ╩ ╬ 〔 〕 〈 〉 《 》 「 」 『 』 【 】 〖 〗 ⟨ ⟩ ⟪ ⟫ ❨ ❩ ❪ ❫ ❬ ❭ ❰ ❱ ❲ ❳ ❴ ❵"),
            "♪ متفرقات" to l("♩ ♪ ♫ ♬ ♭ ♮ ♯ ☁ ☂ ☃ ☄ ☉ ☎ ☏ ☐ ☑ ☒ ☓ ☚ ☛ ☜ ☝ ☞ ☟ ☠ ☢ ☣ ☤ ☭ ☮ ☯ ☸ ☹ ☺ ☻ ♀ ♂ ♨ ♻ ♿ ⚐ ⚑ ⚓ ⚔ ⚕ ⚖ ⚙ ⚠ ⚡ ⚽ ⚾ ⛄ ⛅ ⛔ ⛪ ⛵ ⛽ ✈ ✉ ✌ ✍ ✂ ✎ ✏ ✓ ✔ ✗ ✘")
        )
    }

    // ================= الكتابة بالصوت =================

    private fun voicePanel(): View {
        val box = panelBox()
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(pill("ABC", 1f, pal.accent, 38, 13f) { backToKeys() })
        top.addView(label("🎤 الكتابة بالصوت", 14f, pal.text).apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, WRAP, 3f)
        })
        top.addView(holdBtn("⌫") { deleteOne() })
        box.addView(top)

        val langs = listOf(
            "🇮🇶 عراقي" to "ar-IQ", "🇸🇦 عربي عام" to "ar-SA",
            "🇰🇼 خليجي" to "ar-KW", "🇪🇬 مصري" to "ar-EG", "🇺🇸 English" to "en-US"
        )
        box.addView(hScroll(*langs.map { (n, code) ->
            chip(n, voiceLang == code) {
                voiceLang = code
                savePrefs()
                val was = voiceActive
                stopVoice()
                if (was) startVoice() else renderContent()
            }
        }.toTypedArray()))

        val big = TextView(this).apply {
            text = if (voiceActive) "⏹  إيقاف" else "🎤  ابدأ التحدث"
            gravity = Gravity.CENTER
            textSize = 18f
            setTextColor(Color.WHITE)
            background = rounded(if (voiceActive) 0xFFD32F2F.toInt() else pal.accent, 16)
            layoutParams = LinearLayout.LayoutParams(MATCH, dp(60)).apply { setMargins(dp(6), dp(6), dp(6), dp(4)) }
            setOnClickListener {
                fx(it)
                if (voiceActive) { stopVoice(); renderContent() } else startVoice()
            }
        }
        box.addView(big)

        val st = label(
            if (voiceActive) "🎤 تكلّم الآن…" else "اضغط الزر وتكلّم، والنص ينكتب بالحقل مباشرة",
            12f
        ).apply { gravity = Gravity.CENTER }
        voiceStatus = st
        box.addView(st)
        val pv = label("", 14f, pal.text).apply {
            gravity = Gravity.CENTER
            maxLines = 2
        }
        voicePartial = pv
        box.addView(pv)
        return box
    }

    private fun setVoiceStatus(t: String) { voiceStatus?.text = t }

    private fun startVoice() {
        if (androidx.core.content.ContextCompat.checkSelfPermission(
                this, android.Manifest.permission.RECORD_AUDIO
            ) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            toast("اسمح للكيبورد باستخدام المايكروفون")
            try {
                startActivity(
                    Intent(this, MicPermissionActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (e: Exception) {
            }
            return
        }
        if (!android.speech.SpeechRecognizer.isRecognitionAvailable(this)) {
            setVoiceStatus("التعرف على الصوت غير متوفر بجهازك (ثبّت أو حدّث تطبيق Google)")
            return
        }
        voiceActive = true
        renderContent()
        beginListening()
    }

    private fun beginListening() {
        if (!voiceActive) return
        try {
            recognizer?.destroy()
            val r = android.speech.SpeechRecognizer.createSpeechRecognizer(this)
            recognizer = r
            r.setRecognitionListener(object : android.speech.RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) { setVoiceStatus("🎤 تكلّم الآن…") }
                override fun onBeginningOfSpeech() { setVoiceStatus("🎧 أسمعك…") }
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onEvent(eventType: Int, params: Bundle?) {}

                override fun onPartialResults(partialResults: Bundle?) {
                    val t = partialResults
                        ?.getStringArrayList(android.speech.SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                    if (!t.isNullOrBlank()) voicePartial?.text = t
                }

                override fun onResults(results: Bundle?) {
                    val t = results
                        ?.getStringArrayList(android.speech.SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                    voicePartial?.text = ""
                    if (!t.isNullOrBlank()) {
                        currentInputConnection?.commitText(t.trim() + " ", 1)
                        markTyping()
                    }
                    if (voiceActive) ui.postDelayed({ beginListening() }, 250)
                }

                override fun onError(error: Int) {
                    voicePartial?.text = ""
                    when (error) {
                        6, 7 -> if (voiceActive) ui.postDelayed({ beginListening() }, 250)   // صمت / لا تطابق
                        8 -> if (voiceActive) ui.postDelayed({ beginListening() }, 700)      // مشغول
                        5 -> {}                                                              // إلغاء داخلي
                        12, 13 -> {                                                          // اللغة غير مدعومة
                            if (voiceLang != "ar-SA") {
                                voiceLang = "ar-SA"; savePrefs()
                                setVoiceStatus("اللهجة العراقية غير متوفرة بجهازك، استخدمت العربي العام")
                                if (voiceActive) ui.postDelayed({ beginListening() }, 600)
                            } else {
                                stopVoice(); setVoiceStatus("اللغة غير مدعومة في خدمة الصوت")
                            }
                        }
                        9 -> {
                            stopVoice(); setVoiceStatus("الصلاحية ناقصة: اسمح بالمايكروفون")
                            try {
                                startActivity(Intent(this@MyKeyboardService, MicPermissionActivity::class.java)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            } catch (e: Exception) {
                            }
                        }
                        1, 2 -> { stopVoice(); setVoiceStatus("تحتاج اتصال إنترنت للتعرف على الصوت") }
                        else -> { stopVoice(); setVoiceStatus("تعذّر التعرف على الصوت (رمز $error)") }
                    }
                    if (!voiceActive) renderContent()
                }
            })
            val i = Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, voiceLang)
                putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, voiceLang)
                putExtra(android.speech.RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(android.speech.RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                putExtra(android.speech.RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
            }
            r.startListening(i)
        } catch (e: Exception) {
            voiceActive = false
            setVoiceStatus("تعذّر تشغيل التعرف على الصوت")
        }
    }

    private fun stopVoice() {
        voiceActive = false
        try { recognizer?.cancel() } catch (e: Exception) { }
        try { recognizer?.destroy() } catch (e: Exception) { }
        recognizer = null
    }

    private val kaomojiList = listOf(
        ":)", ":(", ":D", ";)", ":P", ":O", ":*", "<3", "XD", ":'(",
        "(^_^)", "(^o^)", "(T_T)", "(>_<)", "(¬_¬)", "(o_O)", "(ಠ_ಠ)", "( ͡° ͜ʖ ͡°)",
        "ʕ•ᴥ•ʔ", "(╯°□°)╯︵ ┻━┻", "┬─┬ ノ( ゜-゜ノ)", "¯\\_(ツ)_/¯", "(づ｡◕‿‿◕｡)づ",
        "(っ◔◡◔)っ ♥", "(ʘ‿ʘ)", "(◕‿◕)", "(｡•́︿•̀｡)", "٩(◕‿◕)۶", "(☞ﾟヮﾟ)☞", "(≧▽≦)",
        "(✿◠‿◠)", "♪┏(・o･)┛♪", "(ᵔᴥᵔ)", "(•‿•)", "(｡♥‿♥｡)", "(¬‿¬)", "ヽ(´▽`)/",
        "(︶︹︺)", "(ง •̀_•́)ง", "(°o°)", "(҂◡_◡)", "ლ(ಠ益ಠლ)"
    )

    // ================= الترجمة التلقائية =================

    private fun trActive() = trAuto && !fieldNoSug && activeStyle == null

    private fun trTyped(s: String) {
        trSeg.append(s)
        trGen++
        ui.removeCallbacks(trRun)
        ui.postDelayed(trRun, 900)
    }

    private fun trDeleted(n: Int) {
        if (!trAuto) return
        trSeg.setLength(maxOf(0, trSeg.length - n))
        trGen++
        ui.removeCallbacks(trRun)
        if (trSeg.isNotBlank()) ui.postDelayed(trRun, 900)
    }

    private fun trReset() {
        trSeg.setLength(0)
        trGen++
        ui.removeCallbacks(trRun)
    }

    /** يترجم ما كُتب (منذ آخر ترجمة) ويستبدله بالترجمة داخل الحقل */
    private fun flushTranslate(thenEnter: Boolean) {
        if (!trActive()) {
            if (thenEnter) doEnter()
            return
        }
        val src = trSeg.toString()
        val ic = currentInputConnection
        if (src.isBlank() || ic == null) {
            trSeg.setLength(0)
            if (thenEnter) doEnter()
            return
        }
        val before = ic.getTextBeforeCursor(src.length, 0)?.toString() ?: ""
        if (before != src) {
            // المؤشر تغيّر أو النص تعدّل من مكان آخر
            trSeg.setLength(0)
            if (thenEnter) doEnter()
            return
        }
        val gen = ++trGen
        val lang = trLang
        io.execute {
            val res: String? = try { Net.translate(src.trim(), lang) } catch (e: Exception) { null }
            ui.post {
                val ok = gen == trGen
                if (ok) {
                    if (res != null) {
                        val ic2 = currentInputConnection
                        val b2 = ic2?.getTextBeforeCursor(src.length, 0)?.toString() ?: ""
                        if (ic2 != null && b2 == src) {
                            ownEditUntil = SystemClock.uptimeMillis() + 1500
                            val trailing = src.substring(src.trimEnd().length)
                            ic2.deleteSurroundingText(src.length, 0)
                            ic2.commitText(res + trailing, 1)
                        }
                        trSeg.setLength(0)
                    } else {
                        toast("تعذّرت الترجمة، تأكد من الإنترنت")
                    }
                }
                if (thenEnter) doEnter()
            }
        }
    }

    /** لوحة اختيار لغة الترجمة التلقائية */
    private fun translatePanel(): View {
        val box = compactBox()
        box.addView(label(
            if (trAuto) "الترجمة التلقائية شغّالة ← " + trLang.uppercase() + " (كل شي تكتبه أو تلصقه يترجم لحاله)"
            else "اختر لغة، وبعدها كل شي تكتبه أو تلصقه بالحقل يترجم تلقائياً",
            12f, pal.text
        ).apply { setPadding(dp(4), dp(2), dp(4), dp(2)) })

        val langs = listOf(
            "العربية" to "ar", "English" to "en", "Türkçe" to "tr", "فارسی" to "fa",
            "کوردی" to "ckb", "Français" to "fr", "Español" to "es", "Deutsch" to "de",
            "Русский" to "ru", "Italiano" to "it", "中文" to "zh-CN", "हिन्दी" to "hi"
        )
        box.addView(hScroll(*langs.map { (name, code) ->
            chip(name, trAuto && code == trLang) {
                trLang = code
                trAuto = true
                trReset()
                prefs.edit().putString("trLang", code).apply()
                toast("الترجمة التلقائية ← $name")
                backToKeys()
            }
        }.toTypedArray()))

        box.addView(hScroll(
            chip("⏹ إيقاف الترجمة", false) {
                trAuto = false
                trReset()
                backToKeys()
            },
            chip("✍ ترجم نص الحقل الآن", false) { translateField() },
            chip(if (floatIsOn(true)) "🌐 إخفاء الزر العائم" else "🌐 زر الترجمة العائم", floatIsOn(true)) { toggleFloat(true) }
        ))
        return box
    }

    /** يترجم كل نص الحقل (أو المحدد) مرة وحدة ويستبدله */
    private fun translateField() {
        val (t, sel) = fieldText()
        if (t.isBlank()) { toast("ما كو نص بالحقل"); return }
        val lang = trLang
        val gen = ++trGen
        io.execute {
            val res: String? = try { Net.translate(t, lang) } catch (e: Exception) { null }
            ui.post {
                if (gen != trGen) return@post
                if (res != null) {
                    replaceFieldText(res, sel)
                    backToKeys()
                } else {
                    toast("تعذّرت الترجمة، تأكد من الإنترنت")
                }
            }
        }
    }

    // ================= اللوحة الموحدة: سمايلات + رموز + تعبيرية + GIF =================

    private fun hubTabs(): View {
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            gravity = Gravity.CENTER_VERTICAL
        }
        r.addView(pill("ABC", 1f, pal.accent, 38, 13f) { backToKeys() })
        val tabs = listOf(
            Triple("😀", TAB_EMOJI, 1f), Triple("♥ رموز", TAB_SYM, 1.4f),
            Triple("(ᵔᴥᵔ)", TAB_KAO, 1.4f), Triple("GIF", TAB_GIF, 1f),
            Triple("🎭 ملصق", TAB_STK, 1.5f)
        )
        tabs.forEach { (name, t, w) ->
            r.addView(pill(name, w, if (hubTab == t) pal.accent else pal.key, 38, 13f) {
                if (hubTab != t) { hubTab = t; renderAll() }
            })
        }
        r.addView(holdBtn("⌫") { deleteOne() })
        return r
    }

    private fun hubPanel(): View {
        if (hubTab == TAB_GIF || hubTab == TAB_STK) return gifPanel()
        val box = panelBox { hubSwipe(it) }
        box.addView(hubTabs())
        when (hubTab) {
            TAB_EMOJI -> {
                val cats = emojiCats
                val catChips = mutableListOf<View>()
                catChips.add(chip("🕘", emojiCat == -1) { emojiCat = -1; renderAll() })
                cats.forEachIndexed { i, c ->
                    catChips.add(chip(c.first, emojiCat == i) { emojiCat = i; renderAll() })
                }
                box.addView(hScroll(*catChips.toTypedArray()))
                val items = if (emojiCat == -1) {
                    if (recentEmoji.isEmpty()) cats[0].second.take(24) else recentEmoji.toList()
                } else cats[emojiCat.coerceIn(0, cats.size - 1)].second
                box.addView(emojiGrid(items, 8, 24f) { pickEmoji(it) })
            }
            TAB_SYM -> {
                box.addView(hScroll(*symCats.mapIndexed { i, c ->
                    chip(c.first, i == symCat) { symCat = i; renderAll() }
                }.toTypedArray()))
                val (catName, items) = symCats[symCat.coerceIn(0, symCats.size - 1)]
                if (catName == SOCIAL_CAT) {
                    // بدون تكرار بالضغط المطوّل حتى ما ينكتب الرابط عدة مرات
                    box.addView(emojiGrid(items, 3, 14f, false) { pickText(socialLinks[it] ?: it) })
                } else {
                    box.addView(emojiGrid(items, 8, 22f) { pickText(it) })
                }
            }
            else -> box.addView(emojiGrid(kaomojiList, 3, 15f) { pickText(it) })
        }
        return box
    }

    private fun emojiGrid(
        items: List<String>, cols: Int, size: Float, canRepeat: Boolean = true, onPick: (String) -> Unit
    ): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val cellH = if (cols >= 6) dp(44) else dp(40)
        items.chunked(cols).forEach { chunk ->
            val r = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutDirection = View.LAYOUT_DIRECTION_LTR
            }
            chunk.forEach { e ->
                r.addView(TextView(this).apply {
                    text = e
                    textSize = size
                    gravity = Gravity.CENTER
                    setTextColor(pal.text)
                    maxLines = 1
                    layoutParams = LinearLayout.LayoutParams(0, cellH, 1f)
                    // ضغطة عادية = سمايل واحد، ضغطة مطولة = يكرر السمايل لين ترفع إصبعك
                    var holding = false
                    val rep = object : Runnable {
                        override fun run() {
                            if (!holding) return
                            onPick(e)
                            ui.postDelayed(this, 80)
                        }
                    }
                    setOnClickListener { fx(it); onPick(e) }
                    if (canRepeat) setOnLongClickListener {
                        fx(it)
                        holding = true
                        rep.run()
                        true
                    }
                    setOnTouchListener { view, ev ->
                        when (ev.actionMasked) {
                            MotionEvent.ACTION_DOWN ->
                                view.animate().scaleX(0.93f).scaleY(0.93f).setDuration(60).start()
                            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                                holding = false
                                ui.removeCallbacks(rep)
                                view.animate().scaleX(1f).scaleY(1f).setDuration(110).start()
                            }
                        }
                        false
                    }
                })
            }
            repeat(cols - chunk.size) {
                r.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(0, cellH, 1f) })
            }
            col.addView(r)
        }
        return ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(MATCH, 0, 1f)
            addView(col)
        }
    }

    private fun pickText(t: String) {
        currentInputConnection?.commitText(t, 1)
        if (trActive()) trTyped(t)
    }

    private fun pickEmoji(e: String) {
        pickText(e)
        if (recentEmoji.firstOrNull() == e) return
        recentEmoji.remove(e)
        recentEmoji.add(0, e)
        while (recentEmoji.size > 32) recentEmoji.removeAt(recentEmoji.size - 1)
        prefs.edit().putString("recentEmoji", recentEmoji.joinToString(" ")).apply()
    }

    // ================= GIF =================

    private fun gifPanel(): View {
        val box = compactBox()
        box.addView(hubTabs())
        val status = label("", 12f).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(1), 0, dp(1))
        }
        val strip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        gifStatus = status
        gifStrip = strip

        val cats = listOf(
            "🔥 رائج" to "", "😂" to "funny", "❤️" to "love",
            "👍" to "thumbs up", "😢" to "sad", "🎉" to "party", "😮" to "wow",
            "😡" to "angry", "🥰" to "cute", "🤝" to "thanks"
        )
        box.addView(hScroll(*cats.map { (name, q) ->
            chip(name, false) { loadGifs(q) }
        }.toTypedArray()))
        box.addView(status)

        if (giphyKey().isEmpty()) {
            status.text = "⚠️ مفتاح GIPHY غير مضبوط داخل Config.kt"
        } else {
            box.addView(HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                layoutParams = LinearLayout.LayoutParams(MATCH, dp(84))
                addView(strip)
            })
            loadGifs(fieldQuery(), true)
        }
        return box
    }

    private fun gifSearch() {
        val q = kbBuf.toString().trim().take(50)
        if (q.isEmpty()) {
            gifStatus?.text = "اكتب كلمة البحث بالكيبورد أولاً"
            return
        }
        loadGifs(q)
    }

    // ================= المحفظة (سجل النسخ) =================

    private fun captureClip(): Boolean {
        try {
            val c = clipMgr?.primaryClip ?: return false
            if (c.itemCount == 0) return false
            if (Build.VERSION.SDK_INT >= 33 &&
                c.description.extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true
            ) return false
            val t = c.getItemAt(0).coerceToText(this)?.toString()?.trim() ?: return false
            if (t.isEmpty() || t.length > 3000) return false
            if (t == clipIgnored) return false
            if (clips.isNotEmpty() && clips[0] == t) return false
            clips.remove(t)
            clips.add(0, t)
            while (clips.size > 40) clips.removeAt(clips.size - 1)
            saveClips()
            return true
        } catch (e: Exception) {
            return false
        }
    }

    private fun primaryClipText(): String? = try {
        clipMgr?.primaryClip?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)?.coerceToText(this)?.toString()?.trim()
    } catch (e: Exception) { null }

    private fun ignoreClip(t: String) {
        if (t.isEmpty()) return
        clipIgnored = t
        prefs.edit().putString("clipIgn", t).apply()
    }

    private fun onClipChanged() {
        // نسخ جديد من المستخدم: نلغي التجاهل حتى يُحفظ حتى لو نفس النص السابق
        if (clipIgnored.isNotEmpty()) {
            clipIgnored = ""
            prefs.edit().remove("clipIgn").apply()
        }
        val changed = captureClip()
        if (changed && ::root.isInitialized && panel == P_CLIP) renderContent()
        // اعرض النص المنسوخ بالشريط العلوي مكان الكلمات المقترحة
        val txt = readClipText()
        if (txt != null) {
            clipSug = txt
            clipSugUndo = false
            clipSugAt = SystemClock.uptimeMillis()
            ui.removeCallbacks(clipExpireRun)
            ui.postDelayed(clipExpireRun, 5 * 60 * 1000L)
            if (::root.isInitialized) refreshClipChip()
        }
    }

    private fun saveClips() {
        val snap = ArrayList(clips)
        io.execute {
            try {
                File(filesDir, "clips.json").writeText(JSONArray(snap).toString())
            } catch (e: Exception) {
            }
        }
    }

    private fun loadClips() {
        clipIgnored = prefs.getString("clipIgn", "") ?: ""
        try {
            val f = File(filesDir, "clips.json")
            if (!f.exists()) return
            val a = JSONArray(f.readText())
            for (i in 0 until a.length()) clips.add(a.getString(i))
        } catch (e: Exception) {
            clips.clear()
        }
    }

    private fun clipPanel(): View {
        val box = panelBox()
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        top.addView(pill("⌨ رجوع", 1f, pal.accent, 38, 13f) { backToKeys() })
        top.addView(pill("🗑 مسح الكل", 1f, pal.key, 38, 13f) {
            primaryClipText()?.let { ignoreClip(it) }
            clips.clear()
            saveClips()
            renderContent()
        })
        top.addView(pill(if (floatIsOn(false)) "📄 إخفاء الزر" else "📄 زر النسخ", 1.3f,
            if (floatIsOn(false)) pal.accent else pal.key, 38, 13f) { toggleFloat(false) })
        box.addView(top)
        box.addView(label(
            if (clips.isEmpty()) "انسخ أي نص وراح يظهر هنا، واضغط عليه حتى يتلصق"
            else "اضغط على النص للصقه  •  ✕ للحذف",
            12f
        ).apply { setPadding(dp(4), dp(2), dp(4), dp(2)) })

        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        clips.toList().forEach { t ->
            val r = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutDirection = View.LAYOUT_DIRECTION_LTR
                gravity = Gravity.CENTER_VERTICAL
            }
            val tv = TextView(this).apply {
                text = t
                textSize = 15f
                maxLines = 3
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(pal.text)
                background = rounded(pal.key)
                setPadding(dp(10), dp(8), dp(10), dp(8))
                layoutParams = LinearLayout.LayoutParams(0, WRAP, 1f).apply {
                    setMargins(dp(2), dp(2), dp(2), dp(2))
                }
                setOnClickListener {
                    fx(it)
                    currentInputConnection?.commitText(t, 1)
                    if (trActive()) trTyped(t)
                }
                pressFx(this)
            }
            r.addView(tv)
            r.addView(smallBtn("✕", 40, pal.key) {
                if (t == primaryClipText()) ignoreClip(t)
                clips.remove(t)
                saveClips()
                renderContent()
            })
            list.addView(r)
        }
        box.addView(ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(MATCH, 0, 1f)
            addView(list)
        })
        return box
    }

    // ================= المرفقات (الاستوديو) =================

    private fun hasMediaPerm(): Boolean {
        val p = if (Build.VERSION.SDK_INT >= 33) android.Manifest.permission.READ_MEDIA_IMAGES
        else android.Manifest.permission.READ_EXTERNAL_STORAGE
        return Build.VERSION.SDK_INT < 23 || androidx.core.content.ContextCompat.checkSelfPermission(
            this, p
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    private fun queryImages(limit: Int): List<Pair<Uri, String>> {
        val out = ArrayList<Pair<Uri, String>>()
        try {
            val base = android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            val proj = arrayOf(
                android.provider.MediaStore.Images.Media._ID,
                android.provider.MediaStore.Images.Media.MIME_TYPE
            )
            contentResolver.query(
                base, proj, null, null,
                android.provider.MediaStore.Images.Media.DATE_ADDED + " DESC"
            )?.use { c ->
                while (c.moveToNext() && out.size < limit) {
                    val id = c.getLong(0)
                    val mime = c.getString(1) ?: "image/jpeg"
                    out.add(android.content.ContentUris.withAppendedId(base, id) to mime)
                }
            }
        } catch (e: Exception) {
        }
        return out
    }

    private fun decodeThumb(uri: Uri, size: Int): Bitmap? {
        return try {
            if (Build.VERSION.SDK_INT >= 29) {
                contentResolver.loadThumbnail(uri, android.util.Size(size, size), null)
            } else {
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
                var sample = 1
                while (o.outWidth / (sample * 2) >= size) sample *= 2
                val o2 = BitmapFactory.Options().apply { inSampleSize = sample }
                contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o2) }
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun attachPanel(): View {
        val box = panelBox()
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(pill("⌨ رجوع", 1f, pal.accent, 38, 13f) { backToKeys() })
        top.addView(label("📎 المرفقات", 14f, pal.text).apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, WRAP, 2f)
        })
        top.addView(pill("🔄 تحديث", 1f, pal.key, 38, 13f) { renderContent() })
        box.addView(top)

        if (!hasMediaPerm()) {
            box.addView(label("لازم تسمح للكيبورد بالوصول للصور حتى تظهر هنا", 13f).apply {
                setPadding(dp(8), dp(10), dp(8), dp(6))
            })
            box.addView(rowOf(pill("السماح بالوصول للصور", 1f, pal.accent, 46, 15f) {
                try {
                    startActivity(
                        Intent(this, MediaPermissionActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                } catch (e: Exception) {
                }
            }))
            box.addView(label("بعد ما تسمح، اضغط 🔄 تحديث", 12f).apply { setPadding(dp(8), dp(6), dp(8), dp(2)) })
            return box
        }

        val status = label("اضغط على الصورة لإرسالها", 12f).apply { setPadding(dp(4), dp(2), dp(4), dp(2)) }
        box.addView(status)
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(MATCH, 0, 1f)
            addView(grid)
        })
        val cols = 4
        val cell = (resources.displayMetrics.widthPixels - dp(8)) / cols - dp(4)
        io.execute {
            val items = queryImages(120)
            ui.post {
                if (panel != P_ATTACH) return@post
                if (items.isEmpty()) status.text = "ما لقيت صور بالاستوديو"
                items.chunked(cols).forEach { rowItems ->
                    val r = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        layoutDirection = View.LAYOUT_DIRECTION_LTR
                    }
                    rowItems.forEach { (uri, mime) ->
                        val iv = ImageView(this).apply {
                            scaleType = ImageView.ScaleType.CENTER_CROP
                            background = rounded(pal.key, 6)
                            layoutParams = LinearLayout.LayoutParams(0, cell, 1f).apply {
                                setMargins(dp(2), dp(2), dp(2), dp(2))
                            }
                            setOnClickListener {
                                fx(it)
                                status.text = "جاري الإرسال…"
                                sendImage(uri, mime) { msg -> status.text = msg }
                            }
                        }
                        r.addView(iv)
                        io.execute {
                            val bm = decodeThumb(uri, cell)
                            if (bm != null) ui.post { iv.setImageBitmap(bm) }
                        }
                    }
                    grid.addView(r)
                }
            }
        }
        return box
    }

    /** ينسخ الصورة للكاش ثم يرسلها للحقل (واتساب وغيره) عبر commitContent */
    private fun sendImage(uri: Uri, mime: String, status: (String) -> Unit) {
        val info = currentInputEditorInfo
        if (currentInputConnection == null || info == null) { status("ما كو حقل كتابة مفتوح"); return }
        val supported = EditorInfoCompat.getContentMimeTypes(info)
            .any { ClipDescription.compareMimeTypes(mime, it) }
        if (!supported) {
            status("هذا التطبيق/الحقل ما يقبل إرسال الصور من الكيبورد")
            return
        }
        io.execute {
            try {
                val dir = File(cacheDir, "gifs")
                dir.mkdirs()
                val ext = when (mime) {
                    "image/png" -> "png"
                    "image/gif" -> "gif"
                    "image/webp" -> "webp"
                    else -> "jpg"
                }
                val f = File(dir, "att_${System.currentTimeMillis()}.$ext")
                contentResolver.openInputStream(uri)?.use { i -> f.outputStream().use { o -> i.copyTo(o) } }
                ui.post {
                    val ic = currentInputConnection
                    val ei = currentInputEditorInfo
                    if (ic == null || ei == null) { status("ما كو حقل كتابة مفتوح"); return@post }
                    try {
                        val fu = FileProvider.getUriForFile(this, "$packageName.fileprovider", f)
                        val desc = ClipDescription("image", arrayOf(mime))
                        var flags = 0
                        if (Build.VERSION.SDK_INT >= 25) {
                            flags = flags or InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION
                        }
                        val ok = InputConnectionCompat.commitContent(
                            ic, ei, InputContentInfoCompat(fu, desc, null), flags, null
                        )
                        status(if (ok) "✔ انرسلت" else "تعذّر إرسال الصورة لهذا التطبيق")
                    } catch (e: Exception) {
                        status("تعذّر إرسال الصورة")
                    }
                }
            } catch (e: Exception) {
                ui.post { status("تعذّر قراءة الصورة") }
            }
        }
    }


    // ================= خزنة الصور (إخفاء الصور من الاستوديو) =================

    private var vaultAdd = false            // false = عرض المخفية، true = اختيار صور من الاستوديو لإخفائها
    private var vaultSelect = false         // وضع التحديد داخل الخزنة
    private var vaultConfirmDel = false
    private val vaultSel = HashSet<String>() // أسماء ملفات الخزنة، أو روابط الصور بوضع الإخفاء


    // ---- قفل الخزنة بالرمز (الرمز يتخزن مشفّر SHA-256 + salt بملف منفصل ما ينمسح بإعادة الضبط) ----
    private val vaultPrefs by lazy { getSharedPreferences("vault", MODE_PRIVATE) }
    private var vaultUnlocked = false
    private var vaultSettingPin = false
    private val pinBuf = StringBuilder()
    private var pinFirst: String? = null
    private var pinMsg = ""
    private var recoveryMode = false          // إدخال رمز الاسترجاع (نسيت الرمز)
    private var recCodeToShow: String? = null // رمز استرجاع جديد ينعرض مرة وحدة ولا ينحفظ إلا بعد ما يأكد المستخدم

    private fun hasRecovery() = vaultPrefs.getString("rh", null) != null

    private fun genRecoveryCode(): String =
        String.format("%08d", java.security.SecureRandom().nextInt(100_000_000))

    private fun saveRecovery(code: String) {
        val salt = java.util.UUID.randomUUID().toString()
        vaultPrefs.edit().putString("rs", salt).putString("rh", pinHash(code, salt)).apply()
    }

    private fun checkRecovery(code: String): Boolean {
        val h = vaultPrefs.getString("rh", null) ?: return false
        return pinHash(code, vaultPrefs.getString("rs", "") ?: "") == h
    }

    /** pill وزنه بالعرض (weight) يحتاج صف أفقي، وإلا بالعمود ينطي عرض 0 ويختفي */
    private fun rowOf(v: View): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        addView(v)
    }

    private fun recoveryCodePanel(): View {
        val box = panelBox()
        val code = recCodeToShow ?: genRecoveryCode().also { recCodeToShow = it }
        box.addView(label("🆘 رمز الاسترجاع", 14f, pal.text).apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP)
            setPadding(0, dp(6), 0, dp(2))
        })
        box.addView(label("اكتبه بمكان آمن. إذا نسيت رمز الخزنة تدخل بيه.", 12f).apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP)
        })
        box.addView(label(code.substring(0, 4) + "   " + code.substring(4), 30f, pal.text).apply {
            gravity = Gravity.CENTER
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP)
            setPadding(0, dp(10), 0, dp(10))
        })
        box.addView(label("⚠ ما يظهر مرة ثانية، ويشتغل مرة وحدة ثم ينعطيك رمز جديد.", 11f).apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP)
            setPadding(0, 0, 0, dp(8))
        })
        box.addView(rowOf(pill("✔ كتبته وحفظته", 1f, pal.accent, 44, 15f) {
            saveRecovery(code)
            recCodeToShow = null
            renderContent()
        }))
        return box
    }

    private fun pinHash(pin: String, salt: String): String =
        java.security.MessageDigest.getInstance("SHA-256").digest((salt + pin).toByteArray())
            .joinToString("") { "%02x".format(it) }

    private fun hasVaultPin() = vaultPrefs.getString("h", null) != null

    private fun saveVaultPin(pin: String) {
        val salt = java.util.UUID.randomUUID().toString()
        vaultPrefs.edit().putString("s", salt).putString("h", pinHash(pin, salt))
            .putInt("fails", 0).putLong("lock", 0L).apply()
    }

    private fun checkVaultPin(pin: String): Boolean {
        val h = vaultPrefs.getString("h", null) ?: return false
        return pinHash(pin, vaultPrefs.getString("s", "") ?: "") == h
    }

    private fun pinPanel(): View {
        val box = panelBox()
        val setMode = !recoveryMode && (!hasVaultPin() || vaultSettingPin)
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            gravity = Gravity.CENTER_VERTICAL
        }
        if (recoveryMode || (vaultSettingPin && hasVaultPin())) {
            top.addView(pill("✖ إلغاء", 1f, pal.key, 34, 13f) {
                recoveryMode = false; vaultSettingPin = false; pinFirst = null; pinBuf.setLength(0); pinMsg = ""; renderContent()
            })
        } else {
            top.addView(pill("⌨ رجوع", 1f, pal.accent, 34, 13f) {
                vaultSettingPin = false; pinFirst = null; pinBuf.setLength(0); pinMsg = ""; backToKeys()
            })
        }
        top.addView(label("🔐 خزنة الصور", 14f, pal.text).apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, WRAP, 2f)
        })
        if (!setMode && !recoveryMode) {
            top.addView(pill("🆘 نسيت؟", 1f, pal.key, 34, 12f) {
                recoveryMode = true; pinBuf.setLength(0); pinMsg = ""; renderContent()
            })
        } else {
            top.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })
        }
        box.addView(top)

        val title = label(
            when {
                recoveryMode -> "اكتب رمز الاسترجاع (8 أرقام)"
                setMode && pinFirst == null -> "اختار رمز جديد (4 إلى 8 أرقام)"
                setMode -> "أعد كتابة الرمز للتأكيد"
                else -> "اكتب رمز الخزنة"
            }, 13f, pal.text
        ).apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP)
            setPadding(0, dp(2), 0, dp(0))
        }
        val dots = label("", 16f, pal.text).apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP)
        }
        val msg = label(
            if (pinMsg.isNotEmpty()) pinMsg
            else if (setMode && pinFirst == null) "بعد ما تختار الرمز يطلع لك رمز استرجاع، احفظه" else "",
            11f
        ).apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP)
        }
        fun say(t: String) { msg.text = t; msg.visibility = if (t.isEmpty()) View.GONE else View.VISIBLE }
        say(msg.text.toString())
        box.addView(title)
        box.addView(dots)
        box.addView(msg)
        fun refresh() { dots.text = if (pinBuf.isEmpty()) "·" else List(pinBuf.length) { "●" }.joinToString("  ") }
        refresh()

        fun submit() {
            val pin = pinBuf.toString()
            if (recoveryMode && pin.length != 8) { say("رمز الاسترجاع 8 أرقام"); return }
            if (pin.length < 4) { say("الرمز لازم 4 أرقام على الأقل"); return }
            if (setMode) {
                if (pinFirst == null) {
                    pinFirst = pin; pinBuf.setLength(0); pinMsg = ""; renderContent()
                } else if (pinFirst == pin) {
                    saveVaultPin(pin)
                    pinFirst = null; pinBuf.setLength(0); pinMsg = ""
                    vaultSettingPin = false; vaultUnlocked = true
                    renderContent()
                } else {
                    pinFirst = null; pinBuf.setLength(0); pinMsg = "الرمزين مو متطابقين، جرّب من جديد"
                    renderContent()
                }
                return
            }
            val now = System.currentTimeMillis()
            val lock = vaultPrefs.getLong("lock", 0L)
            if (now < lock) {
                pinBuf.setLength(0); refresh()
                say("مقفول مؤقتاً، حاول بعد ${(lock - now) / 1000 + 1} ثانية")
                return
            }
            if (recoveryMode && !hasRecovery()) {
                pinBuf.setLength(0); refresh()
                say("ما كو رمز استرجاع محفوظ لهذي الخزنة")
                return
            }
            val okPin = if (recoveryMode) checkRecovery(pin) else checkVaultPin(pin)
            if (okPin && recoveryMode) {
                // رمز الاسترجاع ينحرق بعد الاستعمال، وتختار رمز جديد ثم يطلع لك رمز استرجاع جديد
                vaultPrefs.edit().putInt("fails", 0).putLong("lock", 0L).remove("rh").remove("rs").apply()
                recoveryMode = false; vaultSettingPin = true; pinFirst = null
                pinBuf.setLength(0); pinMsg = "تمام ✔ اختار رمز جديد للخزنة"
                renderContent()
            } else if (okPin) {
                vaultPrefs.edit().putInt("fails", 0).putLong("lock", 0L).apply()
                pinBuf.setLength(0); pinMsg = ""; vaultUnlocked = true
                renderContent()
            } else {
                val f = vaultPrefs.getInt("fails", 0) + 1
                val ed = vaultPrefs.edit().putInt("fails", f)
                if (f >= 5) {
                    val secs = 30L * minOf(f - 4, 20)
                    ed.putLong("lock", now + secs * 1000)
                    say((if (recoveryMode) "رمز الاسترجاع غلط" else "رمز غلط") + " $f مرات، انتظر $secs ثانية")
                } else {
                    say((if (recoveryMode) "رمز الاسترجاع غلط" else "رمز غلط") + " ($f/5)")
                }
                ed.apply()
                pinBuf.setLength(0); refresh()
            }
        }

        fun padRow(): LinearLayout = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9")).forEach { r ->
            val lr = padRow()
            r.forEach { d ->
                lr.addView(pill(d, 1f, pal.key, 36, 17f) {
                    if (pinBuf.length < 8) { pinBuf.append(d); refresh() }
                })
            }
            box.addView(lr)
        }
        val last = padRow()
        last.addView(pill("⌫", 1f, pal.key, 36, 17f) {
            if (pinBuf.isNotEmpty()) pinBuf.setLength(pinBuf.length - 1)
            refresh()
        })
        last.addView(pill("0", 1f, pal.key, 36, 17f) {
            if (pinBuf.length < 8) { pinBuf.append("0"); refresh() }
        })
        last.addView(pill("✔", 1f, pal.accent, 36, 17f) { submit() })
        box.addView(last)
        return box
    }

    private fun vaultFiles(): List<File> =
        (vaultDir(this).listFiles() ?: emptyArray<File>()).filter { it.isFile }.sortedByDescending { it.lastModified() }

    private fun vaultMime(f: File) = when (f.extension.lowercase()) {
        "png" -> "image/png"
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        else -> "image/jpeg"
    }

    private fun decodeFileThumb(f: File, size: Int): Bitmap? = try {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        var sample = 1
        while (o.outWidth / (sample * 2) >= size && o.outHeight / (sample * 2) >= size) sample *= 2
        BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = sample })
    } catch (e: Exception) {
        null
    }

    /** يرجّع الصورة من الخزنة للاستوديو (Pictures/MyKeyboard). يحتاج أندرويد 10 أو أحدث */
    private fun restoreToGallery(f: File): Boolean {
        if (Build.VERSION.SDK_INT < 29) return false
        return try {
            val cv = android.content.ContentValues().apply {
                put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, "IMG_${System.currentTimeMillis()}_${f.nameWithoutExtension.takeLast(4)}.${f.extension}")
                put(android.provider.MediaStore.Images.Media.MIME_TYPE, vaultMime(f))
                put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, "Pictures/MyKeyboard")
                put(android.provider.MediaStore.Images.Media.IS_PENDING, 1)
            }
            val base = android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            val u = contentResolver.insert(base, cv) ?: return false
            val ok = contentResolver.openOutputStream(u)?.use { o ->
                f.inputStream().use { it.copyTo(o) }
                true
            } ?: false
            if (!ok) return false
            cv.clear()
            cv.put(android.provider.MediaStore.Images.Media.IS_PENDING, 0)
            contentResolver.update(u, cv, null, null)
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun vaultPanel(): View {
        if (!vaultUnlocked || vaultSettingPin) return pinPanel()
        if (!hasRecovery() || recCodeToShow != null) return recoveryCodePanel()
        val box = panelBox()
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(pill("⌨ رجوع", 1f, pal.accent, 38, 13f) { backToKeys() })
        top.addView(label("🔒 خزنة الصور", 14f, pal.text).apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, WRAP, 2f)
        })
        top.addView(pill("🔄 تحديث", 1f, pal.key, 38, 13f) { renderContent() })
        box.addView(top)

        val tabs = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        tabs.addView(pill("🖼 المخفية", 1f, if (!vaultAdd) pal.accent else pal.key, 38, 13f) {
            vaultAdd = false; vaultSelect = false; vaultSel.clear(); vaultConfirmDel = false; renderContent()
        })
        tabs.addView(pill("➕ إخفاء صور", 1f, if (vaultAdd) pal.accent else pal.key, 38, 13f) {
            vaultAdd = true; vaultSelect = false; vaultSel.clear(); vaultConfirmDel = false; renderContent()
        })
        tabs.addView(pill("🔑 الرمز", 0.8f, pal.key, 38, 12f) {
            vaultSettingPin = true; pinFirst = null; pinBuf.setLength(0); pinMsg = ""; renderContent()
        })
        box.addView(tabs)

        val status = label(
            if (vaultAdd) "حدد الصور اللي تريد تخفيها من الاستوديو" else "اضغط على الصورة لإرسالها",
            12f
        ).apply { setPadding(dp(4), dp(2), dp(4), dp(2)) }

        val cols = 4
        val cell = (resources.displayMetrics.widthPixels - dp(8)) / cols - dp(4)
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        fun mark(iv: ImageView, sel: Boolean) {
            val pd = if (sel) dp(5) else 0
            iv.setPadding(pd, pd, pd, pd)
            iv.background = rounded(if (sel) pal.accent else pal.key, 6)
        }

        fun newCell(): ImageView = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = rounded(pal.key, 6)
            layoutParams = LinearLayout.LayoutParams(0, cell, 1f).apply {
                setMargins(dp(2), dp(2), dp(2), dp(2))
            }
        }

        if (vaultAdd) {
            if (!hasMediaPerm()) {
                box.addView(label("لازم تسمح للكيبورد بالوصول للصور حتى تظهر هنا", 13f).apply {
                    setPadding(dp(8), dp(10), dp(8), dp(6))
                })
                box.addView(rowOf(pill("السماح بالوصول للصور", 1f, pal.accent, 46, 15f) {
                    try {
                        startActivity(Intent(this, MediaPermissionActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    } catch (e: Exception) {
                    }
                }))
                box.addView(label("بعد ما تسمح، اضغط 🔄 تحديث", 12f).apply { setPadding(dp(8), dp(6), dp(8), dp(2)) })
                return box
            }
            val hideBtn = pill("🔒 إخفاء المحدد (0)", 1f, pal.key, 40, 14f) {
                if (vaultSel.isEmpty()) { status.text = "حدد صورة وحدة على الأقل"; return@pill }
                val list = ArrayList<Uri>(vaultSel.map { Uri.parse(it) })
                try {
                    startActivity(
                        Intent(this, VaultActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            .putParcelableArrayListExtra("uris", list)
                    )
                    vaultSel.clear()
                    status.text = "جاري النقل… بعدها اضغط 🔄 تحديث"
                } catch (e: Exception) {
                    status.text = "تعذّر فتح شاشة الإخفاء"
                }
            }
            box.addView(rowOf(hideBtn))
            box.addView(status)
            box.addView(ScrollView(this).apply {
                layoutParams = LinearLayout.LayoutParams(MATCH, 0, 1f)
                addView(grid)
            })
            io.execute {
                val items = queryImages(120)
                ui.post {
                    if (panel != P_VAULT || !vaultAdd) return@post
                    if (items.isEmpty()) status.text = "ما لقيت صور بالاستوديو"
                    items.chunked(cols).forEach { rowItems ->
                        val r = LinearLayout(this).apply {
                            orientation = LinearLayout.HORIZONTAL
                            layoutDirection = View.LAYOUT_DIRECTION_LTR
                        }
                        rowItems.forEach { (uri, _) ->
                            val iv = newCell()
                            iv.setOnClickListener {
                                fx(it)
                                val k = uri.toString()
                                if (!vaultSel.remove(k)) vaultSel.add(k)
                                mark(iv, k in vaultSel)
                                hideBtn.text = "🔒 إخفاء المحدد (${vaultSel.size})"
                            }
                            r.addView(iv)
                            io.execute {
                                val bm = decodeThumb(uri, cell)
                                if (bm != null) ui.post { iv.setImageBitmap(bm) }
                            }
                        }
                        grid.addView(r)
                    }
                }
            }
            return box
        }

        // ---- عرض الصور المخفية ----
        val files = vaultFiles()
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        val restoreBtn = pill("↩ استرجاع (0)", 1f, pal.key, 38, 12f) {}
        val delBtn = pill("🗑 حذف (0)", 1f, pal.key, 38, 12f) {}
        fun refreshCounts() {
            restoreBtn.text = "↩ استرجاع (${vaultSel.size})"
            delBtn.text = "🗑 حذف (${vaultSel.size})"
            vaultConfirmDel = false
        }
        val selBtn = pill(if (vaultSelect) "✖ إلغاء" else "✔ تحديد", 1f, if (vaultSelect) pal.accent else pal.key, 38, 12f) {
            vaultSelect = !vaultSelect; vaultSel.clear(); vaultConfirmDel = false; renderContent()
        }
        actions.addView(selBtn)
        if (vaultSelect) {
            actions.addView(restoreBtn)
            actions.addView(delBtn)
            restoreBtn.setOnClickListener {
                if (vaultSel.isEmpty()) { status.text = "حدد صور أول"; return@setOnClickListener }
                if (Build.VERSION.SDK_INT < 29) { status.text = "الاسترجاع للاستوديو يحتاج أندرويد 10 أو أحدث"; return@setOnClickListener }
                val names = vaultSel.toList()
                status.text = "جاري الاسترجاع…"
                io.execute {
                    var n = 0
                    names.forEach { nm ->
                        val f = File(vaultDir(this), nm)
                        if (f.exists() && restoreToGallery(f)) { f.delete(); n++ }
                    }
                    ui.post {
                        vaultSel.clear()
                        toast("↩ رجعت $n صورة للاستوديو (Pictures/MyKeyboard)")
                        if (panel == P_VAULT) renderContent()
                    }
                }
            }
            delBtn.setOnClickListener {
                if (vaultSel.isEmpty()) { status.text = "حدد صور أول"; return@setOnClickListener }
                if (!vaultConfirmDel) {
                    vaultConfirmDel = true
                    delBtn.text = "⚠ تأكيد الحذف؟"
                    status.text = "الحذف نهائي وما ينرجّع. اضغط مرة ثانية للتأكيد"
                    return@setOnClickListener
                }
                vaultSel.toList().forEach { File(vaultDir(this), it).delete() }
                vaultSel.clear(); vaultConfirmDel = false
                renderContent()
            }
        }
        box.addView(actions)
        box.addView(status)
        box.addView(ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(MATCH, 0, 1f)
            addView(grid)
        })
        if (files.isEmpty()) {
            status.text = "الخزنة فاضية. من تبويب ➕ إخفاء صور اختار صور تنخفي"
        }
        files.chunked(cols).forEach { rowItems ->
            val r = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutDirection = View.LAYOUT_DIRECTION_LTR
            }
            rowItems.forEach { f ->
                val iv = newCell()
                iv.setOnClickListener {
                    fx(it)
                    if (vaultSelect) {
                        if (!vaultSel.remove(f.name)) vaultSel.add(f.name)
                        mark(iv, f.name in vaultSel)
                        refreshCounts()
                    } else {
                        status.text = "جاري الإرسال…"
                        sendImage(Uri.fromFile(f), vaultMime(f)) { msg -> status.text = msg }
                    }
                }
                r.addView(iv)
                io.execute {
                    val bm = decodeFileThumb(f, cell)
                    if (bm != null) ui.post { iv.setImageBitmap(bm) }
                }
            }
            // نكمل الصف بخانات فاضية حتى تبقى الأحجام متساوية
            repeat(cols - rowItems.size) {
                r.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(0, cell, 1f) })
            }
            grid.addView(r)
        }
        return box
    }

    private fun loadGifs(q: String, fromField: Boolean = false) {
        val key = giphyKey()
        if (key.isEmpty()) return
        val gen = ++gifGen
        lastGifQuery = q.trim()
        gifQueryFromField = fromField
        gifStatus?.text = "جاري التحميل…"
        gifStrip?.removeAllViews()
        val stk = hubTab == TAB_STK
        io.execute {
            try {
                val items = Net.giphy(q, key, stk)
                ui.post {
                    if (gen != gifGen) return@post
                    gifStatus?.text =
                        if (items.isEmpty()) "لا توجد نتائج" else "اضغط على الصورة لإرسالها • اكتب بالحقل للبحث • GIPHY"
                    items.forEach { (thumb, full) -> addGifThumb(thumb, full, gen) }
                }
            } catch (e: Exception) {
                val msg = (e.message ?: e.javaClass.simpleName).take(70)
                ui.post {
                    if (gen == gifGen) gifStatus?.text = "تعذّر التحميل: $msg"
                }
            }
        }
    }

    private fun addGifThumb(thumbUrl: String, fullUrl: String, gen: Int) {
        val iv = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = rounded(pal.key)
            layoutParams = LinearLayout.LayoutParams(dp(90), dp(90)).apply {
                setMargins(dp(3), dp(3), dp(3), dp(3))
            }
            setOnClickListener { sendGif(fullUrl) }
        }
        gifStrip?.addView(iv)
        io.execute {
            try {
                val bmp = URL(thumbUrl).openStream().use { BitmapFactory.decodeStream(it) }
                if (bmp != null) ui.post { if (gen == gifGen) iv.setImageBitmap(bmp) }
            } catch (e: Exception) {
            }
        }
    }

    private fun sendGif(url: String) {
        gifStatus?.text = "جاري تجهيز الـGIF…"
        io.execute {
            try {
                val dir = File(cacheDir, "gifs").apply { mkdirs() }
                val f = File(dir, "gif_${System.currentTimeMillis()}.gif")
                URL(url).openStream().use { i -> f.outputStream().use { o -> i.copyTo(o) } }
                ui.post { commitGif(f, url) }
            } catch (e: Exception) {
                ui.post { gifStatus?.text = "تعذّر تحميل الـGIF" }
            }
        }
    }

    /** يمسح كلمة البحث من الحقل بعد إرسال الملصق/الـGIF (إذا كان البحث من الحقل) */
    private fun clearGifQueryText(ic: android.view.inputmethod.InputConnection) {
        val q = lastGifQuery ?: return
        if (!gifQueryFromField || q.isEmpty()) return
        try {
            val before = ic.getTextBeforeCursor(120, 0)?.toString() ?: return
            val idx = before.lastIndexOf(q)
            if (idx < 0) return
            ic.deleteSurroundingText(before.length - idx, 0)
            // نبقي النتائج الحالية ولا نعيد التحميل بعد المسح
            lastGifQuery = ""
            gifQueryFromField = false
        } catch (e: Exception) {
        }
    }

    private fun commitGif(f: File, url: String) {
        val ic = currentInputConnection
        val info = currentInputEditorInfo
        if (ic == null || info == null) return
        clearGifQueryText(ic)
        val supported = EditorInfoCompat.getContentMimeTypes(info)
            .any { ClipDescription.compareMimeTypes("image/gif", it) }
        if (!supported) {
            ic.commitText(url, 1)
            gifStatus?.text = "هذا التطبيق لا يقبل GIF مباشرة، أُدرج الرابط بدلاً منه"
            return
        }
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", f)
            val desc = ClipDescription("gif", arrayOf("image/gif"))
            val contentInfo = InputContentInfoCompat(uri, desc, Uri.parse(url))
            var flags = 0
            if (Build.VERSION.SDK_INT >= 25) {
                flags = flags or InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION
            }
            val ok = InputConnectionCompat.commitContent(ic, info, contentInfo, flags, null)
            if (!ok) {
                ic.commitText(url, 1)
                gifStatus?.text = "تعذّر إرسال الصورة، أُدرج الرابط"
            }
        } catch (e: Exception) {
            ic.commitText(url, 1)
        }
    }

    private fun cleanCache() {
        try {
            File(cacheDir, "gifs").listFiles()?.forEach {
                if (System.currentTimeMillis() - it.lastModified() > 24L * 3600 * 1000) it.delete()
            }
        } catch (e: Exception) {
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}

/**
 * شاشة الإعدادات الكاملة. تكتب بنفس SharedPreferences ("kb") اللي يقرأ منها الكيبورد،
 * وكل تغيير يُرسل للكيبورد مباشرة (مفتاح ext) فتشوف المعاينة الحيّة بالحقل الأسفل.
 */
class SettingsActivity : Activity() {

    private lateinit var prefs: SharedPreferences
    private lateinit var container: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var preview: EditText
    private val h = Handler(Looper.getMainLooper())
    private var pending = Runnable {}
    private var customInput = ""

    private val bgCol = 0xFFF2F2F7.toInt()
    private val cardCol = Color.WHITE
    private val accCol = 0xFF007AFF.toInt()
    private val txtCol = 0xFF1C1C1E.toInt()
    private val subCol = 0xFF6B6B70.toInt()
    private val chipCol = 0xFFE9E9EE.toInt()

    private val toolIds = listOf("set", "clip", "font", "tr", "mic", "shot", "attach", "vault", "rec")
    private val toolNames = mapOf(
        "set" to "⚙ الضبط", "clip" to "📋 الحافظة", "num" to "123 الأرقام", "font" to "𝓐 الخطوط", "tr" to "文A ترجمة",
        "mic" to "🎤 صوت", "shot" to "📸 لقطة شاشة", "attach" to "📎 مرفق", "vault" to "🔒 خزنة الصور", "rec" to "🔴 تسجيل الشاشة"
    )
    private val arNames = listOf("قياسي", "أبجدي", "أبجد هوز", "عراقي", "مبسط", "سامسونج", "آيفون")
    private val enNames = listOf("QWERTY", "AZERTY", "QWERTZ", "ABC", "Dvorak", "Colemak")
    private val quickAdd = listOf(
        "😂", "🤣", "❤️", "😍", "👍", "🔥", "🙏", "😎", "😭", "🌹",
        "شلونك", "تسلم", "ان شاء الله", "صباح الخير", "السلام عليكم", "الله يسلمك", "OK"
    )

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun lp(w: Int, hh: Int, wt: Float = 0f) = LinearLayout.LayoutParams(w, hh, wt)
    private val match = LinearLayout.LayoutParams.MATCH_PARENT
    private val wrap = LinearLayout.LayoutParams.WRAP_CONTENT

    private fun rounded(c: Int, r: Int) = GradientDrawable().apply {
        setColor(c)
        cornerRadius = dp(r).toFloat()
    }

    private fun tv(t: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = t
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    /** يحفظ ويُعلم الكيبورد بالتغيير (للمعاينة الحيّة) */
    private fun save(block: SharedPreferences.Editor.() -> Unit) {
        prefs.edit().apply(block).putLong("ext", System.currentTimeMillis()).apply()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        prefs = getSharedPreferences("kb", Context.MODE_PRIVATE)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bgCol)
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(cardCol)
            setPadding(dp(14), dp(30), dp(14), dp(10))
        }
        bar.addView(tv("⚙ إعدادات كيبوردي", 20f, txtCol, true).apply { layoutParams = lp(0, wrap, 1f) })
        bar.addView(smallBtn("↺ افتراضي", chipCol, txtCol) { confirmReset() })
        bar.addView(smallBtn("✔ تم", accCol, Color.WHITE) { finish() })
        root.addView(bar)

        scroll = ScrollView(this).apply { layoutParams = lp(match, 0, 1f) }
        container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, dp(24))
        }
        scroll.addView(container)
        root.addView(scroll)

        // معاينة الكيبورد: حقل كتابة حقيقي، الكيبورد الفعلي يظهر تحته وتتغير ألوانه وشكله مباشرة
        val pv = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(cardCol)
            setPadding(dp(12), dp(6), dp(12), dp(6))
        }
        pv.addView(tv("👁 معاينة الكيبورد: اكتب هنا وشوف التغييرات مباشرة بالكيبورد تحت", 12f, subCol))
        preview = EditText(this).apply {
            hint = "اكتب هنا للتجربة"
            textSize = 16f
            setSingleLine(false)
            maxLines = 2
        }
        pv.addView(preview)
        root.addView(pv)

        setContentView(root)
        render()
        h.postDelayed({ showPreviewKeyboard() }, 500)
    }

    private fun showPreviewKeyboard() {
        try {
            preview.requestFocus()
            (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(preview, 0)
        } catch (e: Exception) {
        }
    }

    // ================= عناصر الواجهة =================

    private fun smallBtn(label: String, bg: Int, fg: Int, click: () -> Unit) = tv(label, 14f, fg, true).apply {
        gravity = Gravity.CENTER
        background = rounded(bg, 10)
        setPadding(dp(12), dp(8), dp(12), dp(8))
        layoutParams = lp(wrap, wrap).apply { setMargins(dp(4), 0, dp(4), 0) }
        setOnClickListener { click() }
    }

    private fun chip(text: String, on: Boolean, click: () -> Unit) = tv(
        text, 14f, if (on) Color.WHITE else txtCol
    ).apply {
        gravity = Gravity.CENTER
        background = rounded(if (on) accCol else chipCol, 18)
        setPadding(dp(14), dp(8), dp(14), dp(8))
        layoutParams = lp(wrap, wrap).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) }
        setOnClickListener { click() }
    }

    private fun chips(parent: LinearLayout, labels: List<String>, sel: Int, onClick: (Int) -> Unit) {
        val hs = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        labels.forEachIndexed { i, l -> row.addView(chip(l, i == sel) { onClick(i) }) }
        hs.addView(row)
        parent.addView(hs)
    }

    private fun card(title: String): LinearLayout {
        container.addView(tv(title, 14f, subCol, true).apply { setPadding(dp(20), dp(16), dp(20), dp(4)) })
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(cardCol, 14)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = lp(match, wrap).apply { setMargins(dp(12), 0, dp(12), 0) }
        }
        container.addView(c)
        return c
    }

    private fun note(parent: LinearLayout, t: String) {
        parent.addView(tv(t, 12f, subCol).apply { setPadding(dp(2), dp(4), dp(2), dp(2)) })
    }

    private fun label(parent: LinearLayout, t: String) {
        parent.addView(tv(t, 14f, txtCol, true).apply { setPadding(dp(2), dp(8), dp(2), dp(2)) })
    }

    private fun toggle(parent: LinearLayout, title: String, key: String, def: Boolean, after: (() -> Unit)? = null) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, dp(6))
        }
        row.addView(tv(title, 15f, txtCol).apply { layoutParams = lp(0, wrap, 1f) })
        row.addView(Switch(this).apply {
            isChecked = prefs.getBoolean(key, def)
            setOnCheckedChangeListener { _, b ->
                save { putBoolean(key, b) }
                after?.invoke()
            }
        })
        parent.addView(row)
    }

    private fun slider(
        parent: LinearLayout, title: String, lo: Int, hi: Int, value: Int,
        fmt: (Int) -> String, onSave: (Int) -> Unit
    ) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        val name = tv(title, 14f, txtCol).apply { layoutParams = lp(dp(92), wrap) }
        val vt = tv(fmt(value), 14f, subCol).apply {
            layoutParams = lp(dp(52), wrap)
            gravity = Gravity.CENTER
        }
        val sb = SeekBar(this).apply {
            max = hi - lo
            progress = (value - lo).coerceIn(0, hi - lo)
            layoutParams = lp(0, dp(40), 1f)
        }
        sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                if (!fromUser) return
                vt.text = fmt(p + lo)
                h.removeCallbacks(pending)
                pending = Runnable { onSave(p + lo) }
                h.postDelayed(pending, 150)
            }

            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {
                h.removeCallbacks(pending)
                onSave((s?.progress ?: 0) + lo)
            }
        })
        // أزرار − / + للضبط الدقيق (خطوة وحدة بكل ضغطة، والضغط المطوّل يكرّر)
        fun nudge(d: Int) {
            val nv = (sb.progress + d).coerceIn(0, hi - lo)
            if (nv == sb.progress) return
            sb.progress = nv
            vt.text = fmt(nv + lo)
            h.removeCallbacks(pending)
            pending = Runnable { onSave(nv + lo) }
            h.postDelayed(pending, 150)
        }
        fun stepBtn(label: String, d: Int): TextView {
            val rep = object : Runnable {
                override fun run() { nudge(d); h.postDelayed(this, 80) }
            }
            return tv(label, 20f, txtCol, true).apply {
                gravity = Gravity.CENTER
                background = rounded(chipCol, 8)
                layoutParams = lp(dp(32), dp(32)).apply { setMargins(dp(3), 0, dp(3), 0) }
                setOnTouchListener { v, ev ->
                    when (ev.actionMasked) {
                        android.view.MotionEvent.ACTION_DOWN -> {
                            v.isPressed = true
                            nudge(d)
                            h.postDelayed(rep, 400)
                        }
                        android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                            v.isPressed = false
                            h.removeCallbacks(rep)
                        }
                    }
                    true
                }
            }
        }
        row.addView(name)
        row.addView(stepBtn("−", -1))
        row.addView(sb)
        row.addView(stepBtn("+", 1))
        row.addView(vt)
        parent.addView(row)
    }

    // ================= بناء الصفحة =================

    private fun render() {
        val y = scroll.scrollY
        container.removeAllViews()
        buildImeNotice()
        buildAppearance()
        buildSize()
        buildLetters()
        buildEditor()
        buildSuggest()
        buildTouch()
        buildInteract()
        // توقيع أسفل الصفحة
        container.addView(tv("تصميم حيدر كحيط", 13f, subCol).apply {
            gravity = Gravity.CENTER
            layoutParams = lp(match, wrap).apply { setMargins(0, dp(18), 0, dp(6)) }
        })
        scroll.post { scroll.scrollTo(0, y) }
    }

    private fun buildImeNotice() {
        val cur = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD) ?: ""
        if (cur.contains(packageName)) return
        val c = card("⚠ الكيبورد مو مفعّل كأساسي")
        note(c, "حتى تشوف المعاينة الحيّة لازم تختار «كيبوردي» كالكيبورد الحالي.")
        c.addView(smallBtn("اختيار الكيبورد", accCol, Color.WHITE) {
            (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker()
        })
    }

    private fun buildAppearance() {
        val c = card("🎨 المظهر")
        label(c, "شكل الكيبورد")
        val styleSel = prefs.getInt("kbStyle", 1).coerceIn(0, KB_STYLES.size - 1)
        chips(c, KB_STYLES.map { it.name }, styleSel) { i ->
            save {
                putInt("kbStyle", i)
                val v = KB_STYLES[i].arVar
                if (v >= 0) putInt("arVar", v)
            }
            render()
        }
        label(c, "نمط الكيبورد")
        val th = prefs.getInt("theme", 0)
        chips(c, listOf("🌗 تلقائي", "☀️ نهاري", "🌙 ليلي", "🖼️ صورة"), th) { i ->
            if (i == 3 && !File(filesDir, "kbbg.jpg").exists()) {
                pickBackground()
            } else {
                save { putInt("theme", i) }
                render()
            }
        }
        c.addView(smallBtn("📂 اختيار / تغيير صورة الخلفية", chipCol, txtCol) { pickBackground() })
        label(c, "لون التمييز")
        val ac = prefs.getInt("accent", 0)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        MyKeyboardService.ACCENTS.forEachIndexed { i, col ->
            row.addView(View(this).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(col)
                    if (i == ac) setStroke(dp(3), txtCol)
                }
                layoutParams = lp(dp(38), dp(38)).apply { setMargins(dp(6), dp(6), dp(6), dp(6)) }
                setOnClickListener {
                    save { putInt("accent", i) }
                    render()
                }
            })
        }
        c.addView(row)
    }

    private fun pickBackground() {
        startActivity(Intent(this, MainActivity::class.java).putExtra("pick_bg", true))
    }

    private fun buildSize() {
        val c = card("📐 الحجم والهوامش")
        val hs = (prefs.getFloat("hs", 1f) * 100).toInt().coerceIn(50, 160)
        val fs = (prefs.getFloat("fs", 1f) * 100).toInt().coerceIn(60, 150)
        slider(c, "↕ الارتفاع", 50, 160, hs, { "$it%" }) { v -> save { putFloat("hs", v / 100f) } }
        slider(c, "🔠 الأحرف", 60, 150, fs, { "$it%" }) { v -> save { putFloat("fs", v / 100f) } }
        slider(c, "↔ الفراغ", 0, 16, prefs.getInt("gap", 5), { "$it" }) { v -> save { putInt("gap", v) } }
        val dm = resources.displayMetrics
        val maxSide = (dm.widthPixels / dm.density * 0.45f).toInt()
        slider(c, "◀ يسار", 0, maxSide, prefs.getInt("padL", 0).coerceAtMost(maxSide), { "$it" }) { v -> save { putInt("padL", v) } }
        slider(c, "▶ يمين", 0, maxSide, prefs.getInt("padR", 0).coerceAtMost(maxSide), { "$it" }) { v -> save { putInt("padR", v) } }
        slider(c, "▼ أسفل", 0, 60, prefs.getInt("padB", 0).coerceAtMost(60), { "$it" }) { v -> save { putInt("padB", v) } }
        label(c, "وضع اليد الواحدة")
        val side = (dm.widthPixels / dm.density * 0.25f).toInt()
        val pl = prefs.getInt("padL", 0)
        val pr = prefs.getInt("padR", 0)
        val sel = if (pl == 0 && pr == 0) 0 else if (pl > 0 && pr == 0) 1 else if (pr > 0 && pl == 0) 2 else -1
        chips(c, listOf("كامل", "يد يمين", "يد يسار"), sel) { i ->
            save {
                putInt("padL", if (i == 1) side else 0)
                putInt("padR", if (i == 2) side else 0)
            }
            render()
        }
    }

    private fun buildLetters() {
        val c = card("🔤 الأحرف والأرقام")
        label(c, "ترتيب الأحرف العربية")
        chips(c, arNames, prefs.getInt("arVar", 5).coerceIn(0, arNames.size - 1)) { i ->
            save { putInt("arVar", i) }
            render()
        }
        label(c, "ترتيب الأحرف الإنجليزية")
        chips(c, enNames, prefs.getInt("enVar", 0).coerceIn(0, enNames.size - 1)) { i ->
            save { putInt("enVar", i) }
            render()
        }
        toggle(c, "🔢 صف الأرقام فوق الأحرف", "numRow", false)
        toggle(c, "🙈 إخفاء الرموز الصغيرة خلف الحرف", "hideHints", false)
        note(c, "زر 123 يفتح لوحة الأرقام. اسحب يمين/يسار على المسافة لتغيير اللغة. اضغط مطوّلاً على المسافة وحرّك لتحريك المؤشر.")
    }

    // ---------- تعديل الكيبورد ----------

    private fun loadCustom(): MutableList<String> {
        val out = mutableListOf<String>()
        try {
            val a = JSONArray(prefs.getString("customKeys", "[]") ?: "[]")
            for (i in 0 until a.length()) out.add(a.getString(i))
        } catch (e: Exception) {
        }
        return out
    }

    private fun saveCustom(l: List<String>) {
        save { putString("customKeys", JSONArray(l).toString()) }
    }

    private fun addCustom(t0: String) {
        val t = t0.trim()
        if (t.isEmpty()) return
        val l = loadCustom()
        if (t in l) { Toast.makeText(this, "موجود مسبقاً", Toast.LENGTH_SHORT).show(); return }
        if (l.size >= 12) { Toast.makeText(this, "الحد الأقصى 12 مفتاح", Toast.LENGTH_SHORT).show(); return }
        if (t.length > 30) { Toast.makeText(this, "النص طويل (الحد 30 حرف)", Toast.LENGTH_SHORT).show(); return }
        l.add(t)
        saveCustom(l)
        customInput = ""
        render()
    }

    private fun buildEditor() {
        val c = card("✏️ تعديل الكيبورد")

        label(c, "➕ مفاتيحي: أضف سمايل أو كلمة أو جملة")
        note(c, "تظهر كصف فوق أحرف الكيبورد بكل الأشكال واللغات. اضغط عليها وتنكتب مباشرة.")
        val input = EditText(this).apply {
            hint = "مثال: 😂 أو ان شاء الله"
            setText(customInput)
            textSize = 16f
            setSingleLine(true)
        }
        input.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable?) { customInput = s?.toString() ?: "" }
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
        })
        c.addView(input)
        c.addView(smallBtn("➕ إضافة", accCol, Color.WHITE) { addCustom(customInput) })

        note(c, "إضافة سريعة:")
        chips(c, quickAdd, -1) { i -> addCustom(quickAdd[i]) }

        val cur = loadCustom()
        if (cur.isNotEmpty()) {
            label(c, "مفاتيحك الحالية (الأول = أقصى اليسار)")
            cur.forEachIndexed { i, t ->
                val r = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(3), 0, dp(3))
                }
                r.addView(tv(t, 17f, txtCol).apply {
                    background = rounded(chipCol, 10)
                    setPadding(dp(12), dp(8), dp(12), dp(8))
                    layoutParams = lp(0, wrap, 1f)
                })
                r.addView(smallBtn("▲", chipCol, txtCol) {
                    if (i > 0) { val l = loadCustom(); java.util.Collections.swap(l, i, i - 1); saveCustom(l); render() }
                })
                r.addView(smallBtn("▼", chipCol, txtCol) {
                    val l = loadCustom()
                    if (i < l.size - 1) { java.util.Collections.swap(l, i, i + 1); saveCustom(l); render() }
                })
                r.addView(smallBtn("✕", 0xFFFFD9D9.toInt(), 0xFFC62828.toInt()) {
                    val l = loadCustom(); if (i < l.size) l.removeAt(i); saveCustom(l); render()
                })
                c.addView(r)
            }
        }

        label(c, "🔝 الأزرار العلوية (ترتيب وإخفاء)")
        note(c, "الأول = أقصى اليسار بالشريط")
        val saved = (prefs.getString("tbOrder", "") ?: "").split(",").filter { it in toolIds }.distinct()
        val order = (saved + toolIds.filter { it !in saved }).toMutableList()
        val hidden = (prefs.getString("tbHidden", "") ?: "").split(",").filter { it in toolIds }.toMutableSet()
        fun saveTools() {
            save {
                putString("tbOrder", order.joinToString(","))
                putString("tbHidden", hidden.joinToString(","))
            }
        }
        order.forEachIndexed { i, id ->
            val r = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(2), 0, dp(2))
            }
            r.addView(tv(toolNames[id] ?: id, 15f, txtCol).apply { layoutParams = lp(0, wrap, 1f) })
            r.addView(smallBtn("▲", chipCol, txtCol) {
                if (i > 0) { java.util.Collections.swap(order, i, i - 1); saveTools(); render() }
            })
            r.addView(smallBtn("▼", chipCol, txtCol) {
                if (i < order.size - 1) { java.util.Collections.swap(order, i, i + 1); saveTools(); render() }
            })
            if (id != "set") {
                r.addView(Switch(this).apply {
                    isChecked = id !in hidden
                    setOnCheckedChangeListener { _, on ->
                        if (on) hidden.remove(id) else hidden.add(id)
                        saveTools()
                    }
                })
            }
            c.addView(r)
        }

        label(c, "🔧 حجم ومكان كل زر")
        note(c, "يفتح وضع التعديل على الكيبورد الحقيقي تحت: حدّد أي زر وحرّكه أو كبّره أو أخفِه ثم اضغط «✔ تم».")
        c.addView(smallBtn("✏️ تعديل أزرار الكيبورد", accCol, Color.WHITE) {
            save { putString("cmd", "edit:" + System.currentTimeMillis()) }
            showPreviewKeyboard()
        })
    }

    private fun buildSuggest() {
        val c = card("💡 الاقتراحات والقاموس")
        toggle(c, "💡 تشغيل الاقتراحات", "sug", true)
        note(c, "قواميس جاهزة (كلمات وعبارات) تساعد الاقتراحات، فوق الكلمات اللي يتعلمها الكيبورد منك:")
        toggle(c, "🇮🇶 اللهجة العراقية", "dictIq", true)
        toggle(c, "📖 العربية الفصحى", "dictAr", true)
        toggle(c, "🇺🇸 English", "dictEn", true)
        c.addView(smallBtn("🗑 مسح الكلمات اللي تعلمها الكيبورد", chipCol, txtCol) {
            AlertDialog.Builder(this)
                .setMessage("تمسح كل الكلمات اللي تعلمها الكيبورد من كتابتك؟ (القواميس الجاهزة تبقى)")
                .setPositiveButton("مسح") { _, _ ->
                    save { putString("cmd", "cleardict:" + System.currentTimeMillis()) }
                    Toast.makeText(this, "تم المسح", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("إلغاء", null)
                .show()
        })
    }

    private fun buildTouch() {
        val c = card("👆 حساسية اللمس")
        val sens = prefs.getInt("touchSens", 50).coerceIn(0, 100)
        slider(c, "👆 الحساسية", 0, 100, sens, { "$it%" }) { v -> save { putInt("touchSens", v) } }
        note(c, "50% هي العادي. ارفعها إذا أكو أحرف تضيع وأنت تكتب بسرعة: الإصبع يگدر ينزلق أكثر، واللمسة بين زرّين تنحسب لأقربهم. نزّلها إذا تنكتب أحرف بالغلط من تسحب إصبعك.")
        val lpMs = prefs.getInt("lpDelay", 380).coerceIn(150, 700)
        slider(c, "⏱ المطوّلة", 150, 700, lpMs, { "$it" }) { v -> save { putInt("lpDelay", v) } }
        note(c, "مدة الضغطة المطوّلة بالملّي ثانية (العادي 380). أقل = تستجيب أسرع.")
        c.addView(smallBtn("↺ رجّع حساسية اللمس للعادي", chipCol, txtCol) {
            save { putInt("touchSens", 50); putInt("lpDelay", 380) }
            render()
        })
    }

    private fun buildInteract() {
        val c = card("📳 التفاعل")
        toggle(c, "📳 اهتزاز عند الضغط", "hap", true)
        toggle(c, "🔊 صوت الضغط", "snd", false)
    }

    private fun confirmReset() {
        AlertDialog.Builder(this)
            .setMessage("ترجّع كل إعدادات الكيبورد وأماكن الأزرار للافتراضي؟ (مفاتيحك المضافة تنمسح أيضاً)")
            .setPositiveButton("رجوع للافتراضي") { _, _ ->
                save {
                    putFloat("hs", 1f); putFloat("fs", 1f); putInt("gap", 5)
                    putInt("padL", 0); putInt("padR", 0); putInt("padB", 0)
                    putInt("touchSens", 50); putInt("lpDelay", 380)
                    putInt("arVar", 5); putInt("enVar", 0); putInt("kbStyle", 1)
                    putBoolean("numRow", false); putBoolean("hideHints", false)
                    putInt("theme", 0); putInt("accent", 0)
                    putString("tbOrder", "").putString("tbHidden", "")
                    putString("customKeys", "[]")
                    remove("layouts3"); remove("params3"); remove("merged3"); remove("hiddenK")
                    putString("cmd", "reset:" + System.currentTimeMillis())
                }
                render()
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }
}

// ================= القواميس الجاهزة (مدمجة بالكود) =================

private val DICT_IQ = """# قاموس اللهجة العراقية: الأقدم = الأكثر شيوعاً. السطر بكلمتين أو أكثر = عبارة (تُستخدم للتنبؤ بالكلمة التالية)
شلونك
شلونكم
شلونج
شلون
شكو
ماكو
اكو
شنو
شنوهي
وين
ليش
شكد
شگد
هسه
هسة
هاي
هذا
هذي
هاذا
هاذي
هذولة
هالشي
زين
زينة
تمام
حبيبي
حبيبتي
عيوني
عيني
روحي
قلبي
يابه
ياخي
اخوي
اختي
يمه
يبه
عمي
خالي
صديقي
رفيقي
اني
انت
انتة
انتي
احنة
انتو
هو
هي
هم
مال
مالي
مالك
مالتي
مالته
مالتها
هواية
كلش
شوية
شويه
بعد
بعدين
اليوم
باچر
باجر
البارحة
امس
هناك
هنا
يمك
يم
گدام
قدام
ورا
فوگ
فوق
تحت
جوة
برة
گاعد
قاعد
واكف
رايح
جاي
اجي
اروح
اكل
اشرب
انام
اگعد
اگوم
اشوف
اسمع
اگول
اقول
اريد
تريد
يريد
نريد
ماريد
اكدر
تكدر
اگدر
تگدر
اعرف
تعرف
ماعرف
دا
راح
لو
لا
نعم
اي
ايوه
كلا
ممنون
شكرا
تسلم
تسلمين
عفوا
آسف
سامحني
تزعل
زعلان
فرحان
تعبان
جوعان
عطشان
نعسان
مشغول
فاضي
مريض
صحتك
صحتين
عافية
يعطيك
العافية
عاشت
ايدك
الله
يسلمك
يخليك
يعافيك
يحفظك
يخلي
بسم
والله
لعد
خوش
ولد
بنية
فدوه
تدلل
تدللون
شخبارك
شخبارج
شخباركم
چا
چان
چنت
چنا
چذب
كذب
اگلك
گلتلك
گلتله
گلت
گال
گالت
گالوا
جاي
جابو
جيب
جيبلي
خلي
خليني
خلنا
خلص
خلصت
خلصنا
وياي
وياك
وياج
وياه
وياها
ويانه
وياكم
عندي
عندك
عندج
عنده
عندها
عدنا
عدكم
ماعندي
ماعندك
بيه
بيك
بيج
بيهم
لي
لك
لج
له
لها
لهم
شفت
شفتك
شفتج
شفته
شفتها
سمعت
سمعني
اسمعني
تعال
تعالي
تعالوا
روح
روحي
روحوا
اطلع
اطلعي
انزل
انزلي
اركب
اركبي
اشتري
اشتريت
بيع
بعت
اخذ
خذ
خذي
اعطي
عطيني
عطني
شيل
شيلي
حط
حطي
افتح
سد
سدي
اسكت
اسكتي
استنى
استني
دقيقة
لحظة
ثواني
شوية
سريع
بطيء
بسرعة
على
مهلك
مهلج
شوية شوية
بالراحة
اجل
اجل شنو
هم
كمان
هم
حتى
لان
لأن
بس
بسك
بسج
يعني
يعني شنو
اكيد
طبعا
مو
موش
مب
مال شنو
شكو ماكو
ماكو مشكلة
ماكو شي
اكو شي
هسه اجي
اني جاي
اني رايح
وين رايح
وين جاي
شنو تسوي
شنو سويت
شنو اسوي
شكد سعره
شكد سعرها
هاي شنو
هذا شنو
لا تزعل
عاشت ايدك
الله يسلمك
الله يخليك
الله يعافيك
الله يحفظك
الله يرحمه
الله يرحمها
يعطيك العافية
ان شاء الله
ماشاء الله
الحمد لله
بسم الله
يا الله
صباح الخير
صباح النور
مساء الخير
مساء النور
تصبح على خير
وانت من اهله
كل عام وانتم بخير
شلونك اليوم
شلونك عزيزي
شلونك حبيبي
شخبارك اليوم
خوش ولد
خوش بنية
زين هسه
تمام تمام
على راسي
على عيني
من عيوني
من كل قلبي
يا حبيبي
يا عيوني
يا روحي
يا قلبي
والله العظيم
والله ما اعرف
والله ماكو
لا والله
شوف شنو
شوف هاي
گلتلك لا
گلتله لا
خلي نشوف
خلينا نشوف
بعدين اگلك
اجيك بعدين
اكلمك بعدين
اتصل بيه
اتصلي بيه
دز لي
دزلي
دزلي صورة
دزلي الموقع
دزلي الرقم
شنو اسمك
شنو اسمج
شكو بيك
شكو بيج
شبيك
شبيج
شبي
شبيه
شبيها
شلون اصير
شلون اسوي
شلون اروح
شلون اجي
مو مشكلة
مو زين
مو حلو
حلو
حلوة
جميل
جميلة
وايد
كلش حلو
كلش زين
كلش كلش
احبك
احبج
اموت عليك
اشتاقلك
اشتاقتلك
وحشتني
وحشتيني
اكرهك
اخاف
خايف
خايفة
زعلت
زعلتني
فرحتني
ضحكتني
ضحك
ابتسامة
گلبي
گلبك
گلبج
ثقيل
خفيف
غالي
رخيص
كلفة
فلوس
دينار
الف
الاف
مليون
دولار
كارت
رصيد
شحن
تحويل
حوالة
بنك
راتب
شغل
دوام
مدرسة
جامعة
امتحان
درس
محاضرة
استاذ
معلم
طالب
طالبة
صف
مدير
موظف
مكتب
مطعم
مقهى
كافيه
شاي
چاي
قهوة
ماي
مي
خبز
صمون
رز
تمن
مرگ
مرق
لحم
دجاج
سمك
باقلاء
دولمة
كباب
كبة
تشريب
بيت
بيتنا
بيتكم
دار
شارع
محلة
منطقة
بغداد
البصرة
الموصل
اربيل
النجف
كربلاء
كركوك
السليمانية
الانبار
ديالى
واسط
ذي قار
ميسان
بابل
سيارة
سيارتي
تكسي
باص
قطار
طيارة
مطار
سفر
رحلة
حجز
تذكرة
موبايل
تلفون
نت
انترنت
واي فاي
شبكة
واتساب
تلگرام
انستا
فيسبوك
تيك توك
يوتيوب
سناب
ستوري
ستوريات
بث
مباشر
فيديو
صورة
صوره
رسالة
مسج
مسجات
كول
اتصال
مكالمة
رقم
رقمي
رقمك
واتس
ارسل
ارسلي
دز
دزلي
دزيت
دزيتلك
وصل
وصلت
وصلني
وصلتك
تم
تمت
تمام عليك
اوكي
ok
كافي
يكفي
زيادة
ناقص
اكثر
اقل
اول
ثاني
ثالث
اخر
قبل
وراها
بيها
بيهم
هيج
هيچ
هيجي
هيچي
هالمرة
هالسنة
هالشهر
هالاسبوع
اسبوع
شهر
سنة
يوم
ليلة
صبح
ظهر
عصر
مغرب
عشاء
فجر
صلاة
صلي
اصلي
صوم
رمضان
عيد
مبارك
عيدك
عيدكم
مبروك
الف مبروك
عقبال
عقبالك
الله يبارك
الله يبارك بيك
الله يوفقك
الله يوفقك حبيبي
ربي يخليك
ربي يحفظك
حفظك الله
ان شاء الله خير
خير ان شاء الله
شلونها
شلونه
شلونهم
وين هو
وين هي
وين هم
متى
شوكت
شوكت تجي
شوكت تروح
شوكت يوصل
منو
منو هذا
منو هاي
منو اتصل
لمن
لمنو
ليش هيج
ليش ماجيت
ليش ما رديت
رد
رديت
رديلي
ردي
رد علي
ما رديت
ما جاوبت
جاوب
جاوبني
اكتب
اكتبلي
كتبت
اقرا
اقرالي
قريت
تفضل
تفضلي
تفضلوا
اهلا
اهلين
هلا
هلا والله
هلا بيك
هلا بيج
هلا بيكم
يا هلا
اهلا وسهلا
حياك الله
حياكم الله
مرحبا
مرحبتين
سلام
سلامات
السلام عليكم
وعليكم السلام
وعليكم السلام ورحمة الله
في امان الله
الله وياك
الله وياكم
الى اللقاء
نشوفك
نشوفك بعدين
اشوفك
اشوفك باچر
اشوفك قريب
تخرب
تخرب بيتك
عمري
عمري انت
ابوي
امي
ابوية
امية
اخواني
اهلي
اهلنا
جيراننا
ناسنا
شباب
شباب شنو
بنات
ولاد
اطفال
جهال
جاهل
چبير
كبير
صغير
زغير
طويل
قصير
سمين
نحيف
ابيض
اسود
احمر
اخضر
ازرق
اصفر
"""

private val DICT_AR = """# قاموس العربية الفصحى
في
من
على
إلى
الى
عن
مع
هذا
هذه
ذلك
تلك
التي
الذي
الذين
كان
كانت
يكون
تكون
ليس
ليست
أن
إن
أنا
أنت
أنتم
هو
هي
هم
نحن
ما
ماذا
لماذا
كيف
أين
متى
من
كم
هل
لا
نعم
بل
لكن
ثم
أو
أم
إذا
إذ
حتى
لأن
لان
قد
لقد
سوف
كل
بعض
أي
غير
بين
بعد
قبل
عند
عندما
حيث
مثل
خلال
أمام
خلف
فوق
تحت
داخل
خارج
جدا
كثيرا
قليلا
دائما
أحيانا
أبدا
اليوم
غدا
أمس
الآن
هنا
هناك
أيضا
فقط
ربما
بالتأكيد
شكرا
عفوا
من فضلك
لو سمحت
مرحبا
أهلا
أهلا وسهلا
السلام عليكم
وعليكم السلام
وعليكم السلام ورحمة الله وبركاته
صباح الخير
مساء الخير
صباح النور
مساء النور
تصبح على خير
مع السلامة
إلى اللقاء
كيف حالك
كيف حالكم
بخير
الحمد لله
ما شاء الله
إن شاء الله
بإذن الله
جزاك الله خيرا
بارك الله فيك
الله يعطيك العافية
تقبل الله
كل عام وأنتم بخير
عيد مبارك
رمضان كريم
مبروك
ألف مبروك
تهانينا
آسف
أعتذر
سامحني
أحبك
أشتاق إليك
اشتقت إليك
أريد
أريد أن
أستطيع
لا أستطيع
أعرف
لا أعرف
أفهم
لا أفهم
أعتقد
أظن
أرى
أسمع
أقول
أذهب
أجيء
أكتب
أقرأ
أعمل
أدرس
أنام
أستيقظ
آكل
أشرب
أحتاج
أحب
أكره
أتمنى
أنتظر
أرسل
أرسلت
استلمت
وصلت
وصلني
اتصل
اتصلت
اتصل بي
كلمني
أخبرني
قل لي
أعطني
خذ
تعال
اذهب
انتظر
توقف
ابدأ
انتهى
تم
تمت
يمكن
يمكنني
يمكنك
يجب
ينبغي
لازم
مهم
ضروري
مشكلة
حل
سؤال
جواب
إجابة
معلومة
معلومات
خبر
أخبار
موضوع
فكرة
رأي
طلب
طلبات
عمل
وظيفة
شركة
مؤسسة
مدرسة
جامعة
كلية
طالب
طالبة
معلم
أستاذ
دكتور
مهندس
محامي
طبيب
مستشفى
صيدلية
دواء
مريض
صحة
بيت
منزل
شقة
غرفة
مطبخ
حمام
باب
نافذة
سيارة
طريق
شارع
مدينة
بلد
دولة
وطن
عاصمة
سوق
محل
مطعم
فندق
مطار
سفر
رحلة
تذكرة
حجز
وقت
ساعة
دقيقة
ثانية
يوم
أسبوع
شهر
سنة
صباح
ظهر
عصر
مساء
ليل
نهار
اليوم الأول
الأسبوع القادم
الشهر القادم
السنة القادمة
الأحد
الاثنين
الثلاثاء
الأربعاء
الخميس
الجمعة
السبت
يناير
فبراير
مارس
أبريل
مايو
يونيو
يوليو
أغسطس
سبتمبر
أكتوبر
نوفمبر
ديسمبر
واحد
اثنان
ثلاثة
أربعة
خمسة
ستة
سبعة
ثمانية
تسعة
عشرة
مئة
ألف
مليون
أول
ثاني
ثالث
آخر
جديد
قديم
كبير
صغير
طويل
قصير
جميل
حلو
جيد
سيء
سهل
صعب
سريع
بطيء
قريب
بعيد
مفتوح
مغلق
حار
بارد
غالي
رخيص
كثير
قليل
كامل
فارغ
صحيح
خطأ
حقيقي
ممكن
مستحيل
مناسب
مشغول
متاح
جاهز
موجود
مفقود
الله
محمد
القرآن
الصلاة
الدعاء
الإسلام
الحمد لله رب العالمين
بسم الله الرحمن الرحيم
لا إله إلا الله
سبحان الله
الله أكبر
أستغفر الله
حسبنا الله ونعم الوكيل
لا حول ولا قوة إلا بالله
اللهم صل على محمد
اللهم آمين
والله
يا رب
ربنا
إخوان
أخي
أختي
أبي
أمي
ابني
ابنتي
زوجي
زوجتي
صديق
صديقي
صديقتي
أهلي
عائلة
أسرة
أطفال
ولد
بنت
رجل
امرأة
شاب
شابة
الناس
الجميع
أحد
لا أحد
شيء
لا شيء
كل شيء
مكان
زمان
سبب
نتيجة
طريقة
هدف
حاجة
قيمة
سعر
ثمن
مال
نقود
دينار
دولار
ريال
درهم
جنيه
بنك
حساب
تحويل
دفع
مبلغ
فاتورة
عقد
اتفاق
موعد
اجتماع
رسالة
بريد
هاتف
جوال
رقم
صورة
فيديو
ملف
مستند
تطبيق
برنامج
موقع
شبكة
إنترنت
حاسوب
شاشة
لوحة
مفتاح
كلمة
جملة
لغة
عربية
إنجليزية
ترجمة
معنى
اسم
عنوان
تاريخ
مرحبا بك
شكرا لك
شكرا جزيلا
شكرا على اهتمامك
أتمنى لك التوفيق
أتمنى لك يوما سعيدا
أعتذر عن التأخير
في أقرب وقت
في أسرع وقت
بكل سرور
بالتوفيق
تحياتي
مع تحياتي
مع خالص التحية
نرجو منكم
نشكركم على
نود إعلامكم
يرجى التواصل
تم الإرسال
تم الاستلام
تم التحويل
قيد المراجعة
قيد التنفيذ
في انتظار ردكم
في انتظار الرد
أرجو الرد
أرجو إرسال
أرجو منك
هل يمكنك
هل تستطيع
هل لديك
هل هذا صحيح
ما رأيك
ما اسمك
ما هو
ما هي
كم السعر
كم الساعة
أين أنت
أين المكان
متى تصل
متى نلتقي
لماذا تأخرت
كيف أصل
"""

private val DICT_EN = """# English common words (most frequent first). Lines with several words = phrases for next-word prediction
the
be
to
of
and
in
that
have
it
for
not
on
with
he
as
you
do
at
this
but
his
by
from
they
we
say
her
she
or
an
will
my
one
all
would
there
their
what
so
up
out
if
about
who
get
which
go
me
when
make
can
like
time
no
just
him
know
take
people
into
year
your
good
some
could
them
see
other
than
then
now
look
only
come
its
over
think
also
back
after
use
two
how
our
work
first
well
way
even
new
want
because
any
these
give
day
most
us
is
are
was
were
been
has
had
did
does
am
im
hello
hi
hey
thanks
thank
please
sorry
yes
okay
ok
sure
maybe
right
great
nice
cool
awesome
love
miss
happy
sad
angry
tired
hungry
busy
free
ready
late
early
soon
today
tomorrow
yesterday
tonight
morning
evening
night
week
month
weekend
monday
tuesday
wednesday
thursday
friday
saturday
sunday
where
why
here
home
house
room
car
phone
call
text
message
send
sent
receive
reply
answer
ask
tell
told
talk
speak
meet
see you
wait
stop
start
finish
help
need
try
let
put
keep
bring
buy
sell
pay
cost
price
money
cash
card
bank
account
order
delivery
shop
store
market
food
eat
drink
water
coffee
tea
lunch
dinner
breakfast
sleep
wake
walk
run
drive
travel
trip
flight
ticket
hotel
airport
city
country
street
road
school
class
teacher
student
exam
study
learn
read
write
book
paper
file
document
photo
picture
video
music
song
movie
game
play
watch
listen
sing
dance
friend
family
brother
sister
mother
father
son
daughter
wife
husband
boy
girl
man
woman
child
baby
people
person
everyone
someone
anyone
nothing
something
everything
anything
always
never
sometimes
often
usually
really
very
too
much
many
more
less
enough
again
still
already
almost
maybe
probably
actually
exactly
definitely
absolutely
honestly
basically
anyway
however
although
though
while
during
before
until
since
between
without
within
through
around
against
among
above
below
under
inside
outside
behind
beside
near
far
left
right
next
last
long
short
big
small
large
little
high
low
old
young
hot
cold
warm
cool
fast
slow
easy
hard
difficult
simple
important
possible
impossible
different
same
real
true
false
wrong
correct
safe
dangerous
beautiful
pretty
ugly
clean
dirty
full
empty
open
close
closed
open
available
online
offline
internet
wifi
network
phone number
email
password
login
account
app
website
link
download
upload
share
like
comment
follow
post
story
live
video call
voice
message me
call me
text me
let me know
i will
i can
i could
i should
i would
i have
i am
i do not
i dont
i love you
i miss you
i need
i want
i think
i know
i see
i understand
i agree
i hope
you are
you can
you will
you should
you know
you want
you need
how are you
how is it going
how much
how many
how long
how old
what is
what are
what time
what happened
what do you
where are you
where is
when will
when are you
why not
why did
who is
who are
thank you
thank you so much
thanks a lot
no problem
you are welcome
good morning
good afternoon
good evening
good night
good luck
good job
well done
see you
see you later
see you soon
see you tomorrow
talk to you later
have a nice day
have a great day
take care
be careful
all the best
best regards
kind regards
looking forward
as soon as possible
let me check
let me see
let us know
please send
please call
please reply
please confirm
on my way
at home
at work
at school
in the morning
in the evening
in a minute
in a moment
right now
right away
for sure
of course
no way
come on
go ahead
hold on
wait for me
call you back
call me back
happy birthday
happy new year
merry christmas
congratulations
welcome
"""

