// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.core

import org.junit.Assert.*
import org.junit.Test

class UpstreamSourceCatalogTest {
    @Test
    fun catalogCoversAllUpstreamProviderFamilies() {
        val providers = UpstreamSourceCatalog.sources.map { it.provider }.toSet()
        assertEquals(
            setOf(
                UpstreamProvider.VIDEO_TAB,
                UpstreamProvider.MOBILE_V5,
                UpstreamProvider.SINGLE_REGISTERED,
                UpstreamProvider.LEGACY_BATCH,
            ),
            providers,
        )
        assertTrue(UpstreamSourceCatalog.sources.any { it.host == "api5-normal-lq.fqnovel.com" })
        assertTrue(UpstreamSourceCatalog.sources.any { it.id == "single-a" })
        assertTrue(UpstreamSourceCatalog.sources.any { it.id == "v5-a" })
        assertEquals(UpstreamSourceCatalog.sources.size, UpstreamSourceCatalog.sources.map { it.id }.distinct().size)
    }

    @Test
    fun remembersSuccessfulProviderForSameSeriesAndExpiresAfterTtl() {
        var now = 1_000L
        val memory = UpstreamSourceMemory { now }
        val key = UpstreamSourceMemory.key("season-1", "auto", 0)
        val plan = memory.plan(key)
        val preferred = UpstreamSourceCatalog.byId("legacy-lq")!!
        assertNotEquals(preferred, plan.order.first())
        plan.observe(preferred, true)
        assertEquals(preferred, memory.plan(key).order.first())

        now += UpstreamSourceMemory.TTL_NANOS + 1
        assertNotEquals(preferred, memory.plan(key).order.first())
    }

    @Test
    fun lateCompletionOfAnOldPlanCannotReplaceNewerEvidence() {
        val memory = UpstreamSourceMemory()
        val key = UpstreamSourceMemory.key("season-2", "auto", 0)
        val first = memory.plan(key)
        val second = memory.plan(key)
        val oldChoice = UpstreamSourceCatalog.byId("tab-lf")!!
        val newChoice = UpstreamSourceCatalog.byId("single-a")!!
        first.observe(oldChoice, true)
        second.observe(newChoice, true)
        assertEquals(newChoice, memory.plan(key).order.first())
    }

    @Test
    fun failureClearsOnlyTheDisprovenPreference() {
        val memory = UpstreamSourceMemory()
        val key = UpstreamSourceMemory.key("season-3", "auto", 0)
        val chosen = UpstreamSourceCatalog.byId("v5-a")!!
        memory.plan(key).observe(chosen, true)
        val next = memory.plan(key)
        val other = UpstreamSourceCatalog.byId("tab-hl")!!
        next.observe(other, false)
        assertEquals(chosen, memory.plan(key).order.first())
        next.observe(chosen, false)
        assertNotEquals(chosen, memory.plan(key).order.first())
    }
}
