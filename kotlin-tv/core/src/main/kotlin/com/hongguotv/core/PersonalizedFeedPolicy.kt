// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.core

/**
 * 随心看个性化发布策略：把命中兴趣题材的作品前置，低相关作品进入有界缓冲，
 * 在后续页按原顺序补位，保持每页条数与上游去重/分页协议不变。
 *
 * 无题材画像时直接透传，保证冷启动与既有测试行为完全不变。
 */
class PersonalizedFeedPolicy(
    private val profile: LocalUserProfile,
    private val maxDeferred: Int = 120,
) {
    private val deferred = ArrayDeque<Series>()
    private val deferredIds = linkedSetOf<String>()

    fun apply(page: CatalogPage): CatalogPage {
        if (!profile.hasInterests() || page.items.isEmpty()) return page
        val relevant = mutableListOf<Pair<Int, Series>>()
        val offTopic = mutableListOf<Series>()
        page.items.forEachIndexed { index, series ->
            if (profile.isRelevant(series)) relevant += index to series else offTopic += series
        }
        val target = page.items.size
        val chosen =
            relevant
                .sortedWith(
                    compareByDescending<Pair<Int, Series>> { profile.affinity(it.second) }
                        .thenBy { it.first },
                )
                .map { it.second }
                .toMutableList()
        offTopic.forEach { item -> defer(item) }
        while (chosen.size < target) {
            val next = deferred.removeFirstOrNull() ?: break
            deferredIds -= next.id
            chosen += next
        }
        return if (chosen == page.items) page else page.copy(items = chosen)
    }

    private fun defer(item: Series) {
        if (item.id in deferredIds) return
        deferred.addLast(item)
        deferredIds += item.id
        while (deferred.size > maxDeferred) {
            val oldest = deferred.removeFirst()
            deferredIds -= oldest.id
        }
    }

    fun clear() {
        deferred.clear()
        deferredIds.clear()
    }
}
