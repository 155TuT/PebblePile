package com.pebblepile.android.db

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import com.pebblepile.android.model.NoteAttachment

@Entity(tableName = "note_attachments", indices = [Index("recordId")])
data class NoteAttachmentEntity(@PrimaryKey val id: String, val name: String, val mimeType: String,
                                val sizeBytes: Long, val sha256: String, val recordId: String? = null) {
    fun metadata() = NoteAttachment(id, name, mimeType, sizeBytes)
}

@Dao
interface NoteAttachmentDao {
    @Insert fun insert(row: NoteAttachmentEntity)
    @Query("SELECT * FROM note_attachments WHERE id = :id") fun get(id: String): NoteAttachmentEntity?
    @Query("""SELECT a.* FROM note_attachments a WHERE a.id = :id AND NOT EXISTS
        (SELECT 1 FROM deletion_markers m WHERE m.type = 'record' AND m.id = a.recordId)""")
    fun visible(id: String): NoteAttachmentEntity?
    @Query("UPDATE note_attachments SET recordId = :recordId WHERE id = :id AND recordId IS NULL")
    fun claim(id: String, recordId: String): Int
    @Query("SELECT id FROM note_attachments WHERE recordId = :recordId") fun owned(recordId: String): List<String>
    @Query("SELECT id FROM note_attachments WHERE recordId IS NULL") fun pending(): List<String>
    @Query("DELETE FROM note_attachments WHERE recordId = :recordId") fun removeOwned(recordId: String)
    @Query("DELETE FROM note_attachments WHERE id = :id AND recordId IS NULL") fun discard(id: String): Int
}
