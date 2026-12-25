package cz.netbite.sshpal.files

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction

/** Decides from the content, not from the name, how a file can be shown. */
object Viewer {
    const val TEXT_LIMIT = 1024 * 1024
    const val PICTURE_LIMIT = 24 * 1024 * 1024
    private const val PICTURE_SIDE = 2400

    suspend fun load(files: ServerFiles, path: String, end: Boolean): Content {
        val first = files.read(path, TEXT_LIMIT, end)
        val head = if (first.from == 0L) first.bytes else files.read(path, 64).bytes
        if (isPicture(head)) {
            if (first.size > PICTURE_LIMIT) return Content.Other(What.PictureLarge, first.size)
            val all = if (first.whole) first else files.read(path, PICTURE_LIMIT)
            return withContext(Dispatchers.Default) { picture(all.bytes) }?.let { Content.Picture(it, all.size) } ?: Content.Other(What.PictureBroken, first.size)
        }
        return withContext(Dispatchers.Default) {
            binary(head)?.let { Content.Other(it, first.size) }
                ?: text(first.bytes, cutStart = first.from > 0, cutEnd = !first.whole && first.from == 0L)
                    ?.let { (text, utf8) -> Content.Text(lines(text, first.from > 0), first.size, first.whole, end, utf8) }
                ?: Content.Other(What.Binary, first.size)
        }
    }

    private fun lines(text: String, cutStart: Boolean): List<String> {
        if (text.isEmpty()) return emptyList()
        val all = text.removeSuffix("\n").split('\n').map { it.removeSuffix("\r") }
        // The first line of a file's end is only a piece.
        return if (cutStart && all.size > 1) all.drop(1) else all
    }

    /** The text and whether it was UTF-8; null when it is no text. */
    fun text(bytes: ByteArray, cutStart: Boolean = false, cutEnd: Boolean = false): Pair<String, Boolean>? {
        if (bytes.size >= 2) {
            if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE) to true
            if (bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE) to true
        }
        if (bytes.any { it == 0.toByte() }) return null
        // A letter cut in half at either edge is not a mistake in the file.
        var from = 0
        var to = bytes.size
        if (cutStart) while (from < minOf(3, to) && bytes[from].toInt() and 0xC0 == 0x80) from++
        if (cutEnd) {
            var i = to - 1
            while (i > maxOf(from, to - 4) && bytes[i].toInt() and 0xC0 == 0x80) i--
            if (i >= from && bytes[i].toInt() and 0x80 != 0) to = i
        }
        val strict = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
        val clean: CharBuffer? = runCatching { strict.decode(ByteBuffer.wrap(bytes, from, to - from)) }.getOrNull()
        if (clean != null) return clean.toString().removePrefix("\ufeff") to true
        val odd = bytes.count { it in 0..8 || it in 14..26 }
        if (odd > bytes.size / 50) return null
        // Logs with one broken byte stay readable; whole files in an old encoding keep most letters.
        val loose = String(bytes, from, to - from, Charsets.UTF_8)
        return (if (loose.count { it == '\ufffd' } * 200 < loose.length) loose else String(bytes, from, to - from, charset("windows-1252"))) to false
    }

    private fun ByteArray.has(at: Int, text: String) = size >= at + text.length && text.indices.all { this[at + it] == text[it].code.toByte() }

    fun isPicture(b: ByteArray) = b.has(0, "\u0089PNG") || b.has(0, "\u00ff\u00d8\u00ff") || b.has(0, "GIF8") || (b.has(0, "RIFF") && b.has(8, "WEBP")) ||
        (b.has(0, "BM") && b.size > 14 && b[6] == 0.toByte() && b[7] == 0.toByte()) || (b.has(4, "ftyp") && listOf("heic", "heix", "mif1", "avif").any { b.has(8, it) })

    fun binary(b: ByteArray): What? = when {
        b.has(0, "%PDF-") -> What.Pdf
        b.has(0, "PK\u0003\u0004") || b.has(0, "\u001f\u008b") || b.has(0, "BZh") || b.has(0, "\u00fd7zXZ") || b.has(0, "\u0028\u00b5\u002f\u00fd") || b.has(0, "7z\u00bc\u00af") || b.has(257, "ustar") -> What.Archive
        b.has(0, "\u007fELF") -> What.Program
        b.has(0, "SQLite format 3") -> What.Database
        b.has(4, "ftyp") || b.has(0, "ID3") || b.has(0, "OggS") || b.has(0, "RIFF") || b.has(0, "\u001aE\u00df\u00a3") -> What.Media
        else -> null
    }

    /** Large photographs are made smaller while they are read, never held whole. */
    private fun picture(bytes: ByteArray): Bitmap? = try {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
            val side = maxOf(info.size.width, info.size.height)
            if (side > PICTURE_SIDE) decoder.setTargetSampleSize((side + PICTURE_SIDE - 1) / PICTURE_SIDE)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    } catch (_: Exception) {
        null
    } catch (_: OutOfMemoryError) {
        null
    }
}
