package com.pebblepile.android.db

import com.pebblepile.android.model.CoreTask
import com.pebblepile.android.model.TaskState
import com.pebblepile.android.repository.DeletionObject
import com.pebblepile.android.repository.DeletionItem
import com.pebblepile.scheduler.TaskStage
import com.pebblepile.scheduler.TaskJob
import com.pebblepile.scheduler.TaskStatus
import java.time.Instant

/** Only IDs and revisions survive this scan. Both the preview and confirmation sign these dependencies. */
internal fun checkpointDependencies(database: PebbleDatabase): Map<DeletionObject, Set<DeletionItem>> {
    val dependencies = mutableMapOf<DeletionObject, MutableSet<DeletionItem>>()
    val dao = database.schedulerDao()
    var after: String? = null
    while (true) {
        val rows = dao.nextSnapshots(after)
        if (rows.isEmpty()) return dependencies
        for (row in rows) {
            val job = checkNotNull(DbJson.decode<TaskJob>(row.snapshotJson))
            val inputs = mutableSetOf<DeletionObject>()
            for ((stage, output) in job.checkpoints.entries.sortedBy { it.key.sequence }) {
                output.conditionRecordId?.let { inputs += DeletionObject("record", it) }
                for (source in output.inputSources.orEmpty()) {
                    inputs += DeletionObject("record", source.recordId)
                    inputs += DeletionObject("source_version", source.sourceId, source.sourceVersion)
                    inputs += DeletionObject("record_source", source.sourceId, source.sourceVersion, job.recordId)
                }
                val result = DeletionItem(DeletionObject("task_result", job.jobId, stage.sequence.toLong(), job.recordId), job.leaseToken)
                // A later stage also depends on the inputs used by all earlier checkpoints.
                for (input in inputs) dependencies.getOrPut(input) { mutableSetOf() }.add(result)
            }
        }
        after = rows.last().jobId
    }
}

internal fun invalidateDietCheckpoints(database: PebbleDatabase, results: Set<DeletionItem>): Set<String> {
    val dao = database.schedulerDao()
    val byJob = results.filter { it.ref.type == "task_result" }.groupBy { it.ref.id }
    for ((id, lost) in byJob) {
        val row = checkNotNull(dao.get(id))
        val job = checkNotNull(DbJson.decode<TaskJob>(row.snapshotJson))
        val firstSequence = lost.minOf { requireNotNull(it.ref.version) }
        val firstLost = TaskStage.entries.single { it.sequence.toLong() == firstSequence }
        val taskRow = checkNotNull(database.taskDao().get(job.jobId))
        val task = checkNotNull(DbJson.decode<CoreTask>(taskRow.taskJson))
        val retained = job.checkpoints.filterKeys { it.sequence < firstLost.sequence }
        val last = retained.maxByOrNull { it.key.sequence }
        val state = if (task.state == TaskState.CANCELLED) TaskState.CANCELLED else TaskState.STALE
        val now = Instant.now()
        val clean = job.copy(
            status = TaskStatus.valueOf(state.name), currentStage = firstLost, checkpoints = retained,
            decisionId = null, evidenceRefs = emptyList(), waitingReason = null, retryable = false,
            leaseToken = job.leaseToken + 1, leaseUntil = 0, updatedAt = now.toEpochMilli(),
        )
        dao.put(row.copy(snapshotJson = DbJson.encode(clean)))
        val phase = last?.key?.name?.lowercase()
        val updated = task.copy(state = state, phase = phase, waitReason = null, revision = task.revision + 1)
        database.taskDao().put(taskRow.copy(taskJson = DbJson.encode(updated), state = state.name, revision = updated.revision))
        if (last == null) {
            database.checkpointDao().remove(job.jobId)
        } else {
            database.checkpointDao().put(TaskCheckpointEntity(job.jobId, requireNotNull(phase),
                DbJson.encode(last.value), now.toString()))
        }
    }
    return byJob.keys
}
