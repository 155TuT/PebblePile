package com.pebblepile.android

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.storage.StorageManager
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.OsConstants
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import com.pebblepile.android.db.NoteAttachmentEntity
import com.pebblepile.android.db.RoomStore
import com.pebblepile.android.model.NoteAttachment
import com.pebblepile.android.repository.RepositoryWriteException
import com.pebblepile.utils.toLowerHex
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import com.pebblepile.android.service.ModelRequestException
import java.security.MessageDigest
import java.util.UUID

internal class AttachmentImportException(message: String, cause: Exception? = null) : IOException(message, cause)

internal class NoteAttachmentFiles(private val context: Context) {
    private val directory get() = File(context.filesDir, "note-attachments")
    private val dao get() = RoomStore.database(context).attachmentDao()

    private fun file(id: String): File {
        require(UUID.fromString(id).toString() == id)
        return File(directory, id)
    }

    /** Called on IO from the import/recovery lock. The picker grant is used only during this copy. */
    fun import(uri: Uri): NoteAttachment {
        if (uri.scheme != "content") throw AttachmentImportException("请选择系统文件列表中的附件")
        val resolver = context.contentResolver
        var declaredSize: Long? = null
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            val sizeCol = cursor.getColumnIndex(OpenableColumns.SIZE)
            if (sizeCol >= 0 && !cursor.isNull(sizeCol)) declaredSize = cursor.getLong(sizeCol).takeIf { it >= 0 }
            cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let(cursor::getString)
        }?.substringAfterLast('/')?.substringAfterLast('\\')?.filterNot(Char::isISOControl)?.trim()?.take(255)?.takeIf { it.isNotBlank() } ?: "附件"
        val declaredMime = resolver.getType(uri)?.substringBefore(';')?.trim()?.lowercase()
        val mime = declaredMime?.takeIf { '/' in it && '*' !in it && it.none(Char::isWhitespace) && it != "application/octet-stream" }
            ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
            ?: "application/octet-stream"
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) throw AttachmentImportException("无法创建附件目录")
        val imageLimit = if (mime.startsWith("image/", ignoreCase = true)) 5L * 1024 * 1024 else Long.MAX_VALUE
        declaredSize?.takeIf { it > 0 }?.let { size ->
            if (size > imageLimit) throw AttachmentImportException("单张图片最多 5 MiB，请重新选择")
            val storage = context.getSystemService(StorageManager::class.java)
            // A volume lookup is advisory. The actual copy still handles a full disk.
            val available = try {
                storage?.getAllocatableBytes(storage.getUuidForPath(directory))
            } catch (_: IOException) { null } catch (_: RuntimeException) { null }
            if (available != null && available > 0 && size > available) throw AttachmentImportException("本机空间不足")
        }
        val id = UUID.randomUUID().toString()
        val target = file(id)
        // The provider only serves registered rows. A partial copy is invisible and recovered on startup.
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        try {
            val input = resolver.openInputStream(uri) ?: throw AttachmentImportException("无法读取所选文件")
            input.use { stream ->
                target.outputStream().use { out ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val count = stream.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > imageLimit) throw AttachmentImportException("单张图片最多 5 MiB，请重新选择")
                        out.write(buffer, 0, count)
                        digest.update(buffer, 0, count)
                    }
                    out.fd.sync()
                }
            }
            if (declaredSize != null && total != declaredSize) throw AttachmentImportException("文件大小已变化，请重新选择")
            val row = NoteAttachmentEntity(id, name, mime, total, digest.digest().toLowerHex())
            dao.insert(row)
            return row.metadata()
        } catch (error: Exception) {
            target.delete()
            if (generateSequence<Throwable>(error) { it.cause }.any { it is ErrnoException && it.errno == OsConstants.ENOSPC })
                throw AttachmentImportException("本机空间不足", error)
            throw error
        }
    }

    fun intent(attachment: NoteAttachment): Intent {
        val uri = FileProvider.getUriForFile(context, context.packageName + ".attachments", file(attachment.id), attachment.name)
        return Intent(Intent.ACTION_VIEW).setDataAndType(uri, attachment.mimeType).apply {
            clipData = ClipData.newRawUri(attachment.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun open(attachment: NoteAttachment) = context.startActivity(intent(attachment))

    /** Resolves only an immutable, committed file for the current response. Draft files are excluded. */
    fun openForModel(attachment: NoteAttachment): InputStream {
        val row = dao.visible(attachment.id)
        if (row?.recordId == null || row.metadata() != attachment) throw ModelRequestException("附件已移除或发生变化")
        val path = file(attachment.id)
        if (!path.isFile || path.length() != row.sizeBytes) throw ModelRequestException("本机附件无法读取")
        return try { path.inputStream() } catch (_: IOException) { throw ModelRequestException("本机附件无法读取") }
    }

    fun thumbnail(attachment: NoteAttachment, maxPx: Int): Bitmap? {
        if (maxPx <= 0 || !attachment.mimeType.startsWith("image/") || dao.visible(attachment.id) == null) return null
        val path = file(attachment.id).path
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight).toLong() > maxPx.toLong() * sample && sample < (1 shl 30)) sample *= 2
        val bitmap = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val orientation = try {
            ExifInterface(path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        } catch (_: IOException) { ExifInterface.ORIENTATION_NORMAL }
        val transform = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> transform.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> transform.setScale(1f, -1f)
            ExifInterface.ORIENTATION_ROTATE_90 -> transform.setRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> transform.setRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> transform.setRotate(270f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { transform.setRotate(90f); transform.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> { transform.setRotate(270f); transform.postScale(-1f, 1f) }
            else -> return bitmap
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, transform, true)
    }

    fun purge(id: String) {
        val path = file(id)
        if (path.exists() && !path.delete()) throw RepositoryWriteException()
    }

    fun discard(id: String) {
        if (dao.discard(id) == 1) purge(id)
    }

    fun recover(draftIds: Set<String>) {
        dao.pending().filterNot(draftIds::contains).forEach(::discard)
        directory.listFiles()?.filter { it.isFile && dao.get(it.name) == null }?.forEach {
            if (!it.delete()) throw RepositoryWriteException()
        }
    }
}

/** A stale temporary URI stops admitting readers as soon as its owning record is isolated. */
class NoteAttachmentProvider : FileProvider() {
    private fun visible(uri: Uri): NoteAttachmentEntity? =
        uri.lastPathSegment?.let { RoomStore.database(requireNotNull(context)).attachmentDao().visible(it) }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r" || visible(uri) == null) throw FileNotFoundException("附件已移除")
        return super.openFile(uri, mode) ?: throw FileNotFoundException("无法打开附件")
    }

    override fun getType(uri: Uri): String? = visible(uri)?.mimeType

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        if (visible(uri) == null) throw FileNotFoundException("附件已移除")
        return super.query(uri, projection, selection, selectionArgs, sortOrder)
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException("附件只读")
}
