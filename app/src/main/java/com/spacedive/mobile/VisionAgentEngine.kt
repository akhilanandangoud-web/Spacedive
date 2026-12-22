package com.spacedive.mobile

import android.content.Context
import android.graphics.Bitmap
import android.util.Base64
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

data class AgentStep(
    val action: String,
    val x: Int = 0, val y: Int = 0,
    val x2: Int = 0, val y2: Int = 0,
    val text: String = "", val app: String = "",
    val say: String = "", val reason: String = ""
)

class VisionAgentEngine(private val context: Context) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(24, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    private val jsonType = "application/json; charset=utf-8".toMediaType()

    fun isWebQuestion(cmd: String): Boolean {
        val c = cmd.lowercase().trim()
        val actionHints = listOf(
            "open ", "play ", "search ", "tap ", "click ", "scroll ", "swipe ",
            "go ", "send ", "call ", "message ", "type ", "close ", "flip ", "snap ",
            "take ", "select ", "add ", "move ", "drag ", "post ", "share ", "story"
        )
        if (actionHints.any { c.contains(it) }) return false
        val questionHints = listOf(
            "what ", "who ", "when ", "where ", "why ", "how ", "price ", "weather",
            "score", "news", "latest", "tell me", "explain", "meaning of", "convert "
        )
        return questionHints.any { c.contains(it) } || c.endsWith("?")
    }

    fun answerWebQuestion(query: String): String {
        val groqKey = Prefs.getGroqKey(context)
        val geminiKey = Prefs.getGeminiKey(context)
        val preferGroq = Prefs.getProvider(context) == "groq"
        if (preferGroq && groqKey.isNotBlank()) {
            groqBrowserSearch(query, groqKey)?.let { return it }
            if (geminiKey.isNotBlank()) geminiWebSearch(query, geminiKey)?.let { return it }
        } else {
            if (geminiKey.isNotBlank()) geminiWebSearch(query, geminiKey)?.let { return it }
            if (groqKey.isNotBlank()) groqBrowserSearch(query, groqKey)?.let { return it }
        }
        return "Add your free Groq or Gemini key in Settings."
    }

    private fun groqBrowserSearch(query: String, apiKey: String): String? {
        for (model in listOf("openai/gpt-oss-20b", "openai/gpt-oss-120b")) {
            try {
                val payload = JSONObject().apply {
                    put("model", model); put("reasoning_effort", "low"); put("tool_choice", "required")
                    put("tools", JSONArray().put(JSONObject().put("type", "browser_search")))
                    put("messages", JSONArray().apply {
                        put(JSONObject().put("role", "system").put("content", "You are SpaceDive. Answer in 1 to 2 short spoken sentences."))
                        put(JSONObject().put("role", "user").put("content", query))
                    })
                }
                val req = Request.Builder()
                    .url("https://api.groq.com/openai/v1/chat/completions")
                    .addHeader("Authorization", "Bearer $apiKey")
                    .post(payload.toString().toRequestBody(jsonType)).build()
                val res: String? = client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val raw = resp.body?.string() ?: return@use null
                    JSONObject(raw).optJSONArray("choices")?.optJSONObject(0)
                        ?.optJSONObject("message")?.optString("content", "")?.trim()
                }
                if (!res.isNullOrBlank()) return res
            } catch (_: Throwable) {}
        }
        return null
    }

    private fun geminiWebSearch(query: String, apiKey: String): String? {
        for (model in listOf("gemini-2.5-flash-lite", "gemini-3.5-flash-lite", "gemini-3.8-flash")) {
            try {
                val payload = JSONObject().apply {
                    put("contents", JSONArray().put(
                        JSONObject().put("parts", JSONArray().put(
                            JSONObject().put("text", "Answer concisely in 1-2 short spoken sentences: $query")
                        ))
                    ))
                    put("tools", JSONArray().put(JSONObject().put("google_search", JSONObject())))
                    if (model == "gemini-2.5-flash-lite") {
                        put("generationConfig", JSONObject().put("thinkingConfig", JSONObject().put("thinkingBudget", 0)))
                    }
                }
                val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey"
                val req = Request.Builder().url(url).post(payload.toString().toRequestBody(jsonType)).build()
                val res: String? = client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val raw = resp.body?.string() ?: return@use null
                    JSONObject(raw).optJSONArray("candidates")?.optJSONObject(0)
                        ?.optJSONObject("content")?.optJSONArray("parts")?.optJSONObject(0)
                        ?.optString("text", "")?.trim()
                }
                if (!res.isNullOrBlank()) return res
            } catch (_: Throwable) {}
        }
        return null
    }

    fun decideNextStep(
        goal: String, screenW: Int, screenH: Int, uiTree: String,
        screenshot: Bitmap?, stepHistory: List<String>, sessionHistory: List<String>
    ): AgentStep {
        val groqKey = Prefs.getGroqKey(context)
        val geminiKey = Prefs.getGeminiKey(context)
        if (groqKey.isBlank() && geminiKey.isBlank()) return AgentStep("done", say = "Please add your API key in Settings.")

        val b64 = screenshot?.let { encodeBitmap(it) }
        val prompt = buildString {
            appendLine("You are SpaceDive, a live Android screen-control cursor agent.")
            appendLine("Screen: ${screenW}x${screenH}.")
            if (sessionHistory.isNotEmpty()) appendLine("Recent session: ${sessionHistory.takeLast(4).joinToString(" | ")}")
            appendLine("Current user request: $goal")
            if (stepHistory.isNotEmpty()) appendLine("Steps done for this request: ${stepHistory.joinToString(" -> ")}")
            appendLine("RULES:")
            appendLine("1. NEVER tap any microphone/voice-search button or [MIC-DO-NOT-TAP]. Always type via keyboard.")
            appendLine("2. Return ONLY one compact JSON object with keys: action, x, y, x2, y2, text, app, say, reason.")
            appendLine("3. Actions: tap, type, drag, swipe, open_app, back, home, wait, done.")
            appendLine("4. Use 'drag' (x,y -> x2,y2) to move stickers, text overlays, or sliders smoothly.")
            appendLine("5. For 'type', give x,y of input field and 'text' to enter (Enter is pressed automatically).")
            appendLine("6. When done, return action='done' and a very brief 'say' (or empty if obvious).")
            appendLine("UI Elements:\n$uiTree")
        }

        val preferGroq = Prefs.getProvider(context) == "groq"
        val rawJson = if (preferGroq && groqKey.isNotBlank()) {
            callGroqVision(prompt, b64, groqKey)
                ?: if (geminiKey.isNotBlank()) callGeminiVision(prompt, b64, geminiKey) else null
        } else {
            (if (geminiKey.isNotBlank()) callGeminiVision(prompt, b64, geminiKey) else null)
                ?: if (groqKey.isNotBlank()) callGroqVision(prompt, b64, groqKey) else null
        }
        return parseStep(rawJson)
    }

    private fun encodeBitmap(bmp: Bitmap): String {
        val maxW = 512
        val scaled = if (bmp.width > maxW) {
            val h = (bmp.height * (maxW.toFloat() / bmp.width)).toInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(bmp, maxW, h, true)
        } else bmp
        val baos = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, 60, baos)
        if (scaled !== bmp) scaled.recycle()
        return Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
    }

    private fun callGroqVision(prompt: String, b64: String?, apiKey: String): String? {
        return try {
            val contentArr = JSONArray().apply {
                put(JSONObject().put("type", "text").put("text", prompt))
                if (!b64.isNullOrBlank()) {
                    put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$b64")))
                }
            }
            val payload = JSONObject().apply {
                put("model", "qwen/qwen3.8-27b"); put("reasoning_effort", "none")
                put("response_format", JSONObject().put("type", "json_object")); put("temperature", 0.1)
                put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", contentArr)))
            }
            val req = Request.Builder()
                .url("https://api.groq.com/openai/v1/chat/completions")
                .addHeader("Authorization", "Bearer $apiKey")
                .post(payload.toString().toRequestBody(jsonType)).build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val raw = resp.body?.string() ?: return@use null
                JSONObject(raw).optJSONArray("choices")?.optJSONObject(0)
                    ?.optJSONObject("message")?.optString("content", "")
            }
        } catch (_: Throwable) { null }
    }

    private fun callGeminiVision(prompt: String, b64: String?, apiKey: String): String? {
        for (model in listOf("gemini-2.5-flash-lite", "gemini-3.5-flash-lite", "gemini-3.8-flash")) {
            try {
                val parts = JSONArray().apply {
                    put(JSONObject().put("text", prompt))
                    if (!b64.isNullOrBlank()) {
                        put(JSONObject().put("inline_data", JSONObject().put("mime_type", "image/jpeg").put("data", b64)))
                    }
                }
                val payload = JSONObject().apply {
                    put("contents", JSONArray().put(JSONObject().put("parts", parts)))
                    put("generationConfig", JSONObject().apply {
                        put("responseMimeType", "application/json"); put("temperature", 0.1)
                        if (model == "gemini-2.5-flash-lite") {
                            put("thinkingConfig", JSONObject().put("thinkingBudget", 0))
                        }
                    })
                }
                val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey"
                val req = Request.Builder().url(url).post(payload.toString().toRequestBody(jsonType)).build()
                val res: String? = client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val raw = resp.body?.string() ?: return@use null
                    JSONObject(raw).optJSONArray("candidates")?.optJSONObject(0)
                        ?.optJSONObject("content")?.optJSONArray("parts")?.optJSONObject(0)
                        ?.optString("text", "")
                }
                if (!res.isNullOrBlank()) return res
            } catch (_: Throwable) {}
        }
        return null
    }

    private fun parseStep(raw: String?): AgentStep {
        if (raw.isNullOrBlank()) return AgentStep("done")
        return try {
            val start = raw.indexOf('{'); val end = raw.lastIndexOf('}')
            val clean = if (start >= 0 && end > start) raw.substring(start, end + 1) else raw
            val obj = JSONObject(clean)
            AgentStep(
                action = obj.optString("action", "done").lowercase().trim(),
                x = obj.optInt("x", 0), y = obj.optInt("y", 0),
                x2 = obj.optInt("x2", 0), y2 = obj.optInt("y2", 0),
                text = obj.optString("text", ""), app = obj.optString("app", ""),
                say = obj.optString("say", ""), reason = obj.optString("reason", "")
            )
        } catch (_: Throwable) { AgentStep("done") }
    }
}
