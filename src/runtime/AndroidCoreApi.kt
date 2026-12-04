package com.pebblepile.android

import android.content.Context
import com.pebblepile.android.algorithm.CaptureMetadata
import com.pebblepile.android.db.RoomStore
import com.pebblepile.android.model.CoreTask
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
) : CoreApi by LocalCoreApi(
    onTaskQueued = onQueued,
    repository = repository,
    requiresBackgroundProcessing = CaptureMetadata::usesBundledScene,
) {
    constructor(context: Context) : this(
        RoomStore.repository(context),
        (context.applicationContext as PebblePileApplication).taskRuntime::enqueue,
        RoomStore.database(context).taskDao()::observedRevisions,
        { id -> RoomStore.database(context).recordDao().observeDetailRevision(id).distinctUntilChanged().map { Unit } },
        { RoomStore.database(context).recordDao().observeVisibleRevisions().distinctUntilChanged().map { Unit } },
        NoteResponder(RoomStore.repository(context), ModelConnectionStore(context)::session,
            { PebbleSettingsStore(context).load().autoOrganize }),
    )

    override suspend fun requestNoteReply(recordId: String): String? = responder?.respond(recordId)

    override fun observeRecordChanges(recordId: String): Flow<Unit> = detailChanges?.invoke(recordId) ?: flowOf(Unit)

    override fun observeLibraryChanges(): Flow<Unit> = libraryChanges?.invoke() ?: flowOf(Unit)

    override fun observeTasks(ids: List<String>): Flow<List<CoreTask>> =
        (revisions?.invoke(ids) ?: flowOf(emptyList())).distinctUntilChanged().map {
            ids.mapNotNull(::getTask)
        }.flowOn(Dispatchers.IO)
}
