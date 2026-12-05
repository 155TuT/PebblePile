package com.pebblepile.android.algorithm

import com.pebblepile.android.model.PebbleRecord
import com.pebblepile.android.model.ProfileClaim
import com.pebblepile.android.model.ClaimEvidence
import com.pebblepile.android.model.RecordTag
import com.pebblepile.android.model.SourceRef
import com.pebblepile.android.model.TagReviewState
import com.pebblepile.android.model.captureInstant
import java.time.Instant
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeParseException
import kotlin.math.roundToInt

data class HistoryEntry(
    val id: String, val source: SourceRef, val date: String, val text: String,
    val topics: List<String>, val origin: String,
    val confirmedTopics: List<String> = emptyList(),
)

data class ProfileQuote(val source: SourceRef, val quote: String)
data class ProfileSignal(
    val dimension: String, val scope: String, val direction: String, val name: String,
    val status: String, val score: Int, val evidence: List<ProfileQuote>,
    /** Include counterevidence and exclusion/withdrawal records in publication dependencies. */
    val sources: List<SourceRef>,
    val mechanism: String? = null, val alternative: String? = null,
)

/** Deterministic evidence policy shared by local capture, model output validation and profile readout. */
internal object ProfileMemory {
    fun tagId(recordId: String, source: SourceRef, claim: ProfileClaim): String {
        // Length-prefix the user/model-defined keys so punctuation inside either key stays unambiguous.
        return "$recordId:profile:v${source.sourceVersion}:${claim.dimension.length}:${claim.dimension}:${claim.scope.length}:${claim.scope}:${claim.direction}"
    }
    private val preference = Regex("喜欢|偏好|倾向|愿意|不想|希望|更爱|讨厌|受不了|更愿|习惯|最好先|请先|以后.{0,8}(?:先|给我|别)")
    private val choice = Regex("选了|去了|试了|用了|改成|改用|换成|打印|记下|关掉|先看|只看|直接看|跳过|列成|列出|圈出|还是选|特意|宁可|宁愿")
    private val negative = Regex("不(?:再)?(?:喜欢|希望|想|倾向|偏好|愿)|讨厌|受不了|不合适|不满意|太吵|别再")
    private val hypothetical = Regex("假如|假设|要是|如果我|会不会|打算|准备试|计划试|没试过|还没试|不一定|未必")
    private val withdrawal = Regex("不再喜欢|不再偏好|不再倾向|收回|撤回|取消.{0,8}偏好")
    private val attribution = Regex("(室友|同事|同学|同桌|朋友|家人|队友|别人|[他她]们?|妈妈|爸爸|小[\\p{IsHan}]{1,2})(说|觉得|喜欢|偏好|想要|希望|的习惯|更|选了|试了|用了|习惯|先看)|(?:转发|转述|摘录|原话|助手说|模型说|AI说)")
    private val quoted = Regex("[「」『』“”\"《》]")
    private val nonObservation = Regex("不是说|不是我|并非我|不能说明|没(?:有)?(?:选|去|试|用|看|打[印开]|做|说)|(?:让|叫|要求|命令|拜托)我|被要求|只是帮|替别人|并不代表|不讨厌|不反感")
    private val otherSubject = Regex("^(?:今天|昨天|刚才|刚刚|这次|周末|工作日|[，, ])*(?:他|她|别人|室友|同事|朋友|队友|老师|助手|妈妈|爸爸|小[\\p{IsHan}]{1,2})")
    private val firstPersonOmitted = Regex("^(?:今天|昨天|刚才|刚刚|这次|周末|工作日|考试周|加班时|开会时|复习时|[，, ])*(?:把|选了|试了|用了|改成|改用|打印|先看|直接看|跳过|列出|宁可|宁愿|以后|请|收回|撤回)")
    private val sentences = Regex("[^。！？!?；;\n]+[。！？!?；;]*")
    private val scopeWords = listOf("考试周", "工作日", "周末", "下雨天", "加班时", "开会时", "复习时", "汇报时", "赶时间", "第一次", "时间紧")

