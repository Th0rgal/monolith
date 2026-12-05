package de.mm20.launcher2.ui.starship.paloma

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.media.ExifInterface
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.util.Base64
import android.webkit.MimeTypeMap
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.UUID

data class PalomaAttachment(
    val id: String = UUID.randomUUID().toString(),
    val displayName: String,
    val mimeType: String,
    val localPath: String,
    val sizeBytes: Long,
) {
    val isImage: Boolean
        get() = mimeType.startsWith("image/", ignoreCase = true)

    val isPdf: Boolean
        get() = mimeType.equals("application/pdf", ignoreCase = true) ||
            displayName.endsWith(".pdf", ignoreCase = true)

    val isTextLike: Boolean
        get() = mimeType.startsWith("text/", ignoreCase = true) ||
            mimeType.lowercase(Locale.ROOT) in TEXT_MIME_TYPES ||
            displayName.substringAfterLast('.', "").lowercase(Locale.ROOT) in TEXT_EXTENSIONS

    companion object {
        private val TEXT_MIME_TYPES = setOf(
            "application/json",
            "application/xml",
            "application/javascript",
            "application/x-javascript",
            "application/typescript",
            "application/x-yaml",
            "application/yaml",
            "application/toml",
            "application/x-sh",
            "application/x-shellscript",
            "application/sql",
            "application/csv",
            "application/xhtml+xml",
        )

        private val TEXT_EXTENSIONS = setOf(
            "txt", "md", "markdown", "json", "jsonl", "yaml", "yml", "toml", "ini", "cfg", "conf",
            "xml", "html", "htm", "css", "scss", "js", "jsx", "ts", "tsx", "py", "kt", "kts",
            "java", "c", "h", "cpp", "hpp", "cc", "rs", "go", "rb", "php", "sh", "bash", "zsh",
            "fish", "nix", "sql", "csv", "tsv", "log", "env", "gradle", "properties", "swift",
            "dart", "lua", "r", "tex", "org", "diff", "patch", "dockerfile", "makefile",
        )
    }
}

object PalomaAttachments {
    const val MAX_ATTACHMENTS_PER_MESSAGE = 6
    private const val MAX_FILE_BYTES = 20L * 1024L * 1024L
    private const val MAX_INLINE_TEXT_CHARS = 24_000
    private const val MAX_IMAGE_EDGE_PX = 1280
    private const val MAX_PDF_RENDER_PAGES = 2

