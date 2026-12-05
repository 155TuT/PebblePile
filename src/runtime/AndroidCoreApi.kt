package com.pebblepile.android

import android.content.Context
import com.pebblepile.android.algorithm.CaptureMetadata
import com.pebblepile.android.db.RoomStore
import com.pebblepile.android.model.ApiReceipt
import com.pebblepile.android.model.CoreTask
import com.pebblepile.android.model.DeleteRequest
import com.pebblepile.android.model.SourceRef
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import com.pebblepile.android.repository.CoreRepository
import com.pebblepile.android.service.CoreApi
import com.pebblepile.android.service.LocalCoreApi
import com.pebblepile.android.service.NoteResponder

/** Connect the local core to Room change notifications and WorkManager. */
class AndroidCoreApi internal constructor(
    repository: CoreRepository,
    onQueued: (CoreTask, Boolean) -> Unit = { _, _ -> },
    private val revisions: ((List<String>) -> Flow<List<Long>>)? = null,
    private val detailChanges: ((String) -> Flow<Unit>)? = null,
    private val libraryChanges: (() -> Flow<Unit>)? = null,
    private val responder: NoteResponder? = null,
    onTurnSaved: (String, SourceRef) -> Unit = { _, _ -> },
    attachmentDestination: () -> String? = { null },
    private val local: LocalCoreApi = LocalCoreApi(
        onTaskQueued = onQueued, repository = repository,
        requiresBackgroundProcessing = CaptureMetadata::usesBundledScene, onTurnSaved = onTurnSaved,
        attachmentDestination = attachmentDestination,
    ),
) : CoreApi by local {
    constructor(context: Context) : this(
        RoomStore.repository(context),
        (context.applicationContext as PebblePileApplication).taskRuntime::enqueue,
        RoomStore.database(context).taskDao()::observedRevisions,
        { id -> RoomStore.database(context).recordDao().observeDetailRevision(id).distinctUntilChanged().map { Unit } },
        { RoomStore.database(context).libraryDao().observeRevision().distinctUntilChanged().map { Unit } },
        NoteResponder(RoomStore.repository(context), ModelConnectionStore(context)::session,
            onTaskQueued = { (context.applicationContext as PebblePileApplication).taskRuntime.enqueue(it, false) }),
        { id, source -> TurnWorker.enqueue(context, id, source) },
        ModelConnectionStore(context)::attachmentDestination,
    )

    override suspend fun requestNoteReply(recordId: String): String? = responder?.respond(recordId)
    internal suspend fun resumeTurn(id: String, source: SourceRef) = responder?.respond(id, source)

    override fun deleteMemory(request: DeleteRequest): ApiReceipt = local.deleteMemory(request).also {
        if (it.success || it.reason == "TARGET_DELETED") RecordEditDrafts.forget(request.target)
    }

    override fun observeRecordChanges(recordId: String): Flow<Unit> = detailChanges?.invoke(recordId) ?: flowOf(Unit)

    override fun observeLibraryChanges(): Flow<Unit> = libraryChanges?.invoke() ?: flowOf(Unit)

    override fun observeTasks(ids: List<String>): Flow<List<CoreTask>> =
        (revisions?.invoke(ids) ?: flowOf(emptyList())).distinctUntilChanged().map {
            ids.mapNotNull(::getTask)
        }.flowOn(Dispatchers.IO)
}
