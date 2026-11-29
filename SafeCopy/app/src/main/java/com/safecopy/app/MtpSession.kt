package com.safecopy.app

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.mtp.MtpConstants
import android.mtp.MtpDevice
import android.mtp.MtpObjectInfo
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.content.ContextCompat
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * هاتف آخر موصول بالكبل في وضع «نقل الملفات» (MTP).
 * هذا الهاتف هو الـ Host ويقرأ فقط: لا نستدعي أبداً deleteObject أو sendObject أو أي كتابة على الهاتف الآخر.
 */
object MtpSession {
    private const val ACTION = "com.safecopy.app.USB_PERMISSION"

    @Volatile
    var device: MtpDevice? = null
        private set

    @Volatile
    var label: String = ""
        private set

    fun isOpen(): Boolean = device != null

    fun close() {
        try {
            device?.close()
        } catch (e: Exception) {
        }
        device = null
        label = ""
    }

    fun connect(ctx: Context, cb: (Boolean, String) -> Unit) {
        close()
        val app = ctx.applicationContext
        val um = app.getSystemService(Context.USB_SERVICE) as UsbManager
        val cands = um.deviceList.values.filter { hasMtpLikeInterface(it) }
        if (cands.isEmpty()) {
            cb(false, "لم أجد هاتفاً موصولاً. تأكد من الكبل (أو محول OTG)، ومن اختيار «نقل الملفات» على الهاتف الآخر وفتح قفل شاشته.")
            return
        }
        tryNext(app, um, cands, 0, cb)
    }

    private fun hasMtpLikeInterface(d: UsbDevice): Boolean {
        for (i in 0 until d.interfaceCount) {
            val c = d.getInterface(i).interfaceClass
            if (c == UsbConstants.USB_CLASS_STILL_IMAGE || c == UsbConstants.USB_CLASS_VENDOR_SPEC) return true
        }
        return false
    }

    private fun tryNext(app: Context, um: UsbManager, list: List<UsbDevice>, i: Int, cb: (Boolean, String) -> Unit) {
        if (i >= list.size) {
            cb(false, "الجهاز الموصول لا يعمل بوضع نقل الملفات. على الهاتف الآخر افتح إشعار USB واختر «نقل الملفات» ثم أعد البحث.")
            return
        }
        val d = list[i]
        val next = { tryNext(app, um, list, i + 1, cb) }

        if (um.hasPermission(d)) {
            if (open(um, d)) cb(true, label) else next()
            return
        }

        val rx = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                try {
                    app.unregisterReceiver(this)
                } catch (e: Exception) {
                }
                val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                if (granted && open(um, d)) cb(true, label) else next()
            }
        }
        ContextCompat.registerReceiver(app, rx, IntentFilter(ACTION), ContextCompat.RECEIVER_NOT_EXPORTED)
        val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        val pi = PendingIntent.getBroadcast(app, 0, Intent(ACTION).setPackage(app.packageName), flags)
        um.requestPermission(d, pi)
    }

    private fun open(um: UsbManager, d: UsbDevice): Boolean {
        val conn = um.openDevice(d) ?: return false
        val m = MtpDevice(d)
        if (!m.open(conn)) {
            conn.close()
            return false
        }
        device = m
        label = d.productName ?: d.deviceName
        return true
    }
}

/** ملف على الهاتف الآخر. القراءة فقط عبر pipe بدون تحميل الملف كله في الذاكرة. */
class MtpSrc(
    private val dev: MtpDevice,
    private val handle: Int,
    override val rel: String,
    override val size: Long
) : SrcFile {

    override fun open(): InputStream {
        val pipe = ParcelFileDescriptor.createPipe()
        val readSide = pipe[0]
        val writeSide = pipe[1]
        val ok = AtomicBoolean(true)
        val t = Thread {
            try {
                ok.set(dev.importFile(handle, writeSide))
            } catch (e: Exception) {
                ok.set(false)
            } finally {
                try {
                    writeSide.close()
                } catch (e: Exception) {
                }
            }
        }
        t.start()
        return MtpStream(ParcelFileDescriptor.AutoCloseInputStream(readSide), t, ok)
    }
}

private class MtpStream(
    private val ins: InputStream,
    private val t: Thread,
    private val ok: AtomicBoolean
) : InputStream() {

    private fun end() {
        t.join()
        if (!ok.get()) throw IOException("فشل قراءة الملف من الهاتف الآخر عبر الكبل")
    }

    override fun read(): Int {
        val b = ins.read()
        if (b < 0) end()
        return b
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        val n = ins.read(b, off, len)
        if (n < 0) end()
        return n
    }

    override fun close() {
        try {
            ins.close()
        } finally {
            t.join(15000)
        }
    }
}

object MtpScanner {
    fun scan(mode: Mode): ScanResult {
        val dev = MtpSession.device ?: throw IOException("الهاتف الآخر غير متصل")
        val out = ArrayList<SrcFile>()
        val bad = ArrayList<String>()
        val ids = dev.storageIds ?: IntArray(0)
        for (sid in ids) {
            val desc = dev.getStorageInfo(sid)?.description
            val label = (if (desc.isNullOrBlank()) "Storage$sid" else desc).replace('/', '_')
            walk(dev, sid, -1, label, mode, out, bad, 0)
        }
        return ScanResult(out, bad)
    }

    private fun sizeOf(i: MtpObjectInfo): Long =
        if (Build.VERSION.SDK_INT >= 28) i.compressedSizeLong else (i.compressedSize.toLong() and 0xFFFFFFFFL)

    private fun walk(dev: MtpDevice, sid: Int, parent: Int, rel: String, mode: Mode, out: MutableList<SrcFile>, bad: MutableList<String>, depth: Int) {
        if (depth > 40) return
        if (Controller.cancelled) throw CancelException()
        var handles = dev.getObjectHandles(sid, 0, parent)
        if (handles == null && parent == -1) handles = dev.getObjectHandles(sid, 0, 0)
        if (handles == null) {
            bad.add(rel)
            return
        }
        for (h in handles) {
            val info = dev.getObjectInfo(h) ?: continue
            val nm = info.name ?: continue
            val r = rel + "/" + nm
            if (info.format == MtpConstants.FORMAT_ASSOCIATION) {
                if (!Scanner.skipDir(r.substringAfter('/'), nm)) walk(dev, sid, h, r, mode, out, bad, depth + 1)
            } else if (Scanner.accept(mode, r, nm)) {
                val sz = sizeOf(info)
                if (sz >= 0xFFFFFFFFL) bad.add("ملف أكبر من 4GB غير مدعوم عبر MTP: $r") else out.add(MtpSrc(dev, h, r, sz))
            }
        }
    }
}
