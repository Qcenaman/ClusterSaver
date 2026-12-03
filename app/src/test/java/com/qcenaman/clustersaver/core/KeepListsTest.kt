package com.qcenaman.clustersaver.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class KeepListsTest {
    private val remote = listOf("com.tailscale.ipn", "com.qcenaman.mobiletokensaver")

    @Test
    fun killAllKeepsClaudeAndRemoteAccess() {
        val user = listOf(
            Pkg("com.anthropic.claude", 10400),
            Pkg("com.tailscale.ipn", 10401),
            Pkg("com.qcenaman.mobiletokensaver", 10402),
            Pkg("com.whatsapp", 10403),
        )
        val targets = KillPlan.targets(user, emptyList(), emptySet(), emptySet())
        assertEquals(listOf("com.whatsapp"), targets.map { it.name })
    }

    @Test
    fun freezerNeverTouchesClaudeOrRemoteAccess() {
        val installed = remote + listOf("com.anthropic.claude", "com.whatsapp", "com.example.game")
        val frozen = FreezePlan.candidates(installed, emptySet())
        assertEquals(listOf("com.example.game", "com.whatsapp"), frozen)
        for (p in remote + "com.anthropic.claude") assertFalse(p in frozen)
    }
}