    // name an actionable concept; new concepts can also arrive from the API or a user edit.
    private val concepts = linkedMapOf(
        "沟通·先看结论" to Regex("先.{0,4}结论|先.{0,4}重点|直接.{0,3}重点|结论.{0,4}(最前|前面|开头)"),
        "协作·先看样例" to Regex("样例|示例|例子|样稿"),
        "计划·拆成步骤" to Regex("清单|拆成.{0,4}步|分步|逐项|列出步骤"),
        "学习·安静环境" to Regex("安静|静音区|单人自习|无人打扰"),
        "学习·纸本阅读" to Regex("纸质|纸本|印出来|打印"),
        "社交·与人结伴" to Regex("结伴|一起自习"),
        "出行·减少换乘" to Regex("少换乘|直达"),
        "出行·骑车" to Regex("骑车|单车"),
        "饮食·省事" to Regex("省事|免洗锅|不用洗锅"),
        "工作·线上会议" to Regex("线上会议|线上开会|视频开会"),
        "运动·游泳" to Regex("游泳"),
    )

    fun foreign(origin: String) = origin.lowercase() in setOf("android_share", "share", "assistant", "import", "model_reply",
        "assistant_response", "model", "转存", "助手", "分享导入", "模型回应", "助手回应")

    private fun valid(value: String, max: Int) = value.isNotBlank() &&
        value.codePointCount(0, value.length) <= max && value.none(Char::isISOControl)

    private fun ownedSentence(raw: String, quote: String): String? {
        // Require the complete local clause to distinguish "我选了" from 他问“我选了…吗”.
        if (raw.indexOf(quote) != raw.lastIndexOf(quote)) return null
        val start = raw.indexOf(quote)
        if (start < 0) return null
        val sentence = sentences.findAll(raw).firstOrNull { start in it.range && start + quote.length - 1 in it.range } ?: return null
        val body = sentence.value.trim()
        if (quoted.containsMatchIn(body) || attribution.containsMatchIn(body) || hypothetical.containsMatchIn(body) ||
            nonObservation.containsMatchIn(body) || otherSubject.containsMatchIn(body) ||
            '?' in body || '？' in body || body.startsWith("如果") || body.startsWith("要是") ||
            ("我" !in body && !firstPersonOmitted.containsMatchIn(body))) return null
        val before = raw.take(start)
        if (listOf('“' to '”', '「' to '」', '『' to '』').any { (open, close) -> before.lastIndexOf(open) > before.lastIndexOf(close) } ||
            before.count { it == '"' } % 2 != 0) return null
        // A model cannot promote a quote by stripping off surrounding negation or its speaker.
        if (body.trimEnd('。','！','!','；',';').trim() != quote.trimEnd('。','！','!','；',';').trim()) return null
        return body
    }

    fun validateClaim(raw: String, quote: String, origin: String, claim: ProfileClaim): ProfileClaim? {
        if (foreign(origin) || !valid(claim.dimension, 32) || !valid(claim.scope, 48) ||
            claim.direction !in setOf("prefer", "avoid", "neutral") ||
            claim.basis !in setOf("explicit", "behavior", "hypothesis", "withdrawal")) return null
        // A cross-episode proposition is never upgraded by the direct-statement recognizer.
        if (claim.mechanism != null) return if (claim.direction != "neutral" && claim.basis != "withdrawal")
            claim.copy(basis = "hypothesis") else null
        val body = ownedSentence(raw, quote) ?: return null
        val withdrawn = withdrawal.containsMatchIn(body)
        val target = concepts[claim.dimension]
        if (withdrawn) return if (claim.basis == "withdrawal" && claim.direction == "neutral" &&
            (target?.containsMatchIn(body) ?: (claim.dimension.substringAfterLast('·') in body))) claim else null
        if (claim.direction == "neutral" || claim.basis == "withdrawal") return null
        val explicit = preference.containsMatchIn(body) && ("我" in body || body.startsWith("请") || body.startsWith("以后"))
        val acted = choice.containsMatchIn(body)
        val groundedConcept = target?.containsMatchIn(body) ?: (claim.dimension.substringAfterLast('·') in body)
        if (groundedConcept && explicit &&
            (claim.direction == "avoid") != negative.containsMatchIn(body)) return null
        if (claim.scope != "一般" && !claim.scope.split("、").all { it.isNotBlank() && it in body }) return claim.copy(basis = "hypothesis")
        val basis = when (claim.basis) {
            "explicit" -> if (explicit && groundedConcept) "explicit" else if (acted) "behavior" else "hypothesis"
            "behavior" -> if (acted) "behavior" else "hypothesis"
            else -> "hypothesis"
        }
        return claim.copy(basis = basis)
    }

