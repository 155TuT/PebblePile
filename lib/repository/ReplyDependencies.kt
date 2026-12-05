package com.pebblepile.android.repository

import com.pebblepile.android.model.NoteReply
import com.pebblepile.android.model.SourceRef

/** A later reply may have consumed a candidate produced by an earlier reply. */
internal class ReplyDependencies(replies: Map<String, NoteReply>) {
    private val readers = buildMap<SourceRef, MutableList<Pair<String, SourceRef>>> {
        for ((recordId, reply) in replies) {
            for (source in reply.historySources.orEmpty()) {
                getOrPut(source) { mutableListOf() }.add(recordId to reply.source)
            }
        }
    }

    fun downstream(sources: Collection<SourceRef>): Set<String> {
        val affected = linkedSetOf<String>()
        val pending = ArrayDeque(sources)
        while (pending.isNotEmpty()) {
            for ((recordId, next) in readers[pending.removeFirst()].orEmpty()) {
                if (affected.add(recordId)) pending.addLast(next)
            }
        }
        return affected
    }
}
