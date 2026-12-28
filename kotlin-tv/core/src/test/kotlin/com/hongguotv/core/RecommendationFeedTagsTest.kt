package com.hongguotv.core

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RecommendationFeedTagsTest {
    @Test
    fun parseExtractsGenreTagsForLocalInterestMatching() {
        val raw =
            """
            {"code":0,"data":{"tab_item":[{"tab_type":"16","session_id":"sess-1","cell_data":[
              {"cell_data":[{"video_data":[
                {"series_id":"123","series_title":"心动甜宠","category_schema":"[{\"name\":\"甜宠\"},{\"name\":\"都市\"}]"},
                {"series_id":"456","series_title":"悬疑档案","tags":[{"name":"悬疑"}]},
                {"series_id":"789","series_title":"无标签作品"}
              ]}]}
            ]}]}}
            """.trimIndent()
        val parsed = RecommendationFeed.parse(JSONObject(raw))
        val items = parsed.first.items
        assertEquals(3, items.size)
        assertEquals("甜宠 · 都市", items[0].tags)
        assertEquals("悬疑", items[1].tags)
        assertEquals("", items[2].tags)

        val profile =
            LocalUserProfile.from(
                searches = listOf(RecentSearch("甜宠", ContentType.SHORT)),
                history = emptyList(),
                favorites = emptyList(),
            )
        assertTrue(profile.isRelevant(items[0]))
        assertFalse(profile.isRelevant(items[1]))
        assertEquals(listOf("123", "456", "789"), profile.rank(items).map { it.id })
    }

    @Test
    fun tagsOfAcceptsStringArraysAndPlainText() {
        assertEquals(
            "都市 · 甜宠",
            RecommendationFeed.tagsOf(
                JSONObject().put("series_tags", "都市,甜宠、都市"),
            ),
        )
        assertEquals(
            "重生 · 逆袭",
            RecommendationFeed.tagsOf(
                JSONObject().put("tags", org.json.JSONArray().put("重生").put("逆袭")),
            ),
        )
    }
}
