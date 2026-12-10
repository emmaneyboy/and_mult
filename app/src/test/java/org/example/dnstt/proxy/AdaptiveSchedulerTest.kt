package org.example.dnstt.proxy

import org.example.dnstt.model.CloneInstance
import org.example.dnstt.model.CloneState
import org.junit.Assert.*
import org.junit.Test

class AdaptiveSchedulerTest {
    private val scheduler = AdaptiveScheduler()
    @Test fun excludesUnhealthyClones() {
        val bad = CloneInstance(profileId="p", ordinal=1, dnsttPort=20001, socksPort=21001,
            weight=100, state=CloneState.FAILED)
        val good = CloneInstance(profileId="p", ordinal=2, dnsttPort=20002, socksPort=21002,
            weight=1, state=CloneState.RUNNING)
        assertEquals(good, scheduler.choose(listOf(bad, good)))
    }
    @Test fun returnsNullWhenNoHealthyClone() {
        assertNull(scheduler.choose(emptyList()))
    }
}
