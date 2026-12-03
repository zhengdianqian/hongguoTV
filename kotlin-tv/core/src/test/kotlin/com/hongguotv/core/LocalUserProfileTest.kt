package com.hongguotv.core

import org.junit.Assert.*
import org.junit.Test

class LocalUserProfileTest {
    private fun series(id: String, title: String, tags: String = "") =
        Series(id = id, title = title, tags = tags)

    private fun progress(series: Series) =
        BackupProgress(series, "ep1", 0, 0L, 0L, false, 1L)

    private val upstream =
        listOf(
            series("1", "萌宝来袭"),
            series("2", "藏不住的秘密"),
            series("3", "悬疑剧场"),
            series("4", "职场新人日记"),
        )

    private val profile =
        LocalUserProfile.from(
            searches = listOf(RecentSearch("悬疑", ContentType.SHORT)),
            history = listOf(progress(series("w1", "偷偷藏不住"))),
            favorites = listOf(series("f1", "都市夜归人", "都市,职场")),
        )

    @Test
    fun emptyProfileReturnsUpstreamOrderUnchanged() {
        val items = upstream
        assertSame(items, LocalUserProfile.EMPTY.rank(items))
        val none =
            LocalUserProfile.from(emptyList(), emptyList(), emptyList()).rank(items)
        assertSame(items, none)
    }

    @Test
    fun searchWatchAndFavoriteSignalsLiftMatchingWorksWhileKeepingTheRest() {
        // 搜索词(3) > 观看标题二字组(2) = 收藏标签(2) > 无命中(0)；同分按上游原序。
        val ranked = profile.rank(upstream)
        assertEquals(listOf("3", "2", "4", "1"), ranked.map { it.id })
    }

    @Test
    fun rankingNeverDropsOrDuplicatesItems() {
        val ranked = profile.rank(upstream)
        assertEquals(upstream.size, ranked.size)
        assertEquals(upstream.map { it.id }.toSet(), ranked.map { it.id }.toSet())
    }

    @Test
    fun signalsThatMatchNothingKeepTheExactUpstreamOrder() {
        val items = listOf(series("a", "毫不相关其一"), series("b", "毫不相关其二"))
        assertEquals(items, profile.rank(items))
    }

    @Test
    fun singleItemAndBlankTermsArePassedThrough() {
        val one = listOf(series("only", " "))
        assertSame(one, profile.rank(one))
        val blankTags =
            LocalUserProfile.from(
                searches = listOf(RecentSearch("   ", ContentType.SHORT)),
                history = emptyList(),
                favorites = listOf(series("f", "", "")),
            )
        assertSame(upstream, blankTags.rank(upstream))
    }
}
