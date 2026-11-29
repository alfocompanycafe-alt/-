package com.safecopy.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioGroup
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile

class MainActivity : AppCompatActivity() {

    private var destUri: Uri? = null
    private var srcUri: Uri? = null
    private val batteryValues = intArrayOf(10, 15, 20, 30)

    private lateinit var rgMode: RadioGroup
    private lateinit var rgSrc: RadioGroup
    private lateinit var llMtp: LinearLayout
    private lateinit var tvMtp: TextView
    private lateinit var tvSource: TextView
    private lateinit var tvDest: TextView
    private lateinit var tvStatus: TextView
    private lateinit var tvCount: TextView
    private lateinit var tvDetail: TextView
    private lateinit var tvReport: TextView
    private lateinit var pb: ProgressBar
    private lateinit var cbHash: CheckBox
    private lateinit var spBattery: Spinner
    private lateinit var btnStart: Button
    private lateinit var btnPause: Button
    private lateinit var btnCancel: Button
    private lateinit var btnResume: Button
    private lateinit var btnSource: Button
    private lateinit var btnSourceReset: Button
    private lateinit var btnMtp: Button

    private val pickDest = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val uri = r.data?.data
        if (r.resultCode == RESULT_OK && uri != null) {
            try {
                contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            } catch (e: Exception) {
                // بعض المزودين لا يدعمون الصلاحية الدائمة؛ سنطلب الاختيار مجدداً عند الحاجة
            }
            val doc = DocumentFile.fromTreeUri(this, uri)
            if (doc == null || !doc.canWrite()) {
                toast("لا يمكن الكتابة في هذا المكان. اختر مجلداً آخر.")
            } else {
                destUri = uri
                Prefs.set(this, "dest", uri.toString())
                refreshLabels()
            }
        }
    }

    private val pickSrc = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val uri = r.data?.data
        if (r.resultCode == RESULT_OK && uri != null) {
            try {
                // صلاحية قراءة فقط على المصدر
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (e: Exception) {
            }
            srcUri = uri
            Prefs.set(this, "src", uri.toString())
            refreshLabels()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        rgMode = findViewById(R.id.rgMode)
        rgSrc = findViewById(R.id.rgSrc)
        llMtp = findViewById(R.id.llMtp)
        tvMtp = findViewById(R.id.tvMtp)
        tvSource = findViewById(R.id.tvSource)
        tvDest = findViewById(R.id.tvDest)
        tvStatus = findViewById(R.id.tvStatus)
        tvCount = findViewById(R.id.tvCount)
        tvDetail = findViewById(R.id.tvDetail)
        tvReport = findViewById(R.id.tvReport)
        pb = findViewById(R.id.pb)
        cbHash = findViewById(R.id.cbHash)
        spBattery = findViewById(R.id.spBattery)
        btnStart = findViewById(R.id.btnStart)
        btnPause = findViewById(R.id.btnPause)
        btnCancel = findViewById(R.id.btnCancel)
        btnResume = findViewById(R.id.btnResume)
        btnSource = findViewById(R.id.btnSource)
        btnSourceReset = findViewById(R.id.btnSourceReset)
        btnMtp = findViewById(R.id.btnMtp)

        spBattery.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item, batteryValues.map { it.toString() + "%" }
        )
        spBattery.setSelection(1)

        destUri = Prefs.get(this, "dest")?.let { Uri.parse(it) }
        srcUri = Prefs.get(this, "src")?.let { Uri.parse(it) }
        refreshLabels()

        findViewById<Button>(R.id.btnDest).setOnClickListener { pickDest.launch(treeIntent(true)) }
        findViewById<Button>(R.id.btnBluetooth).setOnClickListener {
            startActivity(Intent(this, BluetoothTransferActivity::class.java))
        }
        btnSource.setOnClickListener { pickSrc.launch(treeIntent(false)) }
        btnSourceReset.setOnClickListener {
            srcUri = null
            Prefs.set(this, "src", null)
            refreshLabels()
        }
        rgSrc.setOnCheckedChangeListener { _, _ -> refreshLabels() }
        btnMtp.setOnClickListener {
            tvMtp.text = "جاري البحث…"
            MtpSession.connect(this) { ok, msg ->
                tvMtp.text = if (ok) "✅ متصل: $msg" else msg
            }
        }
        btnStart.setOnClickListener { startJob(false) }
        btnResume.setOnClickListener { startJob(true) }
        btnPause.setOnClickListener {
            Controller.paused = !Controller.paused
            render(Controller.progress)
        }
        btnCancel.setOnClickListener {
            AlertDialog.Builder(this)
                .setMessage("إلغاء النسخ؟ لن يتم المساس بالملفات الأصلية، ويمكنك الاستكمال لاحقاً.")
                .setPositiveButton("إلغاء النسخ") { _, _ -> Controller.cancelled = true }
                .setNegativeButton("متابعة", null)
                .show()
        }

        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
        }
    }

    override fun onStart() {
        super.onStart()
        Controller.listener = { p -> render(p) }
        render(Controller.progress)
    }

    override fun onStop() {
        Controller.listener = null
        super.onStop()
    }

    // ------------------------------------------------------------------ actions

    private fun treeIntent(write: Boolean): Intent {
        var f = Intent.FLAG_GRANT_READ_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
            Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
        if (write) f = f or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        return Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(f)
    }

    private fun selectedMode(): Mode = when (rgMode.checkedRadioButtonId) {
        R.id.rbWhatsMessages -> Mode.WHATSAPP_MESSAGES
        R.id.rbWhatsVoices -> Mode.WHATSAPP_VOICES
        R.id.rbPhotos -> Mode.PHOTOS
        R.id.rbVideos -> Mode.VIDEOS
        R.id.rbAll -> Mode.ALL
        else -> Mode.WHATSAPP
    }

    private fun hasStorageAccess(): Boolean =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    private fun askStorageAccess() {
        toast("امنح التطبيق صلاحية الوصول للملفات ثم ارجع واضغط ابدأ")
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
            } catch (e: Exception) {
                startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
        } else {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE), 1)
        }
    }

    private fun startJob(resume: Boolean) {
        if (Controller.running.get()) return
        val destStr = if (resume) Prefs.get(this, "pendDest") else destUri?.toString()
        if (destStr == null) {
            toast("اختر مجلد الوجهة أولاً")
            return
        }
        val useMtp = if (resume) Prefs.getBool(this, "pendMtp") else rgSrc.checkedRadioButtonId == R.id.rbSrcMtp
        if (useMtp && !MtpSession.isOpen()) {
            toast("وصّل الهاتف الآخر واضغط «البحث عن الهاتف الموصول» أولاً")
            return
        }
        val srcStr = if (useMtp) null else if (resume) Prefs.get(this, "pendSrc") else srcUri?.toString()
        val mode = if (resume) Mode.valueOf(Prefs.get(this, "pendMode") ?: "ALL") else selectedMode()
        val run = if (resume) Prefs.get(this, "pendRun") else null
        if (!useMtp && srcStr == null && !hasStorageAccess()) {
            askStorageAccess()
            return
        }
        tvReport.text = ""
        val i = Intent(this, CopyService::class.java)
            .putExtra("mode", mode.name)
            .putExtra("dest", destStr)
            .putExtra("src", srcStr)
            .putExtra("mtp", useMtp)
            .putExtra("verify", cbHash.isChecked)
            .putExtra("minBat", batteryValues[spBattery.selectedItemPosition])
            .putExtra("run", run)
        ContextCompat.startForegroundService(this, i)
    }

    // ------------------------------------------------------------------ UI

    private fun refreshLabels() {
        val mtp = rgSrc.checkedRadioButtonId == R.id.rbSrcMtp
        llMtp.visibility = if (mtp) View.VISIBLE else View.GONE
        tvSource.visibility = if (mtp) View.GONE else View.VISIBLE
        btnSource.visibility = if (mtp) View.GONE else View.VISIBLE
        btnSourceReset.visibility = if (!mtp && srcUri != null) View.VISIBLE else View.GONE
        if (mtp && MtpSession.isOpen()) tvMtp.text = "✅ متصل: " + MtpSession.label

        tvSource.text = srcUri?.let { "مجلد مختار: " + (DocumentFile.fromTreeUri(this, it)?.name ?: it.lastPathSegment) }
            ?: "تلقائي: ذاكرة الهاتف"
        tvDest.text = destUri?.let { "الوجهة: " + (DocumentFile.fromTreeUri(this, it)?.name ?: it.lastPathSegment) }
            ?: "لم يتم اختيار وجهة بعد"
    }

    private fun eta(p: Progress): String {
        if (p.speedBps <= 0 || p.bytesTotal <= p.bytesDone) return ""
        val s = (p.bytesTotal - p.bytesDone) / p.speedBps
        return " • المتبقي ≈ " + (s / 60) + " د " + (s % 60) + " ث"
    }

    private fun render(p: Progress) {
        val active = p.phase == Phase.SCANNING || p.phase == Phase.COPYING ||
            p.phase == Phase.PAUSED || p.phase == Phase.WAITING_USB

        tvStatus.text = when (p.phase) {
            Phase.IDLE -> "جاهز"
            Phase.SCANNING -> p.message.ifEmpty { "جاري الفحص…" }
            Phase.COPYING -> "جاري النسخ…"
            Phase.PAUSED -> p.message.ifEmpty { "متوقف مؤقتاً" }
            Phase.WAITING_USB -> p.message
            Phase.FINISHED, Phase.CANCELLED, Phase.ERROR -> p.message
        }

        val doneCount = p.done + p.failed
        pb.max = if (p.total > 0) p.total else 1
        pb.progress = doneCount
        tvCount.text = if (p.phase == Phase.IDLE) "0 / 0" else "$doneCount / ${p.total}"

        tvDetail.text = if (p.phase == Phase.IDLE) {
            "لم يبدأ النسخ بعد"
        } else {
            "منسوخ: ${p.done} • فشل: ${p.failed} • متخطى: ${p.skipped}\n" +
                fmt(p.bytesDone) + " من " + fmt(p.bytesTotal) + " • " + fmt(p.speedBps) + "/ث" + eta(p) + "\n" +
                p.currentName
        }

        btnStart.isEnabled = !active
        btnMtp.isEnabled = !active
        btnPause.isEnabled = p.phase == Phase.COPYING || p.phase == Phase.PAUSED
        btnCancel.isEnabled = active
        btnPause.text = if (Controller.paused) "استكمال" else "إيقاف مؤقت"
        btnResume.visibility =
            if (!active && Prefs.get(this, "pendRun") != null) View.VISIBLE else View.GONE
        if (p.report.isNotEmpty()) tvReport.text = p.report
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}
