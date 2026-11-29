package com.safecopy.app

import android.content.Context
import android.net.Uri
import android.os.Environment
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.InputStream
import java.util.Locale

/** ملف مصدر: الفتح للقراءة فقط دائماً. */
interface SrcFile {
    val rel: String
    val size: Long
    fun open(): InputStream
}

class FileSrc(private val f: File, override val rel: String) : SrcFile {
    override val size: Long = f.length()
    override fun open(): InputStream = FileInputStream(f)
}

class DocSrc(private val ctx: Context, private val d: DocumentFile, override val rel: String) : SrcFile {
    override val size: Long = d.length()
    override fun open(): InputStream =
        ctx.contentResolver.openInputStream(d.uri) ?: throw FileNotFoundException(rel)
}

class ScanResult(val files: List<SrcFile>, val unreadable: List<String>)

object Scanner {
    private val PHOTO = setOf("jpg", "jpeg", "png", "webp")
    private val VIDEO = setOf("mp4", "mkv", "mov", "3gp", "avi")
    private val AUDIO = setOf("opus", "m4a", "ogg", "amr")
    private val BLOCKED = setOf("apk", "xapk", "apks")

    private fun ext(n: String) = n.substringAfterLast('.', "").lowercase(Locale.ROOT)

    fun accept(mode: Mode, rel: String, n: String): Boolean {
        val e = ext(n)
        return when (mode) {
            Mode.PHOTOS -> e in PHOTO
            Mode.VIDEOS -> e in VIDEO
            Mode.ALL -> e !in BLOCKED
            Mode.WHATSAPP ->
                (e in AUDIO && rel.contains("whatsapp", ignoreCase = true)) ||
                    (e == "txt" && (rel.contains("whatsapp", ignoreCase = true) || n.contains("whatsapp", ignoreCase = true)))
            Mode.WHATSAPP_MESSAGES ->
                e == "txt" && (rel.contains("whatsapp", ignoreCase = true) || n.contains("whatsapp", ignoreCase = true))
            Mode.WHATSAPP_VOICES ->
                e in AUDIO && rel.contains("whatsapp", ignoreCase = true)
        }
    }

    fun skipDir(rel: String, name: String) =
        rel == "Android/data" || rel == "Android/obb" || name == ".thumbnails" || name.startsWith("SafeCopy_")

    fun scan(ctx: Context, mode: Mode, tree: Uri?): ScanResult {
        val out = ArrayList<SrcFile>()
        val bad = ArrayList<String>()
        if (tree == null) {
            walk(Environment.getExternalStorageDirectory(), "", mode, out, bad, 0)
        } else {
            val root = DocumentFile.fromTreeUri(ctx, tree)
            if (root != null) walkDoc(ctx, root, root.name ?: "source", mode, out, bad, 0)
        }
        return ScanResult(out, bad)
    }

    private fun walk(dir: File, rel: String, mode: Mode, out: MutableList<SrcFile>, bad: MutableList<String>, depth: Int) {
        if (depth > 40) return
        val kids = dir.listFiles()
        if (kids == null) {
            bad.add(if (rel.isEmpty()) dir.path else rel)
            return
        }
        for (k in kids) {
            val r = if (rel.isEmpty()) k.name else rel + "/" + k.name
            if (k.isDirectory) {
                if (!skipDir(r, k.name)) walk(k, r, mode, out, bad, depth + 1)
            } else if (k.isFile && accept(mode, r, k.name)) {
                out.add(FileSrc(k, r))
            }
        }
    }

    private fun walkDoc(ctx: Context, dir: DocumentFile, rel: String, mode: Mode, out: MutableList<SrcFile>, bad: MutableList<String>, depth: Int) {
        if (depth > 40) return
        val kids = try {
            dir.listFiles()
        } catch (e: Exception) {
            bad.add(rel)
            return
        }
        for (k in kids) {
            val nm = k.name ?: continue
            val r = rel + "/" + nm
            if (k.isDirectory) {
                if (!skipDir(r, nm)) walkDoc(ctx, k, r, mode, out, bad, depth + 1)
            } else if (k.isFile && accept(mode, r, nm)) {
                out.add(DocSrc(ctx, k, r))
            }
        }
    }
}
