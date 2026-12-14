package com.example.mykeyboard

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import com.googlecode.tesseract.android.TessBaseAPI
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** قراءة النص من الصور (عربي + إنجليزي) عبر Tesseract. ملفات اللغة تُنزَّل مرة وحدة. */
object Ocr {
    private const val BASE = "https://github.com/tesseract-ocr/tessdata_fast/raw/main/"

    private fun dir(ctx: Context) = File(ctx.filesDir, "tessdata")

    fun ready(ctx: Context, need: String = "ara+eng"): Boolean =
        need.split("+").all { File(dir(ctx), "$it.traineddata").let { f -> f.exists() && f.length() > 100_000 } }

    /** ينزّل ملفات اللغة (يحتاج انترنت). يرمي استثناء إذا فشل. */
    fun download(ctx: Context, need: String = "ara+eng") {
        val d = dir(ctx)
        d.mkdirs()
        for (l in need.split("+")) {
            val out = File(d, "$l.traineddata")
            if (out.exists() && out.length() > 100_000) continue
            val tmp = File(d, "$l.part")
            val c = URL("$BASE$l.traineddata").openConnection() as HttpURLConnection
            c.connectTimeout = 15000
            c.readTimeout = 40000
            c.instanceFollowRedirects = true
            try {
                c.inputStream.use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
            } finally {
                c.disconnect()
            }
            if (tmp.length() < 100_000) { tmp.delete(); throw RuntimeException("bad download") }
            tmp.renameTo(out)
        }
    }

    private var engine: TessBaseAPI? = null
    private var engineLangs = ""

    /** keep=true يبقي المحرك محمّل (للترجمة الحية حتى تكون أسرع)، وrelease() يحرّره */
    @Synchronized
    fun recognize(ctx: Context, src: Bitmap, keep: Boolean = false, langs: String = "ara+eng", fast: Boolean = false): String {
        if (engine != null && engineLangs != langs) release()
        var api = engine
        if (api == null) {
            api = TessBaseAPI()
            if (!api.init(ctx.filesDir.absolutePath, langs)) { api.recycle(); return "" }
            engine = api
            engineLangs = langs
        }
        try {
            api.setImage(prep(if (fast) shrink(src) else src, if (fast) 800 else 900))
            val t = api.getUTF8Text() ?: ""
            return t.replace(Regex("\n{3,}"), "\n\n").trim()
        } finally {
            if (!keep) release()
        }
    }

    @Synchronized
    fun release() {
        try { engine?.recycle() } catch (e: Exception) { }
        engine = null
    }

    /** تدرّج رمادي + قلب الألوان إذا الخلفية غامقة + تكبير الصور الصغيرة (يحسّن الدقة) */
    private fun shrink(b: Bitmap): Bitmap =
        if (b.width > 800 && b.height < b.width)
            Bitmap.createScaledBitmap(b, 800, (b.height * 800f / b.width).toInt().coerceAtLeast(1), true)
        else b

    private fun prep(src: Bitmap, minW: Int): Bitmap {
        var b = src
        if (b.width < minW) {
            val k = minW.toFloat() / b.width
            b = Bitmap.createScaledBitmap(b, minW, (b.height * k).toInt().coerceAtLeast(1), true)
        }
        // متوسط السطوع بأخذ عينات
        var sum = 0L; var n = 0
        val stepX = (b.width / 40).coerceAtLeast(1)
        val stepY = (b.height / 40).coerceAtLeast(1)
        var y = 0
        while (y < b.height) {
            var x = 0
            while (x < b.width) {
                val p = b.getPixel(x, y)
                sum += (Color.red(p) * 3 + Color.green(p) * 6 + Color.blue(p)) / 10
                n++
                x += stepX
            }
            y += stepY
        }
        val dark = n > 0 && sum / n < 110
        val out = Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888)
        val cm = ColorMatrix().apply { setSaturation(0f) }
        if (dark) {
            cm.postConcat(ColorMatrix(floatArrayOf(
                -1f, 0f, 0f, 0f, 255f,
                0f, -1f, 0f, 0f, 255f,
                0f, 0f, -1f, 0f, 255f,
                0f, 0f, 0f, 1f, 0f
            )))
        }
        Canvas(out).drawBitmap(b, 0f, 0f, Paint().apply { colorFilter = ColorMatrixColorFilter(cm) })
        return out
    }
}
