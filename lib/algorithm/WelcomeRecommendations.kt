package com.pebblepile.android.algorithm

/** An editorial prompt. A trigger matches the profile's dimension, direction and optional scope. */
internal data class WelcomeEvent(
    val id: String,
    val title: String,
    val prompt: String,
    val icon: String,
    val position: Int,
    val dimension: String = "",
    val direction: String = "",
    val scope: String = "",
) {
    init {
        require(id.matches(Regex("[a-z0-9][a-z0-9_-]{0,63}")))
        require(title.isNotBlank() && title.length <= 60 && !title.contains('\n'))
        require(prompt.isNotBlank() && prompt.length <= 1200)
        require(icon in setOf("timeline", "choice", "plan", "memory", "conversation"))
        require(dimension.length <= 120 && scope.length <= 120)
        require(if (dimension.isBlank()) direction.isEmpty() && scope.isEmpty()
            else direction in setOf("prefer", "avoid"))
    }
}

internal val initialWelcomeEvents = listOf(
    WelcomeEvent("moment", "今天有什么小事值得记住？", "今天有一刻我想记下来：", "timeline", 10),
    WelcomeEvent("decision", "最近做了哪个选择？", "最近我在两个选项之间做了决定。当时我在意的是", "choice", 20),
    WelcomeEvent("revisit", "哪次尝试值得再来一次？", "最近我试了一种做法。下次遇到类似的事，我想", "memory", 30),
    WelcomeEvent("plan", "有什么事想留给明天？", "明天有一件我想接着做的事：", "plan", 40),
    WelcomeEvent("talk", "哪句话你还记得？", "有句话我一直记得。当时的情形是", "conversation", 50),
    WelcomeEvent("steps", "把手头的事拆成几步", "我想把接下来要做的事拆成几个步骤。事情是", "plan", 5, "计划·拆成步骤", "prefer"),
    WelcomeEvent("conclusion", "给今天的事写一句结论", "今天最重要的一点是", "conversation", 6, "沟通·先看结论", "prefer"),
)

internal data class WelcomeRecommendations(val pinned: List<WelcomeEvent>, val general: List<WelcomeEvent>) {
    val rotates get() = pinned.isEmpty() && general.size > 2

    fun cards(offset: Int): List<WelcomeEvent> {
        val suggestions = if (rotates) List(2) { general[(offset.mod(general.size) + it) % general.size] } else general
        return (pinned + suggestions).take(2)
    }
}

internal fun welcomeRecommendations(events: List<WelcomeEvent>, signals: List<ProfileSignal>): WelcomeRecommendations {
    val ordered = events.sortedWith(compareBy<WelcomeEvent> { it.position }.thenBy { it.id })
    val matches = ordered.filter { event -> event.dimension.isNotEmpty() && signals.any {
        it.dimension == event.dimension && it.direction == event.direction && (event.scope.isEmpty() || it.scope == event.scope)
    } }
    return WelcomeRecommendations(matches, ordered.filter { it.dimension.isEmpty() })
}
