package de.mm20.launcher2.ui.starship.paloma

import org.json.JSONArray
import org.json.JSONObject

/** Result of one tool invocation, already shaped as MCP content. */
data class PalomaMcpToolResult(
    val text: String,
    val imageBase64: String? = null,
    val imageMime: String = "image/jpeg",
    val isError: Boolean = false,
)

/**
 * Transport-independent MCP (2025-03-26 Streamable HTTP, JSON response mode) JSON-RPC handler.
 * Only the exact phone_* tool set Paloma itself uses is exposed.
 */
class PalomaAgentMcpProtocol(
    private val tools: JSONArray,
    private val call: (name: String, args: JSONObject) -> PalomaMcpToolResult,
) {
    companion object {
        const val PROTOCOL_VERSION = "2025-03-26"

        val EXPOSED_TOOLS = listOf(
            "phone_open_app", "phone_open_url", "phone_screen", "phone_tap", "phone_type",
            "phone_gesture", "phone_take_photo", "phone_context", "phone_system",
        )

        /** Converts Paloma's OpenAI-style function schemas into MCP tool descriptors (allow-listed). */
        fun toMcpTools(openAiSchemas: JSONArray): JSONArray {
            val byName = HashMap<String, JSONObject>()
            for (i in 0 until openAiSchemas.length()) {
                val fn = openAiSchemas.optJSONObject(i)?.optJSONObject("function") ?: continue
                byName[fn.optString("name")] = fn
            }
            val out = JSONArray()
            for (name in EXPOSED_TOOLS) {
                val fn = byName[name] ?: continue
                val schema = JSONObject(fn.optJSONObject("parameters")?.toString() ?: "{\"type\":\"object\"}")
                // Tools accept a free-form progress comment (see Paloma system prompt).
                schema.optJSONObject("properties")?.let { p ->
                    if (!p.has("comment")) {
                        p.put("comment", JSONObject().put("type", "string")
                            .put("description", "Optional 3-6 word progress note shown on the phone's indicator"))
                    }
                }
                out.put(
                    JSONObject()
                        .put("name", name)
                        .put("description", fn.optString("description"))
                        .put("inputSchema", schema)
                )
            }
            return out
        }
    }

    /** Returns the JSON-RPC response, or null for notifications (HTTP 202, no body). */
    fun handle(request: JSONObject): JSONObject? {
        val id = request.opt("id")
        val method = request.optString("method")
        if (id == null || id == JSONObject.NULL) return null // notification
        return try {
            when (method) {
                "initialize" -> ok(id, JSONObject()
                    .put("protocolVersion", PROTOCOL_VERSION)
                    .put("capabilities", JSONObject().put("tools", JSONObject().put("listChanged", false)))
                    .put("serverInfo", JSONObject().put("name", "paloma-android").put("version", "1.0.0"))
                    .put("instructions", "Controls this Android phone via Paloma's phone_* tools. " +
                        "The user sees an 'Agent controlling phone' indicator and can stop you at any time."))
                "ping" -> ok(id, JSONObject())
                "tools/list" -> ok(id, JSONObject().put("tools", tools))
                "tools/call" -> {
                    val params = request.optJSONObject("params") ?: return err(id, -32602, "Missing params")
                    val name = params.optString("name")
                    if (name !in EXPOSED_TOOLS) return err(id, -32602, "Unknown tool: $name")
                    val r = call(name, params.optJSONObject("arguments") ?: JSONObject())
                    val content = JSONArray().put(JSONObject().put("type", "text").put("text", r.text))
                    if (r.imageBase64 != null) {
                        content.put(JSONObject().put("type", "image").put("data", r.imageBase64).put("mimeType", r.imageMime))
                    }
                    ok(id, JSONObject().put("content", content).put("isError", r.isError))
                }
                else -> err(id, -32601, "Method not found: $method")
            }
        } catch (t: Throwable) {
            err(id, -32603, "Internal error: ${t.message?.take(120)}")
        }
    }

    private fun ok(id: Any, result: JSONObject) =
        JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", result)

    private fun err(id: Any, code: Int, msg: String) =
        JSONObject().put("jsonrpc", "2.0").put("id", id)
            .put("error", JSONObject().put("code", code).put("message", msg))
}