    fun importFromUri(context: Context, uri: Uri): PalomaAttachment? {
        return try {
            val resolver = context.contentResolver
            var displayName: String? = null
            var queriedSize: Long = -1L

            resolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIdx >= 0) displayName = cursor.getString(nameIdx)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) queriedSize = cursor.getLong(sizeIdx)
                }
            }

            var mimeType = resolver.getType(uri)?.trim().orEmpty()
            val fallbackName = uri.lastPathSegment
                ?.substringAfterLast('/')
                ?.substringAfterLast(':')
                ?.takeIf { it.isNotBlank() }
                ?: "attachment_${System.currentTimeMillis()}"

            var cleanName = (displayName ?: fallbackName)
                .replace(Regex("[\\r\\n/\\\\]+"), "_")
                .trim()
                .ifBlank { "attachment" }

            if (mimeType.isBlank() || mimeType == "application/octet-stream") {
                val ext = cleanName.substringAfterLast('.', "").lowercase(Locale.ROOT)
                if (ext.isNotBlank()) {
                    MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)?.let {
                        mimeType = it
                    }
                }
            }
            if (mimeType.isBlank()) mimeType = "application/octet-stream"

            if (!cleanName.contains('.')) {
                val guessedExt = MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType)
                if (!guessedExt.isNullOrBlank()) {
                    cleanName = "$cleanName.$guessedExt"
                }
            }

            val id = UUID.randomUUID().toString()
            val dir = File(context.filesDir, "paloma_attachments")
            if (!dir.exists()) dir.mkdirs()
            val safeDiskName = cleanName.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80)
            val dest = File(dir, "${id}_$safeDiskName")

            var totalCopied = 0L
            resolver.openInputStream(uri)?.use { input ->
                FileOutputStream(dest).use { out ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        val allowed = (MAX_FILE_BYTES - totalCopied).coerceAtMost(n.toLong()).toInt()
                        if (allowed <= 0) break
                        out.write(buf, 0, allowed)
                        totalCopied += allowed
                    }
                    out.flush()
                }
            } ?: return null

            if (totalCopied <= 0L) {
                dest.delete()
                return null
            }

            PalomaAttachment(
                id = id,
                displayName = cleanName,
                mimeType = mimeType,
                localPath = dest.absolutePath,
                sizeBytes = if (queriedSize > 0L) queriedSize else totalCopied,
            )
        } catch (_: Throwable) {
            null
        }
    }

    fun deleteLocalFile(attachment: PalomaAttachment) {
        try {
            File(attachment.localPath).delete()
        } catch (_: Throwable) {
        }
    }

    fun loadThumbnail(localPath: String, maxEdgePx: Int = 256): Bitmap? {
        return decodeScaledBitmap(localPath, maxEdgePx)
    }

    fun encodeImageAsDataUrl(
        localPath: String,
        maxEdgePx: Int = MAX_IMAGE_EDGE_PX,
        quality: Int = 82,
    ): String? {
        val bmp = decodeScaledBitmap(localPath, maxEdgePx) ?: return null
        return try {
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, quality, out)
            val b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
            "data:image/jpeg;base64,$b64"
        } catch (_: Throwable) {
            null
        } finally {
            bmp.recycle()
        }
    }

    private fun renderPdfPagesAsDataUrls(
        localPath: String,
        maxPages: Int = MAX_PDF_RENDER_PAGES,
        maxEdgePx: Int = 1100,
    ): List<String> {
        val file = File(localPath)
        if (!file.exists()) return emptyList()
        val result = mutableListOf<String>()
        var pfd: ParcelFileDescriptor? = null
        var renderer: PdfRenderer? = null
        try {
            pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            renderer = PdfRenderer(pfd)
            val count = renderer.pageCount.coerceAtMost(maxPages)
            for (i in 0 until count) {
                renderer.openPage(i).use { page ->
                    val scale = minOf(
                        maxEdgePx.toFloat() / page.width.coerceAtLeast(1),
                        maxEdgePx.toFloat() / page.height.coerceAtLeast(1),
                        2.0f,
                    )
                    val w = (page.width * scale).toInt().coerceAtLeast(1)
                    val h = (page.height * scale).toInt().coerceAtLeast(1)
                    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    try {
                        val canvas = Canvas(bmp)
                        canvas.drawColor(Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        val out = ByteArrayOutputStream()
                        bmp.compress(Bitmap.CompressFormat.JPEG, 80, out)
                        val b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                        result.add("data:image/jpeg;base64,$b64")
                    } finally {
                        bmp.recycle()
                    }
                }
            }
        } catch (_: Throwable) {
        } finally {
            try { renderer?.close() } catch (_: Throwable) {}
            try { pfd?.close() } catch (_: Throwable) {}
        }
        return result
    }

    private fun readTextPreview(localPath: String, maxChars: Int = MAX_INLINE_TEXT_CHARS): String? {
        return try {
            val file = File(localPath)
            if (!file.exists()) return null
            val maxBytes = (maxChars * 4).coerceAtMost(128 * 1024)
            val bytes = file.inputStream().use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var total = 0
                while (total < maxBytes) {
                    val n = input.read(buf, 0, (maxBytes - total).coerceAtMost(buf.size))
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    total += n
                }
                out.toByteArray()
            }
            if (bytes.isEmpty()) return ""
            // Reject clearly binary payloads containing NUL bytes
            if (bytes.any { it == 0.toByte() }) return null
            val text = bytes.toString(Charsets.UTF_8)
            if (text.length > maxChars) {
                text.take(maxChars) + "\n… [truncated]"
            } else {
                text
            }
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Builds the OpenAI-compatible `content` value (either a plain [String] or a multimodal
     * [JSONArray] with `text` and `image_url` parts) for a [PalomaMessage].
     */
    fun buildApiContent(message: PalomaMessage, includeBinaryPayloads: Boolean): Any {
        if (message.attachments.isEmpty()) return message.text

        val textParts = mutableListOf<String>()
        val imageParts = mutableListOf<String>()

        val baseText = message.text.trim()
        if (baseText.isNotEmpty()) {
            textParts.add(baseText)
        } else {
            textParts.add("Please examine the attached file(s).")
        }

        for (att in message.attachments) {
            val sizeLabel = formatSize(att.sizeBytes)
            when {
                att.isImage -> {
                    if (includeBinaryPayloads) {
                        val dataUrl = encodeImageAsDataUrl(att.localPath)
                        if (dataUrl != null) {
                            textParts.add("[Attached image: ${att.displayName} ($sizeLabel)]")
                            imageParts.add(dataUrl)
                        } else {
                            textParts.add("[Attached image: ${att.displayName} ($sizeLabel, local_path=${att.localPath}) — could not decode]")
                        }
                    } else {
                        textParts.add("[Previously attached image: ${att.displayName} ($sizeLabel)]")
                    }
                }
                att.isTextLike -> {
                    val preview = readTextPreview(att.localPath)
                    if (preview != null) {
                        textParts.add(
                            "[Attached file: ${att.displayName} (${att.mimeType}, $sizeLabel)]\n```\n$preview\n```"
                        )
                    } else {
                        textParts.add("[Attached file: ${att.displayName} (${att.mimeType}, $sizeLabel, local_path=${att.localPath})]")
                    }
                }
                att.isPdf -> {
                    val pages = if (includeBinaryPayloads) renderPdfPagesAsDataUrls(att.localPath) else emptyList()
                    if (pages.isNotEmpty()) {
                        textParts.add(
                            "[Attached PDF: ${att.displayName} ($sizeLabel, rendered first ${pages.size} page(s) as images below, local_path=${att.localPath})]"
                        )
                        imageParts.addAll(pages)
                    } else {
                        textParts.add("[Attached PDF: ${att.displayName} ($sizeLabel, local_path=${att.localPath})]")
                    }
                }
                else -> {
                    textParts.add("[Attached file: ${att.displayName} (${att.mimeType}, $sizeLabel, local_path=${att.localPath})]")
                }
            }
        }

        val combinedText = textParts.joinToString("\n\n")
        if (imageParts.isEmpty()) return combinedText

        return JSONArray().apply {
            put(JSONObject().put("type", "text").put("text", combinedText))
            for (url in imageParts) {
                put(
                    JSONObject()
                        .put("type", "image_url")
                        .put("image_url", JSONObject().put("url", url))
                )
            }
        }
    }

    fun formatSize(bytes: Long): String {
        return when {
            bytes < 1024L -> "${bytes} B"
            bytes < 1024L * 1024L -> "${bytes / 1024L} KB"
            else -> String.format(Locale.US, "%.1f MB", bytes.toDouble() / (1024.0 * 1024.0))
        }
    }

    private fun decodeScaledBitmap(localPath: String, maxEdgePx: Int): Bitmap? {
        return try {
            val file = File(localPath)
            if (!file.exists()) return null

            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(localPath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            var sample = 1
            while ((bounds.outWidth / sample) > maxEdgePx * 2 || (bounds.outHeight / sample) > maxEdgePx * 2) {
                sample *= 2
            }

            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = BitmapFactory.decodeFile(localPath, opts) ?: return null

            val rotated = applyExifOrientation(decoded, localPath)
            val maxDim = maxOf(rotated.width, rotated.height)
            if (maxDim <= maxEdgePx) return rotated

            val scale = maxEdgePx.toFloat() / maxDim.toFloat()
            val targetW = (rotated.width * scale).toInt().coerceAtLeast(1)
            val targetH = (rotated.height * scale).toInt().coerceAtLeast(1)
            val scaled = Bitmap.createScaledBitmap(rotated, targetW, targetH, true)
            if (scaled !== rotated) rotated.recycle()
            scaled
        } catch (_: Throwable) {
            null
        }
    }

    private fun applyExifOrientation(bitmap: Bitmap, localPath: String): Bitmap {
        val orientation = try {
            ExifInterface(localPath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        } catch (_: Throwable) {
            return bitmap
        }
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            else -> return bitmap
        }
        return try {
            val transformed = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            if (transformed !== bitmap) bitmap.recycle()
            transformed
        } catch (_: Throwable) {
            bitmap
        }
    }
}
