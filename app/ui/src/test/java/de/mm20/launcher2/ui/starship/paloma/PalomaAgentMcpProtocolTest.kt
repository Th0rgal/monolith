package de.mm20.launcher2.ui.starship.paloma

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PalomaAgentMcpProtocolTest {
    private fun fn(name: String) = JSONObject().put("type", "function").put(
        "function", JSONObject().put("name", name).put("description", "d")
            .put("parameters", JSONObject().put("type", "object").put("properties", JSONObject()))
    )

    private val schemas = JSONArray().apply {
        (PalomaAgentMcpProtocol.EXPOSED_TOOLS + listOf("sidesystem_exec", "memory_recall", "phone_save_note")).forEach { put(fn(it)) }
    }
    private val proto = PalomaAgentMcpProtocol(PalomaAgentMcpProtocol.toMcpTools(schemas)) { n, _ ->
        PalomaMcpToolResult("ran $n", imageBase64 = if (n == "phone_screen") "QUJD" else null)
    }

    private fun rpc(method: String, params: JSONObject? = null) =
        JSONObject().put("jsonrpc", "2.0").put("id", 1).put("method", method).apply { params?.let { put("params", it) } }

    @Test fun listsOnlyTheNinePhoneTools() {
        val tools = proto.handle(rpc("tools/list"))!!.getJSONObject("result").getJSONArray("tools")
        val names = (0 until tools.length()).map { tools.getJSONObject(it).getString("name") }
        assertEquals(PalomaAgentMcpProtocol.EXPOSED_TOOLS, names)
    }

    @Test fun refusesNonExposedTools() {
        for (n in listOf("sidesystem_exec", "memory_recall", "phone_save_note")) {
            val r = proto.handle(rpc("tools/call", JSONObject().put("name", n)))!!
            assertTrue(r.has("error"))
        }
    }

    @Test fun callReturnsTextAndImage() {
        val r = proto.handle(rpc("tools/call", JSONObject().put("name", "phone_screen")))!!
            .getJSONObject("result").getJSONArray("content")
        assertEquals("text", r.getJSONObject(0).getString("type"))
        assertEquals("image", r.getJSONObject(1).getString("type"))
    }

    @Test fun notificationsGetNoResponse() {
        assertNull(proto.handle(JSONObject().put("jsonrpc", "2.0").put("method", "notifications/initialized")))
    }
}

class PalomaAgentLeasesTest {
    @Test fun leaseExpiresAndRevokes() {
        var now = 1_000_000L
        PalomaAgentLeases.clock = { now }
        PalomaAgentLeases.revokeAll()
        val (_, token) = PalomaAgentLeases.mint(60, remote = false, label = "t", approvedVia = "test")
        assertNotNull(PalomaAgentLeases.validate(token))
        assertNull(PalomaAgentLeases.validate("plm_wrong"))
        now += 61_000
        assertNull(PalomaAgentLeases.validate(token))
        val (_, t2) = PalomaAgentLeases.mint(60, remote = true, label = "t", approvedVia = "test")
        assertTrue(PalomaAgentLeases.hasRemote())
        PalomaAgentLeases.revokeAll()
        assertNull(PalomaAgentLeases.validate(t2))
    }

    @Test fun ttlIsClamped() {
        assertEquals(PalomaAgentLeases.MAX_TTL_SEC, PalomaAgentLeases.clampTtl(999_999))
        assertEquals(PalomaAgentLeases.MIN_TTL_SEC, PalomaAgentLeases.clampTtl(1))
    }
}
