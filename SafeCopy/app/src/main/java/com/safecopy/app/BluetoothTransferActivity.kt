package com.safecopy.app

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.util.UUID
import kotlin.concurrent.thread

/**
 * نقل ملفات SAFE COPY بين هاتفين مقترنين عبر Bluetooth Classic RFCOMM.
 * المرسل يقرأ المصدر فقط. المستقبل ينشئ ملفات جديدة داخل المجلد الذي يختاره المستخدم.
 */
class BluetoothTransferActivity : AppCompatActivity() {
    companion object {
        private const val APP_NAME = "SAFE_COPY_TRANSFER"
        private val SERVICE_UUID: UUID = UUID.fromString("d3b8a5a0-8f5d-4e91-9c21-7a5b8c4d2e10")
        private const val MAGIC = 0x53434631 // SCF1
        private const val REQ_BT = 710
        private const val MAX_FILES = 20000
        private const val MAX_NAME = 4096
    }

    private var adapter: BluetoothAdapter? = null
    private var receiveTree: Uri? = null
    private lateinit var status: TextView
    private lateinit var receiveButton: Button
    private lateinit var sendButton: Button
    @Volatile private var server: BluetoothServerSocket? = null
    @Volatile private var activeSocket: BluetoothSocket? = null
    @Volatile private var receiving = false

    private val pickFolder = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data
        if (result.resultCode == RESULT_OK && uri != null) {
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            } catch (_: Exception) {}
            val doc = DocumentFile.fromTreeUri(this, uri)
            if (doc == null || !doc.canWrite()) {
                toast("المجلد المختار لا يسمح بالكتابة")
            } else {
                receiveTree = uri
                startReceiver()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        adapter = (getSystemService(BluetoothManager::class.java))?.adapter
        buildScreen()
        if (adapter == null) {
            status.text = "هذا الهاتف لا يدعم Bluetooth"
            receiveButton.isEnabled = false
            sendButton.isEnabled = false
        }
    }

