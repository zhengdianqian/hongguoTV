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
        assertFalse(LocalUserProfile.EMPTY.hasInterests())
        assertTrue(LocalUserProfile.EMPTY.interests.isEmpty())
    }

    @Test
    fun genreInterestsOutrankTitleFragmentsWhileKeepingTheRest() {
        // 题材（悬疑 13、职场 8）> 标题二字组（藏不住 2）> 无命中。
        assertEquals(listOf("3", "4", "2", "1"), profile.rank(upstream).map { it.id })
        assertEquals(listOf("悬疑", "都市", "职场"), profile.interests)
        assertTrue(profile.hasInterests())
        assertTrue(profile.isRelevant(upstream[2]))
        assertTrue(profile.isRelevant(upstream[3]))
        assertFalse(profile.isRelevant(upstream[0]))
    }

    @Test
    fun repeatedWatchingStrengthensGenrePreference() {
        val sweet = series("s", "掌心甜宠", "甜宠 · 都市")
        val repeated =
            LocalUserProfile.from(
                searches = emptyList(),
                history = List(3) { progress(sweet) },
                favorites = emptyList(),
            )
        val items =
            listOf(
                series("a", "都市风云", "都市"),
                series("b", "甜宠小剧场", "甜宠"),
                series("c", "毫不相关"),
            )
        assertEquals(listOf("甜宠", "都市"), repeated.interests)
        assertTrue(repeated.affinity(items[1]) > repeated.affinity(items[0]))
        assertEquals(listOf("b", "a", "c"), repeated.rank(items).map { it.id })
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
        assertSame(items, profile.rank(items))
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
