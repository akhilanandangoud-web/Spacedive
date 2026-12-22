package com.spacedive.mobile

import android.util.Base64
import kotlinx.coroutines.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

class VisionAgentEngine(
    private val service: SpaceDiveAccessibilityService,
    private val scope: CoroutineScope
) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    private var activeJob: Job? = null
    private val steeringQueue = mutableListOf<String>()

    private val riskyKeywords = listOf(
        "send", "delete", "remove", "pay", "purchase", "buy", "checkout",
        "transfer", "uninstall", "post", "publish", "submit", "order", "call"
    )

    private val systemPrompt = """
You are SpaceDive, a fast real-time Android assistant that understands English, Telugu, and Hinglish.
You receive a live screenshot + compact UI node coordinates (0-1000 scale).
Return ONLY one JSON object:
{"thought":"brief","action":"tap|long_press|swipe|type|key|open_app|wait|guide|done","x":500,"y":500,"x2":500,"y2":200,"duration_ms":250,"text":"","press_enter":false,"key":"BACK","app":"","message":"","requires_confirmation":false}

Rules:
- Open apps directly with action="open_app" and the app's name (e.g. "Blinkit", "Instagram", "YouTube", "Gmail", "CapCut").
- Use the provided UI node coordinates when available for pinpoint taps.
- Set requires_confirmation=true before sending messages, posting comments, deleting, paying, or placing orders.
- If MODE is GUIDE ONLY, use action="guide" with x, y and a short message instead of tapping.
- When finished, return action="done" with a concise message.
""".trimIndent()

    fun submitUserPrompt(prompt: String) {
        // Mid-task steering if a task is already running!
        if (activeJob?.isActive == true) {
            synchronized(steeringQueue) { steeringQueue.add(prompt) }
            service.updateStatus("Steering: $prompt")
            return
        }
        steeringQueue.clear()
        activeJob = scope.launch { runTaskLoop(prompt) }
    }

    fun stopCurrentTask(reason: String) {
        activeJob?.cancel()
        activeJob = null
        service.updateStatus(reason)
    }

    private suspend fun runTaskLoop(goal: String) {
        // Instant local fast-path for simple "open <app>" / "go home" / "back" / "scroll"
        if (!Prefs.isGuideMode(service) && tryFastPath(goal)) return

        val history = mutableListOf<String>()
        val delayMs = when (Prefs.getSpeed(service)) {
            "deliberate" -> 1000L
            "balanced" -> 350L
            else -> 100L
        }

        service.updateStatus("Starting: $goal")

        for (step in 1..20) {
            if (!currentCoroutineContext().isActive) return
            val jpeg = service.captureScreenJpeg()
            if (jpeg == null) {
                service.updateStatus("Screen capture failed (Android 11+ required)")
                return
            }
            val uiTree = service.dumpCompactUiTree()
            val steers = synchronized(steeringQueue) { steeringQueue.toList() }

            val plan = try {
                withContext(Dispatchers.IO) { callVisionApi(goal, jpeg, uiTree, history, steers) }
            } catch (e: Exception) {
                service.updateStatus("API error: ${e.message?.take(60)}")
                return
            }

            val action = plan.optString("action", "done").lowercase()
            val thought = plan.optString("thought", "")
            val msg = plan.optString("message", "")
            service.updateStatus("Step $step: ${msg.ifEmpty { thought }.take(70)}")

            if (action == "done") {
                service.updateStatus(msg.ifEmpty { "Done!" })
                return
            }

            if (action == "guide") {
                val (px, py) = service.normToPx(plan.optDouble("x", 500.0), plan.optDouble("y", 500.0))
                service.showTapHighlight(px, py, msg.ifEmpty { "Tap here" })
                return
            }

            if (isRisky(plan)) {
                val allowed = awaitConfirmation("Action: $action", msg.ifEmpty { thought })
                if (!allowed) {
                    service.updateStatus("Action cancelled")
                    return
                }
            }

            val result = when (action) {
                "open_app" -> service.openAppByName(plan.optString("app", ""))
                "tap" -> service.performTap(plan.optDouble("x", 500.0), plan.optDouble("y", 500.0))
                "long_press" -> service.performTap(plan.optDouble("x", 500.0), plan.optDouble("y", 500.0), 650L)
                "swipe" -> service.performSwipe(
                    plan.optDouble("x", 500.0), plan.optDouble("y", 780.0),
                    plan.optDouble("x2", 500.0), plan.optDouble("y2", 220.0),
                    plan.optLong("duration_ms", 260L)
                )
                "type" -> service.performType(plan.optString("text", ""), plan.optBoolean("press_enter", false))
                "key" -> service.performSystemKey(plan.optString("key", "BACK"))
                "wait" -> { delay(plan.optLong("duration_ms", 600L).coerceIn(200L, 3000L)); "wait" }
                else -> "noop"
            }
            history.add("$step: $result ($thought)")
            delay(delayMs)
        }
        service.updateStatus("Reached max steps (20)")
    }

    private suspend fun tryFastPath(goal: String): Boolean {
        val g = goal.trim().lowercase().trimEnd('.', '!', '?')
        when (g) {
            "home", "go home" -> { service.performSystemKey("HOME"); service.updateStatus("Home"); return true }
            "back", "go back" -> { service.performSystemKey("BACK"); service.updateStatus("Back"); return true }
            "recents", "recent apps" -> { service.performSystemKey("RECENTS"); service.updateStatus("Recents"); return true }
            "scroll down" -> { service.performSwipe(500.0, 780.0, 500.0, 220.0); service.updateStatus("Scrolled down"); return true }
            "scroll up" -> { service.performSwipe(500.0, 220.0, 500.0, 780.0); service.updateStatus("Scrolled up"); return true }
        }
        val m = Regex("^(?:open|launch|start)\\s+([a-z0-9 ._-]+)$").find(g)
        if (m != null && !g.contains(" and ") && !g.contains(" to ")) {
            val res = service.openAppByName(m.groupValues[1])
            service.updateStatus(res)
            return true
        }
        return false
    }

    private fun isRisky(plan: JSONObject): Boolean {
        if (plan.optBoolean("requires_confirmation", false)) return true
        val blob = "${plan.optString("thought")} ${plan.optString("message")} ${plan.optString("text")}".lowercase()
        return riskyKeywords.any { Regex("\\b$it\\b").containsMatchIn(blob) }
    }

    private suspend fun awaitConfirmation(reason: String, detail: String): Boolean =
        suspendCancellableCoroutine { cont ->
            service.askUserConfirmation(reason, detail) { ok, _ ->
                if (cont.isActive) cont.resume(ok)
            }
        }

    private fun callVisionApi(
        goal: String,
        jpeg: ByteArray,
        uiTree: String,
        history: List<String>,
        steers: List<String>
    ): JSONObject {
        val apiKey = Prefs.getApiKey(service)
        require(apiKey.isNotBlank()) { "API key not set" }
        val b64 = Base64.encodeToString(jpeg, Base64.NO_WRAP)

        val prompt = buildString {
            appendLine("GOAL: $goal")
            if (Prefs.isGuideMode(service)) appendLine("MODE: GUIDE ONLY")
            val rules = Prefs.getCustomInstructions(service)
            if (rules.isNotBlank()) appendLine("CUSTOM RULES: $rules")
            if (steers.isNotEmpty()) appendLine("LIVE STEERING: ${steers.takeLast(3).joinToString(" | ")}")
            if (history.isNotEmpty()) appendLine("DONE:\n${history.takeLast(5).joinToString("\n")}")
            if (uiTree.isNotBlank()) appendLine("UI NODES:\n$uiTree")
        }

        val provider = Prefs.getProvider(service)
        return if (provider == "openai") callOpenAi(apiKey, prompt, b64) else callGemini(apiKey, prompt, b64)
    }

    private fun callGemini(apiKey: String, prompt: String, b64: String): JSONObject {
        val url = "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=$apiKey"
        val body = JSONObject().apply {
            put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt))))
            put("contents", JSONArray().put(JSONObject().apply {
                put("role", "user")
                put("parts", JSONArray().apply {
                    put(JSONObject().put("text", prompt))
                    put(JSONObject().put("inlineData", JSONObject().apply {
                        put("mimeType", "image/jpeg")
                        put("data", b64)
                    }))
                })
            }))
            put("generationConfig", JSONObject().apply {
                put("temperature", 0.0)
                put("maxOutputTokens", 200)
                put("responseMimeType", "application/json")
                put("thinkingConfig", JSONObject().put("thinkingBudget", 0))
            })
        }
        val req = Request.Builder()
            .url(url)
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val root = JSONObject(resp.body?.string().orEmpty())
            val text = root.getJSONArray("candidates").getJSONObject(0)
                .getJSONObject("content").getJSONArray("parts").getJSONObject(0).getString("text")
            return JSONObject(text.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim())
        }
    }

    private fun callOpenAi(apiKey: String, prompt: String, b64: String): JSONObject {
        val body = JSONObject().apply {
            put("model", "gpt-4o-mini")
            put("temperature", 0.0)
            put("max_tokens", 200)
            put("response_format", JSONObject().put("type", "json_object"))
            put("messages", JSONArray().apply {
                put(JSONObject().put("role", "system").put("content", systemPrompt))
                put(JSONObject().put("role", "user").put("content", JSONArray().apply {
                    put(JSONObject().put("type", "text").put("text", prompt))
                    put(JSONObject().put("type", "image_url").put("image_url",
                        JSONObject().put("url", "data:image/jpeg;base64,$b64")))
                }))
            })
        }
        val req = Request.Builder()
            .url("https://api.openai.com/v1/chat/completions")
            .header("Authorization", "Bearer $apiKey")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val root = JSONObject(resp.body?.string().orEmpty())
            val text = root.getJSONArray("choices").getJSONObject(0)
                .getJSONObject("message").getString("content")
            return JSONObject(text.trim())
        }
    }
}