    private fun buildScreen() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 36, 36, 36)
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        val title = TextView(this).apply {
            text = "SAFE COPY • النقل بالبلوتوث"
            textSize = 23f
            setTypeface(null, android.graphics.Typeface.BOLD)
        }
        status = TextView(this).apply {
            text = "اقرن الهاتفين أولاً من إعدادات Bluetooth في أندرويد. افتح الاستقبال على هاتف، ثم الإرسال على الآخر."
            textSize = 15f
            setPadding(0, 28, 0, 28)
        }
        receiveButton = Button(this).apply {
            text = "استقبال ملفات من هاتف آخر"
            setOnClickListener { requestBluetoothPermission { chooseReceiveFolder() } }
        }
        sendButton = Button(this).apply {
            text = "إرسال ملفات إلى هاتف آخر"
            setOnClickListener { requestBluetoothPermission { chooseModeAndDevice() } }
        }
        val note = TextView(this).apply {
            text = "مهم: يجب تثبيت SAFE COPY على الهاتفين وإقرانهما مسبقاً. النقل يتم عبر Bluetooth Classic، وقد يكون بطيئاً للملفات الكبيرة. لا يتم حذف الملفات الأصلية."
            textSize = 13f
            setPadding(0, 24, 0, 0)
        }
        layout.addView(title)
        layout.addView(status)
        layout.addView(receiveButton)
        layout.addView(sendButton)
        layout.addView(note)
        setContentView(layout)
    }

    private fun requestBluetoothPermission(next: () -> Unit) {
        if (Build.VERSION.SDK_INT >= 31 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.BLUETOOTH_CONNECT), REQ_BT)
        } else {
            if (adapter?.isEnabled != true) {
                startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            } else next()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_BT && grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            if (adapter?.isEnabled != true) startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            else status.text = "تم منح صلاحية البلوتوث. اضغط إرسال أو استقبال مرة أخرى."
        } else if (requestCode == REQ_BT) {
            toast("يلزم السماح بصلاحية البلوتوث لاكتشاف الأجهزة المقترنة والاتصال بها")
        }
    }

    private fun chooseReceiveFolder() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
        )
        pickFolder.launch(i)
    }

    private fun startReceiver() {
        if (receiving) return
        val tree = receiveTree ?: return
        receiving = true
        receiveButton.isEnabled = false
        status.text = "جاهز للاستقبال. اترك هذه الشاشة مفتوحة، ثم ابدأ الإرسال من الهاتف الآخر."
        thread(name = "SafeCopy-BT-Receiver") {
            try {
                val s = adapter!!.listenUsingRfcommWithServiceRecord(APP_NAME, SERVICE_UUID)
                server = s
                val socket = s.accept()
                activeSocket = socket
                s.close()
                receiveStream(socket, tree)
                runOnUiThread { status.text = "اكتمل استقبال الملفات بنجاح." }
            } catch (e: Exception) {
                runOnUiThread { status.text = "تعذر الاستقبال: ${e.message ?: "خطأ اتصال"}" }
            } finally {
                try { activeSocket?.close() } catch (_: Exception) {}
                try { server?.close() } catch (_: Exception) {}
                activeSocket = null
                server = null
                receiving = false
                runOnUiThread { receiveButton.isEnabled = true }
            }
        }
    }

    private fun receiveStream(socket: BluetoothSocket, tree: Uri) {
        val root = DocumentFile.fromTreeUri(this, tree) ?: throw IOException("مجلد الاستقبال غير متاح")
        if (!root.canWrite()) throw IOException("لا توجد صلاحية كتابة في مجلد الاستقبال")
        val input = DataInputStream(BufferedInputStream(socket.inputStream))
        if (input.readInt() != MAGIC) throw IOException("بيانات مرسلة غير معروفة")
        val count = input.readInt()
        if (count < 0 || count > MAX_FILES) throw IOException("عدد ملفات غير صالح")
        var completed = 0
        for (index in 0 until count) {
            val rel = input.readUTF()
            val size = input.readLong()
            if (rel.length > MAX_NAME || size < 0) throw IOException("بيانات ملف غير صالحة")
            val target = createSafeTarget(root, rel)
            val tempName = target.name + ".safecopy-part"
            val parent = target.parentFile ?: root
            val temp = parent.createFile("application/octet-stream", uniqueName(parent, tempName))
                ?: throw IOException("تعذر إنشاء ملف الاستقبال")
            var received = 0L
            try {
                val out = contentResolver.openOutputStream(temp.uri, "w") ?: throw IOException("تعذر فتح ملف الوجهة")
                out.use { os ->
                    val buffer = ByteArray(64 * 1024)
                    while (received < size) {
                        val n = input.read(buffer, 0, minOf(buffer.size.toLong(), size - received).toInt())
                        if (n < 0) throw IOException("انقطع الاتصال أثناء استقبال ${target.name}")
                        os.write(buffer, 0, n)
                        received += n
                    }
                    os.flush()
                }
                if (temp.length() != size) throw IOException("حجم النسخة غير مطابق: ${target.name}")
                val finalName = uniqueName(parent, target.name)
                if (!temp.renameTo(finalName)) throw IOException("تعذرت تسمية الملف المستلم")
                completed++
                runOnUiThread { status.text = "استقبال $completed من $count • ${target.name}" }
            } catch (e: Exception) {
                try { temp.delete() } catch (_: Exception) {}
                throw e
            }
        }
        val ack = DataOutputStream(BufferedOutputStream(socket.outputStream))
        ack.writeInt(completed)
        ack.flush()
    }

    private data class Target(val parentFile: DocumentFile?, val name: String)

    private fun createSafeTarget(root: DocumentFile, relative: String): Target {
        val parts = relative.replace('\\', '/').split('/').filter { it.isNotBlank() && it != "." && it != ".." }
        if (parts.isEmpty()) throw IOException("اسم ملف غير صالح")
        var dir = root
        for (part in parts.dropLast(1)) {
            val safe = cleanName(part)
            dir = dir.findFile(safe)?.takeIf { it.isDirectory } ?: dir.createDirectory(safe)
                ?: throw IOException("تعذر إنشاء مجلد")
        }
        return Target(dir, cleanName(parts.last()))
    }

    private fun cleanName(value: String): String {
        val clean = value.replace(Regex("[\\\\:*?\"<>|]"), "_").trim().trimEnd('.')
        return clean.ifBlank { "file" }.take(180)
    }

    private fun uniqueName(parent: DocumentFile, desired: String): String {
        var candidate = desired
        var i = 1
        while (parent.findFile(candidate) != null) {
            val dot = desired.lastIndexOf('.')
            candidate = if (dot > 0) desired.substring(0, dot) + " ($i)" + desired.substring(dot) else "$desired ($i)"
            i++
        }
        return candidate
    }

    private fun chooseModeAndDevice() {
        val modes = arrayOf("رسائل واتساب (TXT)", "فويسات واتساب", "الصور", "الفيديوهات", "كل الملفات")
        val values = arrayOf(Mode.WHATSAPP_MESSAGES, Mode.WHATSAPP_VOICES, Mode.PHOTOS, Mode.VIDEOS, Mode.ALL)
        AlertDialog.Builder(this)
            .setTitle("اختر ما تريد إرساله")
            .setItems(modes) { _, which -> choosePairedDevice(values[which]) }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun choosePairedDevice(mode: Mode) {
        try {
            val devices = adapter?.bondedDevices?.toList().orEmpty()
            if (devices.isEmpty()) {
                toast("لا توجد أجهزة مقترنة. افتح إعدادات البلوتوث واقرن الهاتفين أولاً.")
                return
            }
            val labels = devices.map { d -> (d.name ?: "جهاز بدون اسم") + " • " + d.address }
            AlertDialog.Builder(this)
                .setTitle("اختر الهاتف المستقبل")
                .setItems(labels.toTypedArray()) { _, which -> sendTo(devices[which], mode) }
                .setNegativeButton("إلغاء", null)
                .show()
        } catch (e: SecurityException) {
            toast("صلاحية البلوتوث غير متاحة. امنح الإذن ثم أعد المحاولة.")
        }
    }

    private fun sendTo(device: BluetoothDevice, mode: Mode) {
        sendButton.isEnabled = false
        status.text = "جاري فحص الملفات…"
        thread(name = "SafeCopy-BT-Sender") {
            try {
                if (Build.VERSION.SDK_INT >= 30 && !android.os.Environment.isExternalStorageManager()) {
                    runOnUiThread {
                        status.text = "امنح SAFE COPY صلاحية الوصول للملفات من إعدادات أندرويد، ثم أعد الإرسال."
                        try {
                            startActivity(Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                Uri.parse("package:$packageName")))
                        } catch (_: Exception) {
                            startActivity(Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                        }
                    }
                    return@thread
                }
                val source = Prefs.get(this, "src")?.let { Uri.parse(it) }
                val scan = Scanner.scan(this, mode, source)
                if (scan.files.isEmpty()) throw IOException("لم يتم العثور على ملفات في هذا النوع")
                runOnUiThread { status.text = "تم العثور على ${scan.files.size} ملف. جاري الاتصال…" }
                val socket = device.createRfcommSocketToServiceRecord(SERVICE_UUID)
                activeSocket = socket
                socket.connect()
                val output = DataOutputStream(BufferedOutputStream(socket.outputStream))
                output.writeInt(MAGIC)
                output.writeInt(scan.files.size)
                val buffer = ByteArray(64 * 1024)
                var sent = 0
                for (file in scan.files) {
                    output.writeUTF(file.rel.take(4000))
                    output.writeLong(file.size)
                    file.open().use { input ->
                        var remaining = file.size
                        while (remaining > 0) {
                            val n = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                            if (n < 0) throw IOException("تعذرت قراءة الملف: ${file.rel}")
                            output.write(buffer, 0, n)
                            remaining -= n
                        }
                    }
                    sent++
                    output.flush()
                    val current = sent
                    runOnUiThread { status.text = "تم إرسال $current من ${scan.files.size} • ${file.rel}" }
                }
                output.flush()
                val ack = DataInputStream(BufferedInputStream(socket.inputStream)).readInt()
                if (ack != scan.files.size) throw IOException("استقبل الهاتف الآخر $ack من ${scan.files.size} ملف")
                socket.close()
                runOnUiThread { status.text = "اكتمل إرسال ${scan.files.size} ملفاً وتأكد الهاتف الآخر من الاستقبال. الملفات الأصلية لم تتغير." }
            } catch (e: Exception) {
                runOnUiThread { status.text = "فشل النقل: ${e.message ?: "خطأ غير معروف"}" }
            } finally {
                try { activeSocket?.close() } catch (_: Exception) {}
                activeSocket = null
                runOnUiThread { sendButton.isEnabled = true }
            }
        }
    }

    override fun onDestroy() {
        try { server?.close() } catch (_: Exception) {}
        try { activeSocket?.close() } catch (_: Exception) {}
        super.onDestroy()
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()
}
