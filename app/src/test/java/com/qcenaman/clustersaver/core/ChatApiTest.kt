package com.qcenaman.clustersaver.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatApiTest {
    @Test
    fun sliderRunsFrom8kTo128k() {
        assertEquals(8192, ChatApi.ctxFromSlider(0))
        assertEquals(131072, ChatApi.ctxFromSlider(ChatApi.SLIDER_MAX))
        assertEquals(15, ChatApi.SLIDER_MAX)
        assertEquals(8192, ChatApi.ctxFromSlider(-3))
        assertEquals(131072, ChatApi.ctxFromSlider(99))
        for (pos in 0..ChatApi.SLIDER_MAX) assertEquals(pos, ChatApi.sliderFromCtx(ChatApi.ctxFromSlider(pos)))
        // Old profiles saved with 4096 show at the bottom of the slider; anything past 128k at the top.
        assertEquals(0, ChatApi.sliderFromCtx(4096))
        assertEquals(ChatApi.SLIDER_MAX, ChatApi.sliderFromCtx(262144))
        assertEquals(8192, ChatApi.clampCtx(4096))
        assertEquals("64k", ChatApi.ctxLabel(65536))
        assertEquals("128k", ChatApi.ctxLabel(131072))
    }

    @Test
    fun percentOfTheContext() {
        assertEquals(0, ChatApi.percent(0, 8192))
        assertEquals(50, ChatApi.percent(4096, 8192))
        assertEquals(100, ChatApi.percent(9000, 8192))
        assertEquals(0, ChatApi.percent(10, 0))
    }

    @Test
    fun requestBodyIsValidJsonAndAsksForTimings() {
        val body = ChatApi.requestBody(
            listOf(ChatMessage("user", "Say \"hi\"\nthen \\ stop \u0001"), ChatMessage("assistant", "olá 👋")),
        )
        val root = MiniJson.parse(body) as Map<*, *>
        assertEquals(true, root["stream"])
        assertEquals(true, root["timings_per_token"])
        assertEquals(true, (root["stream_options"] as Map<*, *>)["include_usage"])
        val msgs = root["messages"] as List<*>
        assertEquals(2, msgs.size)
        assertEquals("Say \"hi\"\nthen \\ stop \u0001", (msgs[0] as Map<*, *>)["content"])
        assertEquals("assistant", (msgs[1] as Map<*, *>)["role"])
        assertEquals("olá 👋", (msgs[1] as Map<*, *>)["content"])
    }

    @Test
    fun readsStreamedPieces() {
        val d = ChatApi.parseLine(
            "data: {\"choices\":[{\"index\":0,\"delta\":{\"content\":\"Hel\"},\"finish_reason\":null}]," +
                "\"timings\":{\"cache_n\":100,\"prompt_n\":20,\"prompt_per_second\":55.5,\"predicted_n\":3,\"predicted_per_second\":7.25}}",
        )!!
        assertEquals("Hel", d.content)
        assertEquals("", d.reasoning)
        assertFalse(d.done)
        assertNull(d.finish)
        assertEquals(123, d.contextUsed)
        assertEquals(3, d.generated)
        assertEquals(7.25, d.genPerSec!!, 0.001)
        assertEquals(55.5, d.promptPerSec!!, 0.001)

        val r = ChatApi.parseLine("data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"Let me think\"}}]}")!!
        assertEquals("Let me think", r.reasoning)
        assertNull(r.contextUsed)
        assertNull(r.genPerSec)
    }

    @Test
    fun lastPieceCountsTheWholeConversation() {
        val d = ChatApi.parseLine(
            "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"length\"}]," +
                "\"usage\":{\"prompt_tokens\":1500,\"completion_tokens\":250,\"total_tokens\":1750}," +
                "\"timings\":{\"prompt_n\":10,\"predicted_n\":250,\"predicted_per_second\":8.0}}",
        )!!
        assertEquals(1750, d.contextUsed)
        assertEquals(1500, d.promptTokens)
        assertEquals("length", d.finish)
        assertTrue(ChatApi.parseLine("data: [DONE]")!!.done)
    }

    @Test
    fun errorsAndEmptyLines() {
        assertNull(ChatApi.parseLine(""))
        assertNull(ChatApi.parseLine(": keep-alive"))
        assertNull(ChatApi.parseLine("data: {not json"))
        val e = ChatApi.parseLine("{\"error\":{\"code\":400,\"message\":\"the request exceeds the available context size\"}}")!!
        assertTrue(e.done)
        assertEquals("the request exceeds the available context size", e.error)
        assertEquals("boom", ChatApi.parseLine("data: {\"error\":{\"message\":\"boom\"}}")!!.error)
    }

    @Test
    fun readsServerProps() {
        val info = ChatApi.parseInfo(
            "{\"default_generation_settings\":{\"n_ctx\":131072,\"params\":{\"temperature\":0.8}}," +
                "\"total_slots\":1,\"model_path\":\"/sdcard/Download/Qwen3.6-35B-A3B-Q4_K_M.gguf\"}",
        )!!
        assertEquals(131072, info.nCtx)
        assertEquals("Qwen3.6-35B-A3B-Q4_K_M", info.model)
        assertEquals(65536, ChatApi.parseInfo("{\"n_ctx\":65536}")!!.nCtx)
        assertEquals("Qwen3.8-27B", ChatApi.parseInfo("{\"model_path\":\"D:\\\\LLM\\\\Qwen3.8-27B.gguf\"}")!!.model)
        assertNull(ChatApi.parseInfo("Loading model"))
    }
}
