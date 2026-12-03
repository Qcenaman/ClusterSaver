package com.qcenaman.clustersaver.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MiniJsonTest {
    @Test
    fun readsNestedValues() {
        val v = MiniJson.parse(" {\"a\": [1, -2.5e1, true, false, null, {}], \"b\": {\"c\": \"\\u00e9\\t\\\"x\\\"\"}, \"d\": []} ") as Map<*, *>
        assertEquals(listOf(1.0, -25.0, true, false, null, emptyMap<String, Any?>()), v["a"])
        assertEquals("é\t\"x\"", (v["b"] as Map<*, *>)["c"])
        assertEquals(emptyList<Any?>(), v["d"])
        assertNull(MiniJson.parse("null"))
    }

    @Test
    fun rejectsBrokenJson() {
        for (bad in listOf("", "{", "{\"a\" 1}", "[1,]x", "\"open", "tru", "{\"a\":1} extra", "\"\\u12\"")) {
            assertTrue(bad, runCatching { MiniJson.parse(bad) }.isFailure)
        }
    }

    @Test
    fun quotesRoundTrip() {
        val s = "line1\nline2\t\"q\" \\ \u0007 ü 🚀"
        assertEquals(s, MiniJson.parse(MiniJson.quote(s)))
    }
}
