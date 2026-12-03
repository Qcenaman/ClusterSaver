package com.qcenaman.clustersaver.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class KeepListsTest {
    private val remote = listOf("com.tailscale.ipn", "com.qcenaman.mobiletokensaver")
    private val userKeep = listOf("com.slideindex.app", "com.teslacoilsw.launcher", "com.teslacoilsw.launcher.prime")

    @Test
    fun gesturesAndNovaAreNeverKilledOrFrozen() {
        val user = (userKeep + "com.whatsapp").mapIndexed { i, p -> Pkg(p, 10500 + i) }
        assertEquals(listOf("com.whatsapp"), KillPlan.targets(user, emptyList(), emptySet(), emptySet()).map { it.name })
        assertEquals(listOf("com.whatsapp"), FreezePlan.candidates(userKeep + "com.whatsapp", emptySet()))
    }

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