    private val experience = Regex("我.{0,40}(?:把|选|改用|试过|总会|每次|会先|宁愿|宁可)|" +
        "(?:留|切|记|抄|录|做|做完|测|量|核对|算|搬|走|排|拆|拼|贴|拍|收|翻|刻|调|换|写|穿|看|找|用|买|比|画|读|听|跑|验|练|试|打磨|保留|取消)(?:了|过|完)|" +
        "每次.{0,24}(?:先|才|都|就)")
    // A completed action can have an unseen verb. Require the writer to be the actor, an aspect marker,
    // a quantity and an action measure; an inventory such as “我有三份资料” carries no such evidence.
    private val completedQuantity = Regex("我[^。！？!?；;]{0,52}[\\p{IsHan}](?:了|过)[一二两三四五六七八九十几数百千0-9]+(?:遍|次|回|下|趟|轮|圈|场)")
    private val otherActor = Regex("我(?:的)?(?:朋友|室友|同事|家人|队友|妈妈|爸爸|老师)(?:自己|先|把|拿|又|用|去|做|试|选)|我(?:看到|看见|听见|听说|记得)(?:他|她|别人|同事|室友|老师|机器)")
    private val plannedAction = Regex("(?:打算|准备|计划|想|希望|考虑|可能会)(?:先|去|要)?(?:试|选|改|把|去|用|看|做)|从来没|还没有|从未|想象|设想|梦见")
    private fun actualExperience(body: String) = !plannedAction.containsMatchIn(body) && !otherActor.containsMatchIn(body) &&
        (choice.containsMatchIn(body) || experience.containsMatchIn(body) || completedQuantity.containsMatchIn(body))

    private data class Clause(val start: Int, val end: Int, val body: String)
    private val pieces = Regex("[^，,。！？!?；;：:\\n\\r]+")
    private val reporter = Regex("(?:说|问|念道|写道|提到|转述|写着|原话)(?:是)?$")
    private val third = Regex("^(?:可|但|后来|当时|而)?(?:他|她|别人|室友|同事|朋友|家人|队友|老师|助手|模型|对方|师傅|妈妈|爸爸|我(?:的)?(?:朋友|室友|同事|家人|队友|老师|师傅)|小[\\p{IsHan}]{1,2}(?:说|先|把|在|又|试))")
    private val displaced = Regex("(?:叫|让|请|要求|指派|命令|委托|拜托)我|我(?:叫|让|请|要求|委托|拜托)(?:他|她|别人|同事|朋友|老师)|替(?:别人|他|她|朋友|同事)|代(?:办|做|领|选)|被迫|不得不|我(?:帮|替)[^，。；]{1,8}(?:去|做|选|领|拿|处理)")
    private val irreal = Regex("假使|假如|假设|如果|要是|或许|也许|未必|没|未曾|从未|并未|尚未|未能|不曾|打算|计划|想象|梦见|准备(?:去|做|试)|本来想|并不(?:是|代表)|不代表|不是说")
    private val future = Regex("^(?:明(?:天|晚)|下周|下次|将来|以后|等到|我(?:明天|下周|下次|将来|以后|准备|想要|要去|想(?:明|下|先|去)|希望))")
    private val static = Regex("^(?:(?:现在|目前|当时|那天|昨天|今天|上周|昨晚|那次|原来|从前|之前|后来|这次|已经|刚好|刚|我|自己|也|其实|就|更|都|一直|又|才|只|总|仍|还是|以前))*" +
        "(?:今年|是|属于|叫做|名叫|住在|有(?:[\\d一二三两四五六七八九十几]+[岁个张份只本台块种]|一[把辆间])|喜欢|偏爱|偏好|讨厌|希望|想要|需要|愿意|觉得|认为|知道|看见他|听说|听别人|在(?:家|学校|办公室|车站|楼下|教室)[里。！]?$)")
    private val firstSubject = Regex("(?:^|当时|那时|回去后|以后|之后|那天|上周|昨晚|昨天|今天|今早|后来|起初|结果|于是|接着|当晚|而|但|可是|其实|换成|轮到|才)(?:是)?我(?!的|们)")
    private val completed = Regex("[\\p{IsHan}]{1,6}(?:了|过)(?:[^了过]|$)|(?:我|自己|当时|那时|昨晚|昨天|今天|上周|刚才|后来|正在|已经).{0,28}(?:正在|动手|亲自|终于|才得以|做到|做完|完成|留到|用上|试成)|" +
        "^(?:正在|随即|随手|继续|后来又|然后又|当场|当晚|昨晚|上周|那天|次日|昨天|今早).{1,36}(?:到|好|完|出|成|回|起来|下来|一遍|一次)")
    private val nominalFact = Regex("(?:岁|岁半|周年)(?:了|整|多)?$|^我的.{0,28}(?:是|在|叫|有)")
    private val continuation = Regex("^(?:又|再|随后|接着|然后|于是|才|就|便|仍|沿|把|在|隔着|一直|后来|一边|动手|继续|为此|用|趁|从|按|照着|随手|随即|还|先|终于|当场|转而|顺手)")
    private val speechMarks = Regex("[「」『』“”\"]")

