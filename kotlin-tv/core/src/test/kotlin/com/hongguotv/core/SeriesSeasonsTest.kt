package com.hongguotv.core

import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class SeriesSeasonsTest {
    private val fixture =
        """
        {"code":0,"data":[{"cell_name":"同系列","video_data":[
          {"series_id":"101","title":"某剧第一季","content_type":1004,"episode_cnt":80,
           "season_index":1,"tag_info":{"text":"第1季"},
           "secondary_info_list":[{"content":"第1季"}],
           "cover":"http://img/1.jpg","video_desc":"第一季简介"},
          {"series_id":"102","title":"某剧第二季","content_type":1004,"episode_cnt":60,
           "season_index":2,"secondary_info_list":[{"content":"第2季"}]},
          {"series_id":"103","title":"某剧第三季","content_type":1007,"episode_cnt":0,
           "season_index":3,"secondary_info_list":[{"content":"第3季"}]},
          {"series_id":"104","title":"某剧第四季","content_type":1004,"episode_cnt":40,
           "season_index":4,"disable_play":true},
          {"series_id":"101","title":"重复项","content_type":1004,"episode_cnt":80}
        ]}]}
        """.trimIndent()

    @Test
    fun keepsServerOrderAndDropsDuplicates() {
        val seasons = RelatedWorks.parseSeasons(fixture, "101")
        assertEquals(listOf("101", "102", "103", "104"), seasons.map { it.series.id })
    }

    @Test
    fun marksPendingAndDisabledSeasonsUnplayable() {
        val seasons = RelatedWorks.parseSeasons(fixture, "101").associateBy { it.series.id }
        assertTrue(seasons.getValue("101").playable)
        assertTrue(seasons.getValue("102").playable)
        assertFalse(seasons.getValue("103").playable)
        assertFalse(seasons.getValue("104").playable)
        assertTrue(seasons.getValue("103").upcoming)
    }

    @Test
    fun seasonLabelUsesTitlePlusSeasonNumberInsteadOfCastList() {
        val seasons = RelatedWorks.parseSeasons(fixture, "101").associateBy { it.series.id }
        // 标题已带季号时直接用标题，不再拼接。
        assertEquals("某剧第一季", seasons.getValue("101").label)
        assertEquals("某剧第二季", seasons.getValue("102").label)
        assertEquals("某剧第四季", seasons.getValue("104").label)
    }

    @Test
    fun plainTitleGetsChineseSeasonSuffix() {
        val raw =
            """
            {"code":0,"data":[{"video_data":[
              {"series_id":"201","title":"乱世藩主拒绝圣母剧本","content_type":1004,"episode_cnt":80,
               "season_index":1,"secondary_info_list":[{"content":"古装"},{"content":"秦宪"},{"content":"陆颖"}]},
              {"series_id":"202","title":"乱世藩主拒绝圣母剧本","content_type":1004,"episode_cnt":70,
               "season_index":2,"secondary_info_list":[{"content":"古装"},{"content":"秦宪"},{"content":"傅青钰"}]}
            ]}]}
            """.trimIndent()
        val seasons = RelatedWorks.parseSeasons(raw, "201")
        assertEquals(
            listOf("乱世藩主拒绝圣母剧本第一季", "乱世藩主拒绝圣母剧本第二季"),
            seasons.map { it.label },
        )
    }

    @Test
    fun failedOrMalformedResponsesThrowInsteadOfReturningEmpty() {
        assertThrows(IOException::class.java) {
            RelatedWorks.parseSeasons("""{"code":1,"data":[]}""", "101")
        }
        assertThrows(IOException::class.java) {
            RelatedWorks.parseSeasons("""{"code":0}""", "101")
        }
    }

    @Test
    fun playableSeasonKeepsEpisodeCountBadge() {
        val first = RelatedWorks.parseSeasons(fixture, "101").first()
        assertEquals("全 80 集", first.series.badge)
        assertEquals("第一季简介", first.series.description)
    }
}
