package com.pebblepile.android.db

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.test.core.app.ApplicationProvider
import com.pebblepile.android.CaptureDraft
import com.pebblepile.android.CaptureDraftStore
import com.pebblepile.android.NoteAttachmentFiles
import com.pebblepile.android.model.*
import com.pebblepile.android.repository.RepositoryWriteException
import com.pebblepile.android.service.LocalCoreApi
import com.pebblepile.android.service.NoteResponder
import com.pebblepile.android.service.NotebookModel
import com.pebblepile.android.service.ModelRequestException
import com.pebblepile.android.algorithm.NoteAnswer
import com.pebblepile.android.algorithm.NoteContext
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.Executors
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NoteAttachmentContractTest {
    @Test fun versionEightNotesKeepTheirTextAndAcceptNewAttachmentsInTheSameConversation() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "attachment-upgrade"
        val worker = Executors.newSingleThreadExecutor()
        try { worker.submit {
            val original = PebbleDatabase.build(context, name)
            val old = LocalCoreApi(RoomCoreRepository(original)).recordTurn("实验课安排", "home", "old")
            val sql = original.openHelper.writableDatabase
            sql.execSQL("DROP TABLE note_attachments")
            sql.version = 8
            original.close()
            val upgraded = PebbleDatabase.build(context, name)
            try {
                val api = LocalCoreApi(RoomCoreRepository(upgraded))
                val note = api.getRecordDetail(requireNotNull(old.recordId))!!.record
                assertEquals("实验课安排", note.rawText)
                assertTrue(note.noteAttachments.isEmpty())
                assertFalse(api.editRecord(note.id, note.revision, "", "", "empty").success)
                val attachment = NoteAttachmentEntity(UUID.randomUUID().toString(), "讲义.pdf", "application/pdf", 3, "abc")
                upgraded.attachmentDao().insert(attachment)
                val next = api.recordTurn("", "home", "new", old.conversationId, listOf(attachment.metadata()))
                assertTrue(next.success)
                val offline = NoteResponder(RoomCoreRepository(upgraded), { error("离线提交不得在启用接入后自动发送") })
                runBlocking { assertNull(offline.respond(requireNotNull(next.recordId), next.source)) }
                assertEquals(ResponseStage.LOCAL_ONLY, api.getRecordDetail(requireNotNull(next.recordId))!!.record.responseStage)
                assertEquals(listOf(note.id, next.recordId), api.conversationRecords(requireNotNull(old.conversationId)).map { it.id })
            } finally { upgraded.close() }
        }.get() } finally { worker.shutdownNow(); context.deleteDatabase(name) }
    }
}