    private fun frameBlocked(body: String) = hypothetical.containsMatchIn(body) || irreal.containsMatchIn(body) ||
        future.containsMatchIn(body) || displaced.containsMatchIn(body) || nonObservation.containsMatchIn(body) ||
        plannedAction.containsMatchIn(body)

    /** Accept a continuous, verbatim, complete clause or adjacent clauses. Resolve an omitted subject
     * only inside the same material, and persist the restored lead-in only if the reader actually saw it. */
    fun witness(raw: String, quote: String, visible: List<String>): String? {
        if (quote.isBlank() || quote.codePointCount(0, quote.length) > 200 || quote.any { it.isISOControl() && it !in "\n\r\t" } ||
            visible.none { quote in it }) return null
        val start = raw.indexOf(quote)
        if (start < 0 || start != raw.lastIndexOf(quote)) return null
        val stop = start + quote.length
        val segments = pieces.findAll(raw).mapNotNull { match ->
            val body = match.value.trim()
            if (body.isEmpty()) null else {
                val begin = match.range.first + match.value.indexOf(body)
                Clause(begin, begin + body.length, body)
            }
        }.toList()
        val selected = segments.filter { it.end > start && it.start < stop }
        val first = selected.firstOrNull() ?: return null
        if (start > first.start || stop < selected.last().end) return null
        val markerAfter = raw.getOrNull(selected.last().end)
        if ('？' in quote || '?' in quote || markerAfter == '？' || markerAfter == '?') return null
        fun withinQuote(pos: Int): Boolean {
            val before = raw.take(pos)
            return before.count { it == '"' } % 2 != 0 ||
                listOf('“' to '”','「' to '」','『' to '』').any { (a,b) -> before.lastIndexOf(a) > before.lastIndexOf(b) }
        }
        val previous = segments.lastOrNull { it.end <= start }
        val gap = previous?.let { raw.substring(it.end, first.start) }.orEmpty()
        val joined = previous != null && '\n' !in gap && '\r' !in gap && '？' !in gap && '?' !in gap
        if (joined && previous != null && (reporter.containsMatchIn(previous.body) ||
                (gap.none { it in "。！!" } && frameBlocked(previous.body)))) return null
        var self = false
        var thirdParty = joined && previous != null && third.containsMatchIn(previous.body)
        var includeFrom = start
        var observed = false
        var indirect = joined && previous != null && frameBlocked(previous.body)
        for ((index, part) in selected.withIndex()) {
            val body = part.body
            if (frameBlocked(body)) return null
            if (withinQuote(part.start) || speechMarks.containsMatchIn(body) || third.containsMatchIn(body) ||
                otherActor.containsMatchIn(body) || attribution.containsMatchIn(body)) {
                self = false
                thirdParty = true
                indirect = reporter.containsMatchIn(body)
                continue
            }
            val explicit = firstSubject.containsMatchIn(body) ||
                Regex("^[^我]{1,18}(?:时|后|前|里|上)我").containsMatchIn(body)
            if (indirect && !explicit) continue
            if (explicit) {
                if (indirect && index > 0 && reporter.containsMatchIn(selected[index-1].body)) continue
                self = true
                thirdParty = false
                indirect = false
            } else if (!self && !thirdParty && index == 0) {
                if (joined && previous != null && firstSubject.containsMatchIn(previous.body) &&
                    !withinQuote(previous.start) && !speechMarks.containsMatchIn(previous.body) && !frameBlocked(previous.body) &&
                    !third.containsMatchIn(previous.body) && !reporter.containsMatchIn(previous.body) &&
                    continuation.containsMatchIn(body)) {
                    self = true
                    includeFrom = previous.start
                } else self = firstPersonOmitted.containsMatchIn(body) && completed.containsMatchIn(body) &&
                    (!joined || previous?.body in setOf("昨天","今天","昨晚","刚才","那天","当时","这次"))
            } else if (!continuation.containsMatchIn(body)) {
                self = false
            }
            if (self && !static.containsMatchIn(body) && !nominalFact.containsMatchIn(body) &&
                (actualExperience(body) || completed.containsMatchIn(body))) observed = true
        }
        if (!observed) return null
        val result = raw.substring(includeFrom, stop)
        return result.takeIf { it.codePointCount(0, it.length) <= 200 && visible.any { sent -> it in sent } }
    }

