package com.hongguotv.core

import org.junit.Assert.*
import org.junit.Test

class PersonalizedFeedPolicyTest {
    private fun series(id: String, title: String, tags: String = "") =
        Series(id = id, title = title, tags = tags)

    private val profile =
        LocalUserProfile.from(
            searches = listOf(RecentSearch("甜宠", ContentType.SHORT)),
            history = listOf(
                BackupProgress(series("w", "甜蜜攻略", "甜宠 · 都市"), "ep", 0, 0L, 0L, false, 1L)
            ),
            favorites = emptyList(),
        )

    @Test
    fun emptyProfilePassesPageThroughUnchanged() {
        val page = CatalogPage(listOf(series("1", "甲"), series("2", "乙")), true)
        assertSame(page, PersonalizedFeedPolicy(LocalUserProfile.EMPTY).apply(page))
    }

    @Test
    fun relevantWorksLeadAndOffTopicWorksWaitInBoundedBuffer() {
        val policy = PersonalizedFeedPolicy(profile)
        val first =
            CatalogPage(
                listOf(
                    series("a", "普通一"),
                    series("b", "心动甜宠记", "甜宠"),
                    series("c", "普通二"),
                    series("d", "都市夜归", "都市"),
                ),
                true,
            )
        val shown = policy.apply(first)
        assertEquals(listOf("b", "d", "a", "c"), shown.items.map { it.id })
        assertEquals(first.items.map { it.id }.toSet(), shown.items.map { it.id }.toSet())
        assertEquals(first.trialHints, shown.trialHints)

        val second =
            CatalogPage(
                listOf(
                    series("e", "普通三"),
                    series("f", "甜宠小剧场", "甜宠"),
                    series("g", "普通四"),
                    series("h", "重生都市", "重生 · 都市"),
                ),
                false,
            )
        val next = policy.apply(second)
        assertEquals(listOf("f", "h", "e", "g"), next.items.map { it.id })
        assertEquals(second.items.map { it.id }.toSet(), next.items.map { it.id }.toSet())
        assertFalse(next.hasMore)
        policy.clear()
    }

    @Test
    fun offTopicBufferNeverGrowsWithoutBound() {
        val policy = PersonalizedFeedPolicy(profile, maxDeferred = 3)
        repeat(6) { index ->
            policy.apply(CatalogPage(listOf(series("off-$index", "普通$index")), true))
        }
        // 缓冲中最多只保留 3 条：一次补位不会带出更多旧条目，也不会重复。
        val mixed =
            CatalogPage(
                listOf(
                    series("hit", "甜宠必看", "甜宠"),
                    series("x1", "普通X1"),
                    series("x2", "普通X2"),
                    series("x3", "普通X3"),
                    series("x4", "普通X4"),
                ),
                true,
            )
        val shown = policy.apply(mixed)
        // 缓冲上限 3：1 条相关 + 最多 3 条补位。
        assertEquals(4, shown.items.size)
        assertEquals("hit", shown.items.first().id)
        assertEquals(4, shown.items.map { it.id }.toSet().size)
        assertTrue(shown.items.none { it.id.startsWith("off-") })
    }
}
