package com.trackferry.nativeapp.core

import org.junit.Assert.assertEquals
import org.junit.Test

class ListRulesTest {
    @Test
    fun upcomingFollowsSharedCases() {
        for (c in ListRules.CASES) assertEquals(c.toString(), c.want, ListRules.upcoming(c.count, c.pos, c.mode))
    }
}
