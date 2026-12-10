package com.example.data.model

import org.json.JSONArray
import org.json.JSONObject

data class BreakingNewsItem(
    val id: String,
    val category: String = "ब्रेकिंग न्यूज़",
    val headline: String = "",
    val subHeadline: String = "",
    val tickerText: String = ""
)

data class BreakingFrameState(
    val item: BreakingNewsItem,
    val activeIndex: Int,
    val totalCount: Int,
    val transitionProgress: Float,
    val isInTransition: Boolean,
    val sirenPhaseA: Boolean
)

val BREAKING_EFFECT_OPTIONS = listOf(
    "SLIDE_FLASH" to "⚡ स्लाइड + फ़्लैश (Slide Flash)",
    "STAMP_SLAM" to "💥 ब्रेकिंग स्टैम्प स्लैम (Stamp Slam)",
    "SIREN_PULSE" to "🚨 सायरन पल्स अलर्ट (Siren Pulse)",
    "FLIP_TICKER" to "🔄 3D न्यूज़ फ़्लिप (3D Flip)",
    "ZOOM_BURST_ALERT" to "🔍 ज़ूम बर्स्ट अलर्ट (Zoom Burst)",
    "NEON_STRIP_WIPE" to "✨ नियॉन वाइप बार (Neon Wipe)",
    "NONE" to "सामान्य (No Effect)"
)

object BreakingNewsManager {

    const val TRANSITION_WINDOW_MS = 750L

    fun parseItems(json: String?): List<BreakingNewsItem> {
        if (json.isNullOrBlank()) return emptyList()
        return try {
            val arr = JSONArray(json)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val headline = obj.optString("headline", "").trim()
                    if (headline.isEmpty()) continue
                    add(
                        BreakingNewsItem(
                            id = obj.optString("id", "bn_${i + 1}").ifBlank { "bn_${i + 1}" },
                            category = obj.optString("category", "ब्रेकिंग न्यूज़").ifBlank { "ब्रेकिंग न्यूज़" },
                            headline = headline,
                            subHeadline = obj.optString("subHeadline", ""),
                            tickerText = obj.optString("tickerText", "")
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun serializeItems(items: List<BreakingNewsItem>): String {
        val arr = JSONArray()
        items.forEachIndexed { idx, item ->
            val obj = JSONObject().apply {
                put("id", item.id.ifBlank { "bn_${idx + 1}" })
                put("category", item.category.ifBlank { "ब्रेकिंग न्यूज़" })
                put("headline", item.headline)
                put("subHeadline", item.subHeadline)
                put("tickerText", item.tickerText)
            }
            arr.put(obj)
        }
        return arr.toString()
    }

    fun resolveEffectiveQueue(project: NewsProject): List<BreakingNewsItem> {
        val fallbackItem = BreakingNewsItem(
            id = "primary",
            category = project.category.ifBlank { "ब्रेकिंग न्यूज़" },
            headline = project.headline,
            subHeadline = project.subHeadline,
            tickerText = project.tickerText
        )
        if (!project.multiBreakingEnabled) {
            return listOf(fallbackItem)
        }
        val parsed = parseItems(project.multiBreakingListJson)
        return if (parsed.isNotEmpty()) parsed else listOf(fallbackItem)
    }

    fun resolveFrameState(
        project: NewsProject,
        elapsedMs: Long,
        isPlaying: Boolean = true
    ): BreakingFrameState {
        val queue = resolveEffectiveQueue(project)
        val safeTotal = queue.size.coerceAtLeast(1)
        val sirenPhaseA = ((elapsedMs.coerceAtLeast(0L) / 220L) % 2L) == 0L

        if (!project.multiBreakingEnabled || safeTotal <= 1) {
            val singleIndex = project.multiBreakingActiveIndex.coerceIn(0, safeTotal - 1)
            return BreakingFrameState(
                item = queue[singleIndex],
                activeIndex = singleIndex,
                totalCount = safeTotal,
                transitionProgress = 1f,
                isInTransition = false,
                sirenPhaseA = sirenPhaseA
            )
        }

        val intervalMs = project.multiBreakingIntervalSec.coerceIn(2, 60) * 1000L
        val safeElapsed = elapsedMs.coerceAtLeast(0L)
        val index = if (isPlaying) {
            ((safeElapsed / intervalMs) % safeTotal).toInt()
        } else {
            project.multiBreakingActiveIndex.coerceIn(0, safeTotal - 1)
        }
        val intoSlotMs = safeElapsed % intervalMs
        val inTransition = isPlaying && intoSlotMs < TRANSITION_WINDOW_MS
        val progress = if (inTransition) {
            (intoSlotMs.toFloat() / TRANSITION_WINDOW_MS.toFloat()).coerceIn(0f, 1f)
        } else {
            1f
        }

        return BreakingFrameState(
            item = queue[index],
            activeIndex = index,
            totalCount = safeTotal,
            transitionProgress = progress,
            isInTransition = inTransition,
            sirenPhaseA = sirenPhaseA
        )
    }
}
