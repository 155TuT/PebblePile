package com.pebblepile.android.algorithm

import com.pebblepile.android.model.PebbleRecord
import com.pebblepile.android.model.TagReviewState
import com.pebblepile.android.model.captureInstant
import java.util.Locale

data class RelatedNote(val recordId: String, val title: String, val reason: String)

/** Built once per visible notebook snapshot. No field from this index enters a model request. */
class RelatedNoteIndex(records: List<PebbleRecord>) {
    private enum class Kind { TOPIC, PERSON, PHRASE }
    private data class Term(val kind: Kind, val text: String)
    private data class Signal(val label: String, val priority: Int)
    private data class Reason(val rank: Int, val specificity: Int, val label: String)
    private data class Match(val id: String, val reason: Reason, val strongSignals: Int)

    private val notes = records.associateBy { it.id }
    private val newest = records.sortedByDescending { captureInstant(it.capturedAt) }
        .mapIndexed { i, record -> record.id to i }.toMap()
    private val signals = notes.mapValues { (_, record) -> signalsOf(record) }
    private val posting = buildMap<Term, MutableList<String>> {
        for ((id, terms) in signals) for (key in terms.keys) getOrPut(key) { mutableListOf() }.add(id)
    }

    fun forRecord(id: String): List<RelatedNote> {
        val position = newest[id] ?: return emptyList()
        val available = notes.size - position
        val matchesById = mutableMapOf<String, Match>()
        val order = compareByDescending<Reason> { it.rank }.thenByDescending { it.specificity }.thenBy { it.label }
        for ((term, own) in signals[id].orEmpty()) {
            val matches = posting.getValue(term)
            if (matches.size < 2) continue
            val frequency = if (term.kind == Kind.PHRASE) matches.count { newest.getValue(it) >= position } else 0
            if (frequency > maxOf(2, available / 2)) continue
            for (other in matches) {
                if (newest.getValue(other) <= position) continue
                val peer = signals.getValue(other).getValue(term)
                val rank = if (own.priority == 4 && peer.priority == 4) 5 else maxOf(own.priority, peer.priority)
                val label = when (rank) {
                    5 -> "共同主题 · ${own.label}（两篇均已确认）"
                    4 -> "共同主题 · ${own.label}（一篇已确认）"
                    3 -> "共同提到 · @${own.label}"
                    2 -> "共同主题 · ${own.label}"
                    else -> "两篇笔记都写到 · ${own.label}"
                }
                // Among lexical overlaps prefer a rarer phrase, then a longer excerpt.
                val specificity = if (rank == 1) (available - frequency).coerceAtMost(1000) * 40 + term.text.length else 0
                val reason = Reason(rank, specificity, label)
                val previous = matchesById[other]
                val best = if (previous == null || order.compare(reason, previous.reason) < 0) reason else previous.reason
                matchesById[other] = Match(other, best, (previous?.strongSignals ?: 0) + if (rank >= 2) 1 else 0)
            }
        }
        return matchesById.values
            .sortedWith(compareByDescending<Match> { it.reason.rank }.thenByDescending { it.strongSignals }
                .thenByDescending { it.reason.specificity }.thenBy { newest[it.id] })
            .take(2).map { candidate ->
                val record = notes.getValue(candidate.id)
                val title = record.title.ifBlank { NotebookIntelligence.head(record.rawText.trim(), 32) }
                    .replace(whitespace, " ")
                RelatedNote(record.id, title, candidate.reason.label)
            }
    }

    private fun signalsOf(record: PebbleRecord): Map<Term, Signal> = buildMap {
        val excluded = record.tags.filter { it.excluded }.flatMap { listOf(it.name, it.sourceQuote) }.filter { it.isNotBlank() }.toSet()
        fun add(kind: Kind, label: String, rank: Int) {
            if (label.isBlank() || excluded.any { it.equals(label, ignoreCase = true) }) return
            val key = Term(kind, label.lowercase(Locale.ROOT))
            if ((get(key)?.priority ?: 0) < rank) put(key, Signal(label, rank))
        }
        for (tag in record.tags) {
            if (!tag.excluded && tag.sourceQuote.isNotBlank() &&
                (tag.sourceRef != null || record.rawText.contains(tag.sourceQuote))) {
                add(Kind.TOPIC, tag.name, if (tag.reviewState == TagReviewState.CONFIRMED) 4 else 2)
            }
        }
        record.people.forEach { add(Kind.PERSON, it, 3) }
        // Bound text indexing independently of note length. Replace excluded evidence before finding overlaps.
        var sample = NotebookIntelligence.head(record.rawText, 512)
        for (omitted in excluded.sortedByDescending(String::length)) sample = sample.replace(omitted, " ", ignoreCase = true)
        for (tag in hashTopic.findAll(sample)) add(Kind.TOPIC, tag.groupValues[1], 2)
        sample = delimiters.replace(sample.replace(mentionOrLink, " "), " ")
        val lexicalLimit = size + 96
        for (match in words.findAll(sample)) {
            if (size >= lexicalLimit) break
            val word = match.value
            if (word.first() in 'A'..'Z' || word.first() in 'a'..'z') {
                if (word.lowercase(Locale.ROOT) !in commonWords) add(Kind.PHRASE, word, 1)
            } else if (word.length == 2) {
                add(Kind.PHRASE, word, 1)
            } else {
                for (length in 3..minOf(word.length, 6)) {
                    for (start in 0..word.length - length) {
                        if (size >= lexicalLimit) break
                        add(Kind.PHRASE, word.substring(start, start + length), 1)
                    }
                }
            }
        }
    }

    private companion object {
        val whitespace = Regex("""\s+""")
        val hashTopic = Regex("""(?<![\p{L}\p{N}])#([\p{L}\p{N}_]{2,24})""")
        val mentionOrLink = Regex("""https?://\S+|[\w.+-]+@[\w.-]+|[@#][\p{L}\p{N}_]+""")
        val words = Regex("""[\u3400-\u9fff]{2,}|[A-Za-z][A-Za-z'-]{2,23}""")
        val delimiters = Regex("今天|明天|昨天|周末|这次|上次|下次|记录|笔记|准备|安排|已经|需要|可以|应该|还是|记得|然后|一起|我们|他们|自己|一个|一下|[的了和在是也很去把将]")
        val commonWords = setOf("the", "this", "that", "with", "for", "and", "from", "was", "are", "have",
            "will", "has", "would", "note", "today", "tomorrow", "about", "into", "some", "then")
    }
}
