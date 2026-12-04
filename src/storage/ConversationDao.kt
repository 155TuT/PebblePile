package com.pebblepile.android.db

import androidx.room.*
import com.pebblepile.android.model.Conversation
import com.pebblepile.android.model.TitleOrigin
import com.pebblepile.android.model.PebbleRecord
import com.pebblepile.android.model.MemoryStage
import com.pebblepile.android.model.ResponseStage
import com.pebblepile.android.model.TurnProcessing
import com.pebblepile.android.algorithm.NotebookIntelligence

internal fun PebbleRecord.legacyConversation() = Conversation("legacy-$id", title.ifBlank { NotebookIntelligence.title(rawText) }, capturedAt,
    titleOrigin = if (title.isBlank()) TitleOrigin.FIRST_NOTE else TitleOrigin.USER, titleRecordId = id.takeIf { title.isBlank() })

internal fun PebbleRecord.asMigratedTurn(hasReply: Boolean = false) = copy(processing = TurnProcessing("legacy-$id",
    if (hasReply) ResponseStage.RECEIVED else ResponseStage.LOCAL_ONLY, MemoryStage.WRITTEN))

@Entity(tableName = "conversations")
data class ConversationEntity(
    @PrimaryKey val id: String, val title: String, val updatedAt: String, val revision: Long,
    val titleOrigin: String, val titleRecordId: String?,
) {
    fun domain() = Conversation(id, title, updatedAt, revision, TitleOrigin.valueOf(titleOrigin), titleRecordId)
}

@Entity(tableName = "conversation_turns", indices = [Index("conversationId")], foreignKeys = [
    ForeignKey(entity = ConversationEntity::class, parentColumns = ["id"], childColumns = ["conversationId"], onDelete = ForeignKey.CASCADE),
    ForeignKey(entity = RecordEntity::class, parentColumns = ["id"], childColumns = ["recordId"], onDelete = ForeignKey.CASCADE),
])
data class ConversationTurnEntity(@PrimaryKey val recordId: String, val conversationId: String)

private const val VISIBLE_THREADS = """SELECT c.* FROM conversations c WHERE NOT EXISTS
    (SELECT 1 FROM deletion_markers m WHERE m.type = 'conversation' AND m.id = c.id)
    AND EXISTS (SELECT 1 FROM conversation_turns t WHERE t.conversationId = c.id AND NOT EXISTS
    (SELECT 1 FROM deletion_markers m WHERE m.type = 'record' AND m.id = t.recordId))"""

@Dao
interface ConversationDao {
    @Query(VISIBLE_THREADS + " ORDER BY c.rowid") fun visible(): List<ConversationEntity>
    @Query(VISIBLE_THREADS + " AND c.id = :id") fun visible(id: String): ConversationEntity?
    @Query("SELECT * FROM conversation_turns WHERE recordId = :id") fun membership(id: String): ConversationTurnEntity?
    @Query("""SELECT r.* FROM conversation_turns t JOIN records r ON r.id = t.recordId
        WHERE t.conversationId = :id AND NOT EXISTS (SELECT 1 FROM deletion_markers m
        WHERE (m.type = 'record' AND m.id = r.id) OR (m.type = 'conversation' AND m.id = t.conversationId))
        ORDER BY r.rowid""") fun records(id: String): List<RecordEntity>
    @Upsert fun put(row: ConversationEntity)
    @Insert fun attach(row: ConversationTurnEntity)
    @Query("DELETE FROM conversations WHERE id = :id") fun delete(id: String)
}