    /** Check the original stored sentence even when only an excerpt was sent to the reader. */
    private fun liveReference(
        evidence: ClaimEvidence, claim: ProfileClaim, older: PebbleRecord?, currentQuote: String,
    ): Boolean {
        if (older == null || older.bodySource != evidence.source || foreign(older.captureMethod) ||
            eventText(evidence.quote) == eventText(currentQuote)) return false
        if (witness(older.rawText, evidence.quote, listOf(evidence.quote)) != evidence.quote) return false
        return older.tags.none {
            it.sourceRef == evidence.source && it.profile?.dimension == claim.dimension && it.profile.scope == claim.scope &&
                (it.excluded || it.userReviewed && it.reviewState != TagReviewState.CONFIRMED)
        }
    }

    private fun eventText(s: String) = s.trim().replace(Regex("[\\s。！？!?；;]+"), "")

    private fun validMechanism(claim: ProfileClaim): Boolean {
        val links = claim.historyEvidence.orEmpty()
        return claim.mechanism?.let { valid(it, 160) } == true && claim.direction != "neutral" &&
            (claim.alternative == null || valid(claim.alternative, 160) && claim.alternative != claim.mechanism) &&
            links.size in 1..3 && links.distinctBy { it.source.sourceId }.size == links.size &&
            links.distinctBy { eventText(it.quote) }.size == links.size
    }

    fun groundMechanism(
        claim: ProfileClaim, recordId: String, source: SourceRef, raw: String, quote: String,
        shown: NoteContext?, prior: List<PebbleRecord>,
    ): ProfileClaim? {
        if (claim.mechanism == null && claim.alternative == null && claim.historyEvidence.isNullOrEmpty()) return claim
        val proposed = claim.historyEvidence.orEmpty()
        if (shown == null || foreign(shown.captureMethod) || claim.mechanism?.let { valid(it, 160) } != true ||
            claim.alternative?.let { !valid(it, 160) || it == claim.mechanism } == true || proposed.size !in 1..3 ||
            witness(raw, quote, listOf(shown.note)) != quote) return null
        val sources = prior.associateBy { it.bodySource }
        val cardQuotes = (shown.profile + shown.tentative).flatMap { it.evidence }
        val verified = proposed.mapNotNull { link ->
            val older = sources[link.source] ?: return@mapNotNull null
            if (link.source.sourceId == source.sourceId || older.id == recordId || older.rawText.trim() == raw.trim()) return@mapNotNull null
            val material = shown.history.filter { it.source == link.source && it.id == older.id && !foreign(it.origin) }.map { it.text } +
                cardQuotes.filter { it.source == link.source }.map { it.quote }
            val restored = witness(older.rawText, link.quote, material) ?: return@mapNotNull null
            link.copy(quote = restored).takeIf { liveReference(it, claim, older, quote) }
        }.distinctBy { it.source.sourceId }.distinctBy { eventText(it.quote) }
        return if (verified.isEmpty()) null else claim.copy(basis = "hypothesis", historyEvidence = verified)
    }

