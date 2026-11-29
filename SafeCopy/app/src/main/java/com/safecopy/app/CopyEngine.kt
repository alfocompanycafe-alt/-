package com.safecopy.app

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import java.io.IOException
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class CancelException : RuntimeException()
class SourceException(cause: Throwable) : Exception(cause)

/**
 * محرك النسخ: Read Only – Copy Only.
 * - المصدر يُفتح للقراءة فقط (FileInputStream / openInputStream).
 * - الكتابة فقط على الفلاشة، في ملف مؤقت .part ثم إعادة تسمية بعد التحقق.
 * - لا يوجد في الكود أي حذف أو نقل أو تعديل لملفات المصدر.
 */
class CopyEngine(
    private val ctx: Context,
    private val job: CopyJob,
    private val alert: (String) -> Unit
) {
    private val fatLimit = 4L * 1024 * 1024 * 1024 - 1

    private var total = 0
    private var done = 0
    private var failed = 0
    private var skipped = 0
    private var bytesTotal = 0L
    private var bytesDone = 0L
    private var speed = 0L
    private var current = ""
    private var lastEmit = 0L
    private var spdT = 0L
    private var spdB = 0L
    private var lastCheck = 0L
    private var hold: String? = null
    private var hot = false
    private var unreadable: List<String> = emptyList()
    private val failures = ArrayList<String>()
    private var dest: Dest? = null
    private var runName = ""

    fun run() {
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
        val wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "safecopy:copy")
        wl.acquire(6L * 60 * 60 * 1000)
        val started = System.currentTimeMillis()
        try {
            execute(started)
        } catch (e: CancelException) {
            finish(Phase.CANCELLED, "تم إلغاء النسخ. الملفات الأصلية سليمة ولم يتم المساس بها.", started)
        } catch (e: Exception) {
            finish(Phase.ERROR, "حدث خطأ غير متوقع: " + (e.message ?: e.javaClass.simpleName) + ". الملفات الأصلية سليمة.", started)
        } finally {
            if (wl.isHeld) wl.release()
        }
    }

    private fun execute(started: Long) {
        emit(Phase.SCANNING, "جاري فحص الملفات…", true)
        if (job.useMtp) emit(Phase.SCANNING, "جاري فحص ملفات الهاتف الآخر عبر الكبل (قد يستغرق عدة دقائق)…", true)
        val scan = if (job.useMtp) MtpScanner.scan(job.mode) else Scanner.scan(ctx, job.mode, job.sourceTree)
        unreadable = scan.unreadable
        val files = scan.files
        if (Controller.cancelled) throw CancelException()
        if (files.isEmpty()) {
            finish(Phase.FINISHED, "لا توجد ملفات مطابقة لهذا النوع في المصدر.", started)
            return
        }

        runName = job.resumeRun ?: ("SafeCopy_" + SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date()))
        if (!connectDest()) {
            finish(Phase.ERROR, "تعذر الكتابة على وجهة النسخ. اختر الفلاشة/المجلد من جديد. لم يتم المساس بالهاتف.", started)
            return
        }
        Prefs.savePending(ctx, job, runName)

        emit(Phase.SCANNING, "جاري مقارنة الملفات الموجودة على الفلاشة…", true)
        val todo = ArrayList<SrcFile>()
        for (f in files) {
            if (Controller.cancelled) throw CancelException()
            if (need().hasSame(f.rel, f.size)) skipped++ else todo.add(f)
        }
        total = todo.size
        bytesTotal = todo.sumOf { it.size }

        val free = freeBytes()
        if (free != null && free < bytesTotal + (16L shl 20)) {
            finish(Phase.ERROR, "المساحة على الفلاشة لا تكفي. المطلوب " + fmt(bytesTotal) + " والمتاح " + fmt(free) + ". لم يبدأ النسخ.", started)
            return
        }

        spdT = System.currentTimeMillis()
        emit(Phase.COPYING, "", true)

        var fatal: String? = null
        for (f in todo) {
            gate()
            current = f.rel
            var attempts = 0
            while (true) {
                attempts++
                val startBytes = bytesDone
                try {
                    copyOne(f)
                    done++
                    break
                } catch (e: CancelException) {
                    throw e
                } catch (e: SourceException) {
                    bytesDone = startBytes
                    fail(f, "تعذر قراءة الملف الأصلي: " + (e.cause?.message ?: ""))
                    break
                } catch (e: Exception) {
                    bytesDone = startBytes
                    if (!destAlive() && attempts < 5) {
                        waitForUsb()
                        continue
                    }
                    if (isNoSpace(e)) {
                        fatal = "امتلأت الفلاشة أثناء النسخ. تم الإيقاف والملفات الأصلية سليمة. فرّغ مساحة ثم استخدم «استكمال العملية السابقة»."
                        break
                    }
                    val big = if (f.size >= fatLimit) " (الملف أكبر من حد FAT32 وهو 4GB)" else ""
                    fail(f, "فشل النسخ: " + (e.message ?: e.javaClass.simpleName) + big)
                    break
                }
            }
            if (fatal != null) break
        }

        var msg = fatal ?: if (failed > 0) {
            "اكتمل النسخ مع فشل $failed ملف. راجع التقرير. الملفات الأصلية سليمة."
        } else {
            "تم النسخ بنجاح ✅ والملفات الأصلية لم تتغير."
        }
        if (unreadable.isNotEmpty()) msg += " (تعذر الوصول إلى " + unreadable.size + " عنصر، التفاصيل في التقرير)"
        finish(if (fatal != null) Phase.ERROR else Phase.FINISHED, msg, started)
    }

    // ---------------------------------------------------------------- copy

    private fun copyOne(f: SrcFile) {
        val d = need()
        val slot = d.slot(f.rel) ?: throw IOException("تعذر إنشاء المجلد على الفلاشة")
        val partName = slot.finalName + ".part"
        val existing = slot.dir.names[partName]
        val part = existing
            ?: slot.dir.doc.createFile("application/octet-stream", partName)?.also { slot.dir.names[partName] = it }
            ?: throw IOException("تعذر إنشاء الملف على الفلاشة")

        val md = if (job.verifyHash) MessageDigest.getInstance("SHA-256") else null
        var copied = 0L

        val input = try {
            f.open()
        } catch (e: Exception) {
            throw SourceException(e)
        }
        input.use { ins ->
            val out = ctx.contentResolver.openOutputStream(part.uri, "wt")
                ?: throw IOException("تعذر فتح ملف الوجهة للكتابة")
            out.use { os ->
                val buf = ByteArray(1 shl 20)
                while (true) {
                    gate()
                    val n = try {
                        ins.read(buf)
                    } catch (e: IOException) {
                        throw SourceException(e)
                    }
                    if (n < 0) break
                    os.write(buf, 0, n)
                    md?.update(buf, 0, n)
                    copied += n
                    bytesDone += n
                    emit()
                }
                os.flush()
            }
        }

        if (copied != f.size) {
            throw SourceException(IOException("تغيّر حجم الملف أثناء النسخ (المتوقع " + f.size + " والمنسوخ " + copied + ")"))
        }
        if (part.length() != copied) throw IOException("حجم النسخة على الفلاشة لا يطابق الأصل")

        if (md != null) {
            val srcHash = md.digest()
            val back = MessageDigest.getInstance("SHA-256")
            val s = ctx.contentResolver.openInputStream(part.uri) ?: throw IOException("تعذر قراءة النسخة للتحقق")
            s.use { st ->
                val b = ByteArray(1 shl 20)
                while (true) {
                    gate()
                    val n = st.read(b)
                    if (n < 0) break
                    back.update(b, 0, n)
                }
            }
            if (!srcHash.contentEquals(back.digest())) throw IOException("فشل تحقق SHA-256: النسخة غير مطابقة للأصل")
        }

        // لا يُعتبر الملف منسوخاً إلا بعد التحقق ثم إعادة تسمية الملف المؤقت (على الفلاشة فقط)
        if (!part.renameTo(slot.finalName)) throw IOException("فشلت إعادة تسمية الملف المؤقت على الفلاشة")
        slot.dir.names.remove(partName)
        slot.dir.names[slot.finalName] = part
    }

    private fun fail(f: SrcFile, why: String) {
        failed++
        failures.add(f.rel + " — " + why)
    }

    private fun isNoSpace(e: Exception): Boolean {
        val m = (e.message ?: "") + " " + (e.cause?.message ?: "")
        return m.contains("ENOSPC") || m.contains("No space", ignoreCase = true) || m.contains("space left", ignoreCase = true)
    }

    // ------------------------------------------------------- safety gating

    /** إيقاف مؤقت / بطارية / حرارة / إلغاء: يُستدعى بين كل جزء وآخر. */
    private fun gate() {
        while (true) {
            if (Controller.cancelled) throw CancelException()
            val now = System.currentTimeMillis()
            if (!Controller.paused && hold == null && now - lastCheck < 2000) return
            lastCheck = now
            hold = if (Controller.paused) "متوقف مؤقتاً بطلبك" else unsafeReason()
            val h = hold
            if (h == null) {
                emit(Phase.COPYING, "", true)
                return
            }
            emit(Phase.PAUSED, h, true)
            Thread.sleep(1000)
        }
    }

    private fun unsafeReason(): String? {
        val i = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
        val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val pct = if (level >= 0 && scale > 0) level * 100 / scale else 100
        val plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        val temp = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10.0

        if (temp >= 43.0) hot = true else if (temp < 40.0) hot = false
        if (hot) return "تم الإيقاف المؤقت: حرارة الجهاز مرتفعة ($temp°C). سيكمل تلقائياً عند التبريد."
        if (!plugged && pct <= job.minBattery) return "تم الإيقاف المؤقت: البطارية $pct% (الحد ${job.minBattery}%). وصّل الشاحن للاستكمال."
        return null
    }

    // ------------------------------------------------------------ USB / dest

    private fun need(): Dest = dest ?: throw IOException("الوجهة غير متاحة")

    private fun connectDest(): Boolean {
        val root = DocumentFile.fromTreeUri(ctx, job.destTree) ?: return false
        if (!root.exists() || !root.canWrite()) return false
        var run = root.findFile(runName)
        if (run == null) run = root.createDirectory(runName)
        if (run == null || !run.isDirectory) return false
        dest = Dest(run)
        return true
    }

    private fun destAlive(): Boolean =
        try {
            DocumentFile.fromTreeUri(ctx, job.destTree)?.exists() == true
        } catch (e: Exception) {
            false
        }

    private fun waitForUsb() {
        alert("الفلاشة انفصلت أو توقفت عن الاستجابة! أعد توصيلها وسيكمل التطبيق تلقائياً. الملفات الأصلية سليمة.")
        while (true) {
            if (Controller.cancelled) throw CancelException()
            emit(Phase.WAITING_USB, "الفلاشة غير متصلة… أعد توصيلها للاستكمال", true)
            Thread.sleep(2000)
            if (destAlive() && connectDest()) {
                emit(Phase.COPYING, "", true)
                return
            }
        }
    }

    private fun freeBytes(): Long? =
        try {
            val docId = DocumentsContract.getTreeDocumentId(job.destTree)
            val rootId = docId.substringBefore(':')
            val rootsUri = DocumentsContract.buildRootsUri(job.destTree.authority)
            val cols = arrayOf(DocumentsContract.Root.COLUMN_ROOT_ID, DocumentsContract.Root.COLUMN_AVAILABLE_BYTES)
            var r: Long? = null
            ctx.contentResolver.query(rootsUri, cols, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    if (c.getString(0) == rootId) {
                        r = c.getLong(1)
                        break
                    }
                }
            }
            r?.takeIf { it > 0 }
        } catch (e: Exception) {
            null
        }

    // ------------------------------------------------------------- reporting

    private fun emit(phase: Phase = Phase.COPYING, msg: String = "", force: Boolean = false, report: String = "") {
        val now = System.currentTimeMillis()
        if (!force && now - lastEmit < 300) return
        lastEmit = now
        if (now - spdT >= 1000) {
            speed = (bytesDone - spdB) * 1000 / (now - spdT)
            spdT = now
            spdB = bytesDone
        }
        Controller.publish(Progress(phase, total, done, failed, skipped, bytesTotal, bytesDone, speed, current, msg, report))
    }

    private fun finish(phase: Phase, msg: String, started: Long) {
        val report = buildReport(msg, started)
        try {
            dest?.writeReport(ctx, report)
        } catch (e: Exception) {
            // التقرير على الفلاشة اختياري؛ النسخة نفسها لا تتأثر
        }
        if (phase == Phase.FINISHED && failed == 0) Prefs.clearPending(ctx)
        emit(phase, msg, true, report)
    }

    private fun buildReport(msg: String, started: Long): String {
        val sb = StringBuilder()
        sb.append("تقرير SAFE COPY\n")
        sb.append("النتيجة: ").append(msg).append('\n')
        sb.append("نوع النسخ: ").append(job.mode.label).append('\n')
        sb.append("تم نسخه بنجاح: ").append(done).append('\n')
        sb.append("تم تخطيه (موجود مسبقاً بنفس الحجم): ").append(skipped).append('\n')
        sb.append("فشل: ").append(failed).append('\n')
        sb.append("حجم البيانات المنسوخة: ").append(fmt(bytesDone)).append('\n')
        sb.append("المدة: ").append((System.currentTimeMillis() - started) / 1000).append(" ثانية\n")
        sb.append("التحقق: حجم الملف").append(if (job.verifyHash) " + SHA-256" else "").append('\n')
        if (unreadable.isNotEmpty()) {
            sb.append("\nعناصر تعذر الوصول إليها أو غير مدعومة:\n")
            unreadable.take(100).forEach { sb.append("- ").append(it).append('\n') }
        }
        if (failures.isNotEmpty()) {
            sb.append("\nالملفات التي فشل نسخها:\n")
            failures.take(300).forEach { sb.append("- ").append(it).append('\n') }
            if (failures.size > 300) sb.append("… و").append(failures.size - 300).append(" أخرى\n")
        }
        return sb.toString()
    }
}
