package com.pebblepile.android.algorithm

import com.pebblepile.android.model.PebbleRecord
import com.pebblepile.android.model.RecordTag
import com.pebblepile.android.model.SourceRef
import com.pebblepile.android.model.TagReviewState

/** Index topics and explicit mentions for notebook search. These tags describe text, not preferences. */
internal object CaptureMetadata {
    private val food = Regex("饮食|早餐|午餐|晚餐|早饭|午饭|晚饭|吃饭|做饭|点餐|外卖|吃面|汤面|盖饭|便当|鸡蛋面|炒菜|麻辣烫")
    private val mention = Regex("""(?<![A-Za-z0-9._%+-])@([\p{L}\p{N}_]{1,20})""")
    private val topics = mapOf(
        "饮食" to food,
        "加班" to Regex("加班"),
        "工作" to Regex("开会|会议|例会|项目进度|交付|工作安排"),
        "学习" to Regex("学习|复习|预习|上课|讲义|作业|考试|读书|课程"),
        "出行" to Regex("出行|通勤|换乘|公交|地铁|高铁|航班|车票"),
        "运动" to Regex("运动|跑步|游泳|健身|骑行|羽毛球|篮球|踢球"),
    )

    fun usesBundledScene(text: String): Boolean = food.containsMatchIn(text) || isDinnerQuestion(text)

    fun apply(record: PebbleRecord, source: SourceRef): PebbleRecord {
        val tags = topics.mapNotNull { (name, pattern) ->
            val match = pattern.find(record.rawText) ?: return@mapNotNull null
            RecordTag(
                id = "${record.id}:rule-$name",
                name = name,
                sourceQuote = match.value,
                algorithmVersion = "capture-topics-1",
                reviewState = TagReviewState.NEEDS_REVIEW,
                sourceRef = source,
            )
        }
        return record.copy(
            people = mention.findAll(record.rawText).map { it.groupValues[1] }.distinct().toList(),
            tags = tags,
        )
    }
}