    fun local(record: PebbleRecord, source: SourceRef): List<RecordTag> {
        if (foreign(record.captureMethod)) return emptyList()
        val tags = mutableListOf<RecordTag>()
        for (m in sentences.findAll(record.rawText)) {
            val sentence = m.value.trim()
            if (!valid(sentence, 200)) continue
            val matches = concepts.filterValues { it.containsMatchIn(sentence) }.keys
            if (matches.size != 1 || "但是" in sentence || "虽然" in sentence) continue // a contrast needs semantic reading
            val dim = matches.single()
            val scope = scopeWords.filter { it in sentence }.joinToString("、").ifEmpty { "一般" }
            val basis = when {
                withdrawal.containsMatchIn(sentence) -> "withdrawal"
                preference.containsMatchIn(sentence) && ("我" in sentence || sentence.startsWith("请") || sentence.startsWith("以后")) -> "explicit"
                choice.containsMatchIn(sentence) -> "behavior"
                else -> continue
            }
            val direction = when {
                basis == "withdrawal" -> "neutral"
                negative.containsMatchIn(sentence) -> "avoid"
                else -> "prefer"
            }
            val claim = validateClaim(record.rawText, sentence, record.captureMethod, ProfileClaim(dim, scope, direction, basis)) ?: continue
            val label = when (direction) { "avoid" -> "回避"; "neutral" -> "收回"; else -> "倾向" } + dim.substringAfter('·')
            tags += RecordTag(tagId(record.id, source, claim), label, sentence, "${NotebookIntelligence.PROMPT_VERSION}/local",
                reviewState = TagReviewState.NEEDS_REVIEW, sourceRef = source, profile = claim)
        }
        return tags.distinctBy { it.id }.take(4)
    }

    private data class Vote(val note: PebbleRecord, val tag: RecordTag, val claim: ProfileClaim, val firstWriteOrder: Int) {
        val source = requireNotNull(tag.sourceRef)
        val confirmed = tag.reviewState == TagReviewState.CONFIRMED
        val weight = when {
            confirmed -> 1.0
            claim.basis == "explicit" -> .80
            claim.basis == "behavior" -> .50
            else -> .20
        }
        // Two retellings with an identical quoted sentence do not supply independent support.
        val event = eventText(tag.sourceQuote)
        val time = captureInstant(note.capturedAt) ?: Instant.MIN
        val references get() = listOf(ProfileQuote(source, tag.sourceQuote)) + claim.historyEvidence.orEmpty().map { ProfileQuote(it.source, it.quote) }
    }

    private val voteOrder = compareBy<Vote> { it.time }.thenBy { it.firstWriteOrder }
        .thenBy { it.note.rawText.indexOf(it.tag.sourceQuote) }

    private fun votes(records: List<PebbleRecord>): List<Vote> {
        val earlier = mutableMapOf<SourceRef, PebbleRecord>()
        return records.flatMapIndexed { index, note ->
            note.tags.mapNotNull { tag ->
                val claim = tag.profile ?: return@mapNotNull null
                if (claim.mechanism != null || !claim.historyEvidence.isNullOrEmpty()) {
                    if (!validMechanism(claim) || foreign(note.captureMethod) || witness(note.rawText, tag.sourceQuote, listOf(tag.sourceQuote)) != tag.sourceQuote ||
                        claim.historyEvidence.orEmpty().any { !liveReference(it, claim, earlier[it.source], tag.sourceQuote) })
                        return@mapNotNull null
                }
                if (tag.sourceRef == null || tag.sourceRef != note.bodySource || tag.sourceQuote.isBlank() ||
                    tag.sourceQuote !in note.rawText) null else Vote(note, tag, claim, index)
            }.also { note.bodySource?.let { ref -> earlier[ref] = note } }
        }
    }

