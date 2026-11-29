package com.safecopy.app

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

enum class Mode(val label: String) {
    WHATSAPP("واتساب (قديم)"),
    WHATSAPP_MESSAGES("رسائل واتساب"),
    WHATSAPP_VOICES("فويسات واتساب"),
    PHOTOS("الصور"),
    VIDEOS("الفيديوهات"),
    ALL("كل الملفات")
}

enum class Phase { IDLE, SCANNING, COPYING, PAUSED, WAITING_USB, FINISHED, CANCELLED, ERROR }

data class Progress(
    val phase: Phase = Phase.IDLE,
    val total: Int = 0,
    val done: Int = 0,
    val failed: Int = 0,
    val skipped: Int = 0,
    val bytesTotal: Long = 0L,
    val bytesDone: Long = 0L,
    val speedBps: Long = 0L,
    val currentName: String = "",
    val message: String = "",
    val report: String = ""
)

data class CopyJob(
    val mode: Mode,
    val destTree: Uri,
    val sourceTree: Uri?,
    val verifyHash: Boolean,
    val minBattery: Int,
    val resumeRun: String?,
    val useMtp: Boolean = false
)

/** حالة مشتركة بين الشاشة والخدمة (عملية نسخ واحدة فقط في كل مرة). */
object Controller {
    private val main = Handler(Looper.getMainLooper())
    val running = AtomicBoolean(false)
    @Volatile var paused = false
    @Volatile var cancelled = false
    @Volatile var progress = Progress()
    @Volatile var sink: ((Progress) -> Unit)? = null
    @Volatile var listener: ((Progress) -> Unit)? = null

    fun publish(p: Progress) {
        progress = p
        sink?.invoke(p)
        main.post { listener?.invoke(p) }
    }
}

object Prefs {
    private fun sp(c: Context) = c.getSharedPreferences("safecopy", Context.MODE_PRIVATE)

    fun get(c: Context, k: String): String? = sp(c).getString(k, null)

    fun getBool(c: Context, k: String): Boolean = sp(c).getBoolean(k, false)

    fun set(c: Context, k: String, v: String?) {
        sp(c).edit().putString(k, v).apply()
    }

    /** نحفظ مجلد التشغيل الحالي لإمكانية الاستكمال بعد الانقطاع أو إعادة تشغيل الهاتف. */
    fun savePending(c: Context, job: CopyJob, run: String) {
        sp(c).edit()
            .putString("pendRun", run)
            .putString("pendMode", job.mode.name)
            .putString("pendDest", job.destTree.toString())
            .putString("pendSrc", job.sourceTree?.toString())
            .putBoolean("pendMtp", job.useMtp)
            .apply()
    }

    fun clearPending(c: Context) {
        sp(c).edit().remove("pendRun").remove("pendMode").remove("pendDest").remove("pendSrc").remove("pendMtp").apply()
    }
}

fun fmt(b: Long): String = when {
    b >= (1L shl 30) -> String.format(Locale.US, "%.2f GB", b / 1073741824.0)
    b >= (1L shl 20) -> String.format(Locale.US, "%.1f MB", b / 1048576.0)
    else -> (b / 1024).toString() + " KB"
}
