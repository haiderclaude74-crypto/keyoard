package com.example.mykeyboard

import android.app.Activity
import android.app.RecoverableSecurityException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.widget.Toast
import java.io.File
import java.util.UUID

/** مجلد الخزنة: داخل تخزين التطبيق الخاص (ما يظهر بالاستوديو ولا يدخل بالنسخ الاحتياطي) */
fun vaultDir(c: Context): File = File(c.noBackupFilesDir, "vault")

/**
 * شفّافة: تنقل الصور المحددة لخزنة الكيبورد ثم تطلب من النظام حذف الأصل من الاستوديو
 * (على أندرويد 11+ يطلع نظام الموافقة مرة وحدة لكل الصور).
 */
class VaultActivity : Activity() {
    private val reqDelete = 41
    private val queue = ArrayList<Uri>()
    private val tried = HashSet<Uri>()
    private var saved = 0
    private var failed = 0

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uris: ArrayList<Uri>? = if (Build.VERSION.SDK_INT >= 33)
            intent.getParcelableArrayListExtra("uris", Uri::class.java)
        else
            intent.getParcelableArrayListExtra<Uri>("uris")
        if (uris.isNullOrEmpty()) { finish(); return }
        Thread {
            val done = ArrayList<Uri>()
            val dir = vaultDir(this)
            dir.mkdirs()
            for (u in uris) {
                try {
                    val mime = contentResolver.getType(u) ?: "image/jpeg"
                    val ext = when (mime) {
                        "image/png" -> "png"
                        "image/gif" -> "gif"
                        "image/webp" -> "webp"
                        else -> "jpg"
                    }
                    val f = File(dir, "v_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}.$ext")
                    val ok = contentResolver.openInputStream(u)?.use { i ->
                        f.outputStream().use { o -> i.copyTo(o) }
                        true
                    } ?: false
                    if (ok && f.length() > 0) done.add(u) else f.delete()
                } catch (e: Exception) {
                }
            }
            runOnUiThread { deleteOriginals(done) }
        }.start()
    }

    private fun deleteOriginals(list: List<Uri>) {
        if (list.isEmpty()) {
            Toast.makeText(this, "تعذّر نقل الصور للخزنة", Toast.LENGTH_LONG).show()
            finish(); return
        }
        saved = list.size
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                val pi = MediaStore.createDeleteRequest(contentResolver, list)
                startIntentSenderForResult(pi.intentSender, reqDelete, null, 0, 0, 0)
            } else {
                queue.addAll(list)
                deleteNext()
            }
        } catch (e: Exception) {
            failed = saved
            finishUp()
        }
    }

    private fun deleteNext() {
        while (queue.isNotEmpty()) {
            val u = queue[0]
            try {
                contentResolver.delete(u, null, null)
                queue.removeAt(0)
            } catch (e: SecurityException) {
                if (Build.VERSION.SDK_INT >= 29 && e is RecoverableSecurityException && tried.add(u)) {
                    try {
                        startIntentSenderForResult(
                            e.userAction.actionIntent.intentSender, reqDelete, null, 0, 0, 0
                        )
                        return
                    } catch (e2: Exception) {
                    }
                }
                queue.removeAt(0); failed++
            } catch (e: Exception) {
                queue.removeAt(0); failed++
            }
        }
        finishUp()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != reqDelete) { finish(); return }
        if (Build.VERSION.SDK_INT >= 30) {
            if (resultCode != RESULT_OK) failed = saved
            finishUp()
        } else {
            if (resultCode != RESULT_OK && queue.isNotEmpty()) { queue.removeAt(0); failed++ }
            deleteNext()
        }
    }

    private fun finishUp() {
        val msg = if (failed == 0) "🔒 انخفت $saved صورة"
        else "انحفظت بالخزنة، بس تعذّر حذف الأصل من الاستوديو لـ $failed صورة"
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        finish()
    }
}