    /** Equal timestamps are common in the minute-resolution notebook. Supply older writes first. */
    fun signals(records: List<PebbleRecord>): List<ProfileSignal> {
        return votes(records).groupBy { it.claim.dimension to it.claim.scope }.values.mapNotNull(::resolve)
            .sortedWith(compareByDescending<ProfileSignal> { it.status == "已确认" }.thenByDescending { it.score }
                .thenBy { it.dimension }.thenBy { it.scope })
    }

    fun liveTagIds(records: List<PebbleRecord>): Set<String> = votes(records).mapTo(mutableSetOf()) { it.tag.id }

    private fun resolve(votes: List<Vote>): ProfileSignal? {
        val withheld = votes.filter { it.tag.excluded || (it.tag.userReviewed && !it.confirmed) }
        val excludedEvents = withheld.map { it.event }.toSet()
        val excludedSources = withheld.map { it.source }.toSet()
        val usable = votes.filter { it.event !in excludedEvents && it.source !in excludedSources &&
            (it.claim.mechanism == null || it.confirmed) }.sortedWith(voteOrder)
        if (usable.isEmpty()) return null
        // A direct statement or user confirmation starts a new epoch for this dimension and scope.
        val anchor = usable.lastOrNull { it.confirmed || it.claim.basis in setOf("explicit", "withdrawal") }
        val epoch = if (anchor == null) usable else usable.filter { voteOrder.compare(it, anchor) >= 0 }
        val active = if (anchor?.claim?.direction == "neutral") epoch.filter { it.claim.direction != "neutral" } else epoch
        val dependencies = (usable + withheld).flatMap { vote -> vote.references.map { it.source } }.distinct()
            .sortedWith(compareBy<SourceRef> { it.sourceId }.thenBy { it.sourceVersion })
        if (active.isEmpty()) {
            if (anchor == null || anchor.claim.direction != "neutral") return null
            return ProfileSignal(anchor.claim.dimension, anchor.claim.scope, "neutral", anchor.tag.name,
                if (anchor.confirmed) "已确认" else "高置信推测", if (anchor.confirmed) 100 else 80,
                listOf(ProfileQuote(anchor.source, anchor.tag.sourceQuote)), dependencies)
        }
        val perEvent = active.groupBy { it.event }
        if (perEvent.values.any { group -> group.map { it.claim.direction }.distinct().size > 1 }) return null
        // One source may yield several differently worded tags. Keep its strongest vote only.
        val bySource = perEvent.values.map { group -> group.maxBy { it.weight } }.groupBy { it.source }
        if (bySource.values.any { group -> group.map { it.claim.direction }.distinct().size > 1 }) return null
        val unique = bySource.values.map { group -> group.maxBy { it.weight } }
        val strongest = unique.groupBy { it.claim.direction }.maxBy { (_, group) -> group.sumOf { it.weight } }
        val supporting = strongest.value
        val share = supporting.sumOf { it.weight } / unique.sumOf { it.weight }
        if (share < .75) return null
        val confidence = (1 - supporting.fold(1.0) { product, vote -> product * (1 - vote.weight) }) * share
        val representative = supporting.maxWith(compareBy<Vote> { it.weight }.then(voteOrder))
        val strongBasis = supporting.any { it.claim.basis == "explicit" } || supporting.count { it.claim.basis == "behavior" } >= 2
        if (!representative.confirmed && (confidence < .75 || !strongBasis)) return null
        val evidence = (representative.references + supporting.sortedWith(compareByDescending<Vote> { it.weight }.then(voteOrder.reversed()))
            .map { ProfileQuote(it.source, it.tag.sourceQuote) }).distinct().take(if (representative.claim.mechanism == null) 3 else 4)
        return ProfileSignal(representative.claim.dimension, representative.claim.scope, strongest.key, representative.tag.name,
            if (representative.confirmed) "已确认" else "高置信推测", (confidence * 100).roundToInt(), evidence,
            dependencies, representative.claim.mechanism, representative.claim.alternative)
    }

