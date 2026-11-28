package com.safecopy.app

import android.content.Context
import androidx.documentfile.provider.DocumentFile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * مجلد الوجهة على الفلاشة (مجلد تشغيل جديد لكل عملية).
 * لا يستبدل أي ملف موجود أبداً: الاسم المكرر بحجم مختلف يحصل على لاحقة (1) و(2)...
 */
class Dest(private val runDir: DocumentFile) {

    class Dir(val doc: DocumentFile, val names: HashMap<String, DocumentFile>)
    class Slot(val dir: Dir, val finalName: String)

    private val cache = HashMap<String, Dir>()

    private fun clean(s: String): String {
        val c = s.replace(Regex("[\\\\:*?\"<>|]"), "_").trim().trimEnd('.')
        return if (c.isEmpty()) "_" else c
    }

    private fun split(rel: String): Pair<String, String> {
        val parts = rel.split('/').filter { it.isNotEmpty() }.map { clean(it) }
        return Pair(parts.dropLast(1).joinToString("/"), parts.last())
    }

    private fun dir(rel: String, create: Boolean): Dir? {
        cache[rel]?.let { return it }
        val doc: DocumentFile
        if (rel.isEmpty()) {
            doc = runDir
        } else {
            val parent = dir(rel.substringBeforeLast('/', ""), create) ?: return null
            val name = rel.substringAfterLast('/')
            val existing = parent.names[name]
            doc = when {
                existing != null && existing.isDirectory -> existing
                !create -> return null
                else -> (parent.doc.createDirectory(name) ?: return null).also { parent.names[name] = it }
            }
        }
        val d = Dir(doc, HashMap())
        for (c in doc.listFiles()) {
            val n = c.name
            if (n != null) d.names[n] = c
        }
        cache[rel] = d
        return d
    }

    /** هل الملف موجود فعلاً على الفلاشة بنفس الحجم؟ (للاستكمال) */
    fun hasSame(rel: String, size: Long): Boolean {
        val (dr, name) = split(rel)
        val d = dir(dr, false) ?: return false
        val f = d.names[name] ?: return false
        return f.isFile && f.length() == size
    }

    fun slot(rel: String): Slot? {
        val (dr, name) = split(rel)
        val d = dir(dr, true) ?: return null
        var final = name
        var i = 1
        while (d.names.containsKey(final)) {
            val dot = name.lastIndexOf('.')
            final = if (dot > 0) name.substring(0, dot) + " (" + i + ")" + name.substring(dot) else "$name ($i)"
            i++
        }
        return Slot(d, final)
    }

    fun writeReport(ctx: Context, text: String) {
        val stamp = SimpleDateFormat("HHmmss", Locale.US).format(Date())
        val f = runDir.createFile("text/plain", "SafeCopy_Report_$stamp.txt") ?: return
        ctx.contentResolver.openOutputStream(f.uri, "wt")?.use { it.write(text.toByteArray(Charsets.UTF_8)) }
    }
}
