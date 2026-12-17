package com.example.mykeyboard

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.MediaStore
import android.widget.Toast
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** تسجيل الشاشة (فيديو + صوت المايك إذا مسموح). يُحفظ بالمعرض داخل Movies/MyKeyboard */
class ScreenRecordService : Service() {

    companion object {
        const val ACTION_STOP = "com.example.mykeyboard.REC_STOP"
        private const val CH = "kb_rec"
        private const val NID = 77

        @Volatile var running = false
        @Volatile var onChange: (() -> Unit)? = null
        private var instance: ScreenRecordService? = null

        fun stop() {
            val s = instance ?: return
            Handler(Looper.getMainLooper()).post { s.stopRecording() }
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private var projection: MediaProjection? = null
    private var recorder: MediaRecorder? = null
    private var vd: VirtualDisplay? = null
    private var tmp: File? = null
    private var stopping = false

    override fun onBind(intent: Intent?): IBinder? = null

    private fun micOk() = Build.VERSION.SDK_INT < 23 ||
        checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    @Suppress("DEPRECATION")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            if (running) stopRecording() else stopSelf()
            return START_NOT_STICKY
        }
        if (running) return START_NOT_STICKY
        val code = intent?.getIntExtra("code", 0) ?: 0
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33)
            intent?.getParcelableExtra("data", Intent::class.java)
        else
            intent?.getParcelableExtra<Intent>("data")
        if (data == null) { stopSelf(); return START_NOT_STICKY }
        instance = this
        stopping = false
        val mic = micOk()
        try {
            startAsForeground(mic)
            begin(code, data, mic)
        } catch (e: Exception) {
            Toast.makeText(this, "تعذّر بدء تسجيل الشاشة", Toast.LENGTH_LONG).show()
            cleanup()
            finishService()
        }
        return START_NOT_STICKY
    }

    @Suppress("DEPRECATION")
    private fun startAsForeground(mic: Boolean) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(CH, "تسجيل الشاشة", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val stopPi = PendingIntent.getService(
            this, 1,
            Intent(this, ScreenRecordService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CH) else Notification.Builder(this)
        b.setSmallIcon(android.R.drawable.presence_video_online)
            .setContentTitle("🔴 جاري تسجيل الشاشة")
            .setContentText(if (mic) "مع صوت المايك — اضغط إيقاف للحفظ بالمعرض" else "اضغط إيقاف للحفظ بالمعرض")
            .setOngoing(true)
            .addAction(android.R.drawable.ic_media_pause, "⏹ إيقاف", stopPi)
        val n = b.build()
        if (Build.VERSION.SDK_INT >= 29) {
            var t = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            if (mic && Build.VERSION.SDK_INT >= 30) t = t or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            startForeground(NID, n, t)
        } else {
            startForeground(NID, n)
        }
    }

    @Suppress("DEPRECATION")
    private fun begin(code: Int, data: Intent, mic: Boolean) {
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val proj = mpm.getMediaProjection(code, data) ?: throw IllegalStateException("no projection")
        projection = proj
        proj.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { main.post { stopRecording() } }
        }, main)

        val dm = resources.displayMetrics
        var w = dm.widthPixels
        var h = dm.heightPixels
        val sc = minOf(1f, 1920f / maxOf(w, h))
        w = (w * sc).toInt() and 1.inv()
        h = (h * sc).toInt() and 1.inv()

        val f = File(cacheDir, "rec_${System.currentTimeMillis()}.mp4")
        tmp = f
        val rec = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else MediaRecorder()
        if (mic) rec.setAudioSource(MediaRecorder.AudioSource.MIC)
        rec.setVideoSource(MediaRecorder.VideoSource.SURFACE)
        rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        rec.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
        if (mic) {
            rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            rec.setAudioEncodingBitRate(128000)
            rec.setAudioSamplingRate(44100)
        }
        rec.setVideoSize(w, h)
        rec.setVideoFrameRate(30)
        rec.setVideoEncodingBitRate(8_000_000)
        rec.setOutputFile(f.path)
        rec.prepare()
        recorder = rec
        vd = proj.createVirtualDisplay(
            "kb_rec", w, h, dm.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, rec.surface, null, null
        )
        rec.start()
        running = true
        onChange?.invoke()
        Toast.makeText(this, "🔴 بدأ تسجيل الشاشة", Toast.LENGTH_SHORT).show()
    }

    private fun cleanup() {
        try { recorder?.reset() } catch (e: Exception) { }
        try { recorder?.release() } catch (e: Exception) { }
        recorder = null
        try { vd?.release() } catch (e: Exception) { }
        vd = null
        try { projection?.stop() } catch (e: Exception) { }
        projection = null
        running = false
        onChange?.invoke()
    }

    @Suppress("DEPRECATION")
    fun stopRecording() {
        if (stopping) return
        stopping = true
        var ok = false
        try { recorder?.stop(); ok = true } catch (e: RuntimeException) { }
        cleanup()
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE)
        else stopForeground(true)
        val f = tmp
        tmp = null
        Thread {
            val where = if (ok && f != null && f.length() > 0) publish(f) else null
            try { f?.delete() } catch (e: Exception) { }
            main.post {
                Toast.makeText(
                    this,
                    if (where != null) "✔ انحفظ التسجيل: $where" else "ما انحفظ التسجيل (يمكن كان قصير جداً)",
                    Toast.LENGTH_LONG
                ).show()
                finishService()
            }
        }.start()
    }

    private fun finishService() {
        instance = null
        stopSelf()
    }

    private fun publish(f: File): String? {
        val name = "REC_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".mp4"
        return try {
            if (Build.VERSION.SDK_INT >= 29) {
                val cv = ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, name)
                    put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                    put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/MyKeyboard")
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                }
                val u = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cv) ?: return null
                val ok = contentResolver.openOutputStream(u)?.use { o ->
                    f.inputStream().use { it.copyTo(o) }
                    true
                } ?: false
                if (!ok) return null
                cv.clear()
                cv.put(MediaStore.Video.Media.IS_PENDING, 0)
                contentResolver.update(u, cv, null, null)
                "Movies/MyKeyboard"
            } else {
                val dir = getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: return null
                dir.mkdirs()
                f.copyTo(File(dir, name), true)
                dir.path
            }
        } catch (e: Exception) {
            null
        }
    }

    override fun onDestroy() {
        if (running) { try { recorder?.stop() } catch (e: Exception) { }; cleanup() }
        instance = null
        super.onDestroy()
    }
}