    private val lookup = Regex("在哪|哪里|叫什么|谁(?:说|拿|去|保管|负责)|哪天|几点|多少(?:元|钱|号)|编号|哪一层|什么颜色|哪种颜色|是谁|日期")
    private val decision = Regex("该|推荐|建议|选择|怎么选|帮我选|比较|合适|安排|偏好")
    private val ignoredPairs = setOf("这次", "一个", "我的", "我们", "时候", "还是", "一下", "可能", "喜欢", "更想", "需要", "觉得", "一般", "下次")
    private fun pairs(text: String): Set<String> = Regex("[\\p{L}\\p{N}]+").findAll(text.lowercase())
        .flatMap { it.value.windowed(2).asSequence() }.filter { it !in ignoredPairs }.toSet()

    private fun materialTime(stamp: String): Instant? = captureInstant(stamp) ?: try {
        LocalDate.parse(stamp).atStartOfDay(ZoneOffset.UTC).toInstant()
    } catch (_: DateTimeParseException) { null }

    fun tentative(
        prior: List<PebbleRecord>, query: String, asOf: String?, conversationId: String?, stable: List<ProfileSignal>,
    ): List<ProfileSignal> {
        if (query.isBlank() || NotebookIntelligence.isExplicitCorrection(query) || withdrawal.containsMatchIn(query) ||
            attribution.containsMatchIn(query) || otherSubject.containsMatchIn(query.trimStart()) ||
            lookup.containsMatchIn(query) && !decision.containsMatchIn(query)) return emptyList()
        val fixed = stable.map { it.dimension to it.scope }.toSet()
        val now = (asOf ?: prior.lastOrNull()?.capturedAt)?.let(::materialTime) ?: return emptyList()
        val queryPairs = pairs(query)
        val byConcept = votes(prior).groupBy { it.claim.dimension to it.claim.scope }
        val eligible = byConcept.mapNotNull { (key, group) ->
            if (key in fixed) return@mapNotNull null
            val ruling = group.filter { it.tag.excluded || it.tag.userReviewed || it.confirmed || it.claim.basis in setOf("explicit", "withdrawal") }
                .maxOfOrNull { it.firstWriteOrder } ?: -1
            val remaining = group.filter { it.firstWriteOrder > ruling }.distinctBy { it.event }
                .filter { prior.lastIndex - it.firstWriteOrder < 6 }
            val vote = remaining.filter { it.claim.mechanism != null }.maxWithOrNull(voteOrder) ?: return@mapNotNull null
            if (remaining.any { it.claim.direction != vote.claim.direction } ||
                group.any { (it.tag.excluded || it.tag.userReviewed && !it.confirmed) && it.event == vote.event }) return@mapNotNull null
            val whenObserved = materialTime(vote.note.capturedAt) ?: return@mapNotNull null
            if (whenObserved > now || Duration.between(whenObserved, now) > Duration.ofDays(14)) return@mapNotNull null
            val scoped = vote.claim.scope != "一般"
            val matchesScope = scoped && vote.claim.scope.split("、").all { it.isNotBlank() && it in query }
            if (listOf("周末" to "工作日", "独处" to "结伴").any { (a,b) ->
                    a in vote.claim.scope && b in query && a !in query || b in vote.claim.scope && a in query && b !in query
                }) return@mapNotNull null
            val nextTurn = conversationId != null && conversationId == vote.note.conversationId && vote.firstWriteOrder == prior.lastIndex
            val concept = vote.claim.dimension.substringAfterLast('·')
            val mechanismTerms = pairs(concept + " " + vote.claim.mechanism)
            val topical = concept.length >= 2 && concept in query || queryPairs.intersect(mechanismTerms).size >= 2
            if (!(matchesScope || nextTurn || !scoped && topical)) return@mapNotNull null
            vote to ProfileSignal(vote.claim.dimension, vote.claim.scope, vote.claim.direction, vote.tag.name,
                "待核实线索", (vote.weight * 100).roundToInt(), vote.references, vote.references.map { it.source }.distinct(),
                vote.claim.mechanism, vote.claim.alternative)
        }.sortedByDescending { it.first.firstWriteOrder }
        // A follow-up decision can inspect one recent explanation; being in the context never adds a vote.
        return eligible.take(1).map { it.second }
    }
}
