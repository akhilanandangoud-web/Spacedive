package com.spacedive.mobile

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class VisionAgentEngine(
    private val context: Context,
    private val service: SpaceDiveAccessibilityService
) {
    @Volatile
    private var cancelled = false

    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    fun cancel() { cancelled = true }

    private fun resolveGroqKey(): String {
        val g = Prefs.getGroqApiKey(context)
        if (g.isNotBlank()) return g
        val fallback = Prefs.getApiKey(context)
        return if (fallback.startsWith("gsk_")) fallback else ""
    }

    suspend fun runGoal(goal: String) {
        cancelled = false
        val cleanGoal = goal.trim()
        if (cleanGoal.isEmpty()) return

        service.setWorking(true)
        try {
            if (tryInstantLocalCommand(cleanGoal)) return

            if (shouldUseGroqWebSearch(cleanGoal) && resolveGroqKey().isNotBlank()) {
                service.updateStatus("🌐 Searching live web (Groq)...")
                val answer = callGroqBrowserSearch(cleanGoal)
                if (!answer.isNullOrBlank()) {
                    service.updateStatus(answer)
                    service.speak(answer)
                    return
                }
            }

            var effectiveGoal = cleanGoal
            val openAndMatch = Regex("^(?:open|launch|start)\\s+([a-z0-9 ._]+?)\\s+(?:and|then)\\s+(.+)$", RegexOption.IGNORE_CASE)
                .find(cleanGoal)
            if (openAndMatch != null) {
                val appName = openAndMatch.groupValues[1].trim()
                val rest = openAndMatch.groupValues[2].trim()
                service.updateStatus("Opening $appName...")
                val res = service.openAppByName(appName)
                if (res.startsWith("Opened")) {
                    delay(1150L)
                    if (cancelled) return
                    if (tryInstantLocalCommand(rest)) return
                    effectiveGoal = rest
                }
            }

            val provider = Prefs.getProvider(context)
            val hasKey = if (provider == "groq") resolveGroqKey().isNotBlank() else Prefs.getApiKey(context).isNotBlank()
            if (!hasKey) {
                service.updateStatus("Paste Groq or Gemini API key in SpaceDive")
                service.speak("Please set your API key in SpaceDive.")
                return
            }

            val history = mutableListOf<String>()
            for (step in 1..10) {
                if (cancelled) { service.updateStatus("Stopped"); return }
                service.updateStatus("Step $step: Seeing screen...")
                val uiTree = service.dumpCompactUiTree(35)
                val jpeg = service.captureScreenJpeg(maxWidth = 480, quality = 48)
                if (cancelled) return

                val decision = queryVisionModel(effectiveGoal, uiTree, jpeg, history, step)
                if (decision == null) {
                    service.updateStatus("Network slow — try again")
                    return
                }

                val action = decision.optString("action", "").lowercase().trim()
                val say = decision.optString("say", "").trim()
                val reason = decision.optString("reason", action).trim()

                if (action == "web_search" && resolveGroqKey().isNotBlank()) {
                    val q = decision.optString("text", effectiveGoal)
                    service.updateStatus("🌐 Searching: $q")
                    val ans = callGroqBrowserSearch(q)
                    if (!ans.isNullOrBlank()) {
                        service.updateStatus(ans)
                        service.speak(ans)
                        return
                    }
                }
                if (action == "done") {
                    val msg = say.ifBlank { reason.ifBlank { "Done." } }
                    service.updateStatus(msg)
                    service.speak(msg)
                    return
                }
                if (action == "error") {
                    service.updateStatus(reason)
                    return
                }

                service.updateStatus(reason.ifBlank { action })
                val execResult = executeAction(decision)
                history.add("Step $step: $action -> $execResult")

                val waitMs = when (Prefs.getSpeed(context)) {
                    "fast" -> 550L
                    "deliberate" -> 1250L
                    else -> 850L
                }
                delay(waitMs)
            }
            service.updateStatus("Done")
        } finally {
            service.setWorking(false)
        }
    }

    private fun shouldUseGroqWebSearch(cmd: String): Boolean {
        val low = cmd.lowercase().trim()
        if (low.startsWith("web search ") || low.startsWith("search web ") || low.startsWith("ask web ") || low.startsWith("google ")) {
            return true
        }
        val uiWords = listOf("open ", "tap ", "click ", "scroll ", "swipe ", "play ", "type ", "send ", "whatsapp", "youtube", "instagram")
        if (uiWords.any { low.contains(it) }) return false
        val qStarts = listOf("what ", "who ", "when ", "where ", "why ", "how ", "latest ", "today ", "weather", "news", "score", "price of", "tell me ")
        return qStarts.any { low.startsWith(it) } || low.endsWith("?")
    }

    private suspend fun callGroqBrowserSearch(query: String): String? = withContext(Dispatchers.IO) {
        val key = resolveGroqKey()
        if (key.isBlank()) return@withContext null
        val custom = Prefs.getCustomInstructions(context)
        val sys = buildString {
            append("You are SpaceDive, a concise voice assistant. Answer in 1 to 2 crisp spoken sentences using live browser search results. No markdown, no bullet lists.")
            if (custom.isNotBlank()) append(" ").append(custom)
        }

        val models = listOf("openai/gpt-oss-20b", "openai/gpt-oss-120b")
        for (model in models) {
            if (cancelled) return@withContext null
            var ans: String? = null
            try {
                val payload = JSONObject()
                    .put("model", model)
                    .put("temperature", 0.5)
                    .put("max_completion_tokens", 1024)
                    .put("reasoning_effort", "low")
                    .put("tool_choice", "required")
                    .put("tools", JSONArray().put(JSONObject().put("type", "browser_search")))
                    .put("messages", JSONArray()
                        .put(JSONObject().put("role", "system").put("content", sys))
                        .put(JSONObject().put("role", "user").put("content", query)))

                val req = Request.Builder()
                    .url("https://api.groq.com/openai/v1/chat/completions")
                    .addHeader("Authorization", "Bearer $key")
                    .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()

                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val raw = resp.body?.string().orEmpty()
                    val content = JSONObject(raw)
                        .optJSONArray("choices")?.optJSONObject(0)
                        ?.optJSONObject("message")?.optString("content", "").orEmpty()
                    val cleaned = content
                        .replace(Regex("【[^】]*】"), "")
                        .replace(Regex("\\s+"), " ")
                        .trim()
                    if (cleaned.isNotBlank()) ans = cleaned
                }
            } catch (_: Throwable) {}
            if (ans != null) return@withContext ans
        }
        null
    }

    private suspend fun tryInstantLocalCommand(cmd: String): Boolean {
        val low = cmd.lowercase().trim()
        when {
            low == "go home" || low == "home" -> { service.performHome(); service.updateStatus("Home"); return true }
            low == "go back" || low == "back" -> { service.performBack(); service.updateStatus("Back"); return true }
            low == "recents" || low == "recent apps" -> { service.performRecents(); service.updateStatus("Recents"); return true }
            low.startsWith("scroll down") || low == "swipe up" -> {
                service.swipeNormalized(500.0, 760.0, 500.0, 260.0, 260L); service.updateStatus("Scrolled down"); return true
            }
            low.startsWith("scroll up") || low == "swipe down" -> {
                service.swipeNormalized(500.0, 280.0, 500.0, 780.0, 260L); service.updateStatus("Scrolled up"); return true
            }
            low.startsWith("swipe left") -> {
                service.swipeNormalized(820.0, 500.0, 180.0, 500.0, 240L); service.updateStatus("Swiped left"); return true
            }
            low.startsWith("swipe right") -> {
                service.swipeNormalized(180.0, 500.0, 820.0, 500.0, 240L); service.updateStatus("Swiped right"); return true
            }
        }

        if ((low.startsWith("open ") || low.startsWith("launch ")) && !low.contains(" and ") && !low.contains(" then ")) {
            val target = cmd.substringAfter(" ").trim()
            val opened = service.openAppByName(target)
            if (opened.startsWith("Opened")) { service.updateStatus(opened); return true }
            if (service.tapNodeByText(target)) { service.updateStatus("Opened $target"); return true }
        }

        if (!low.startsWith("search web ") && !low.startsWith("web search ")) {
            val searchMatch = Regex("^(?:search(?:\\s+for)?|find)\\s+(.+)$", RegexOption.IGNORE_CASE).find(cmd)
            if (searchMatch != null) {
                val query = searchMatch.groupValues[1].trim()
                if (query.isNotEmpty() && service.quickLocalSearch(query)) {
                    service.updateStatus("Searched: $query")
                    return true
                }
            }
        }

        val tapMatch = Regex("^(?:tap|click|press|play|select)\\s+(.+)$", RegexOption.IGNORE_CASE).find(cmd)
        if (tapMatch != null) {
            val target = tapMatch.groupValues[1].trim()
            if (target.isNotEmpty() && service.tapNodeByText(target)) {
                service.updateStatus("Tapped $target")
                return true
            }
        }
        return false
    }

    private suspend fun executeAction(d: JSONObject): String {
        return when (d.optString("action", "").lowercase().trim()) {
            "open_app" -> service.openAppByName(d.optString("app", ""))
            "tap" -> {
                val nx = d.optDouble("x", -1.0); val ny = d.optDouble("y", -1.0)
                if (nx >= 0 && ny >= 0) {
                    val (px, py) = service.normToPx(nx, ny)
                    service.showTapHighlight(px, py)
                    service.tapPx(px, py)
                    "Tapped ($nx,$ny)"
                } else {
                    val t = d.optString("text", "")
                    if (service.tapNodeByText(t)) "Tapped $t" else "Tap failed"
                }
            }
            "tap_text" -> {
                val t = d.optString("text", "")
                if (service.tapNodeByText(t)) "Tapped $t" else "Not found: $t"
            }
            "search" -> {
                val q = d.optString("text", "")
                if (service.quickLocalSearch(q)) "Searched $q" else "Search box not found"
            }
            "type" -> service.typeTextInFocusedOrSearch(d.optString("text", ""), d.optBoolean("submit", true))
            "swipe" -> {
                service.swipeNormalized(
                    d.optDouble("x1", 500.0), d.optDouble("y1", 750.0),
                    d.optDouble("x2", 500.0), d.optDouble("y2", 250.0),
                    d.optLong("duration", 260L)
                )
                "Swiped"
            }
            "back" -> { service.performBack(); "Back" }
            "home" -> { service.performHome(); "Home" }
            "wait" -> { delay(900L); "Waited" }
            else -> "Ignored"
        }
    }

    private suspend fun queryVisionModel(
        goal: String, uiTree: String, jpeg: ByteArray?, history: List<String>, step: Int
    ): JSONObject? = withContext(Dispatchers.IO) {
        val provider = Prefs.getProvider(context)
        val custom = Prefs.getCustomInstructions(context)

        val sysPrompt = buildString {
            append("You are SpaceDive, an ultra-fast Android phone control agent. Always act immediately (Action Mode only).\n")
            append("CRITICAL RULES:\n")
            append("1. KEYBOARD-ONLY SEARCH: NEVER tap any microphone, voice search, or [MIC-DO-NOT-TAP] icon. To search inside an app, use action \"search\" with \"text\", OR tap the text search box and use \"type\".\n")
            append("2. Return ONLY ONE raw JSON object (no markdown, no explanation).\n")
            append("Allowed actions:\n")
            append("- {\"action\":\"open_app\",\"app\":\"YouTube\",\"reason\":\"Opening YouTube\"}\n")
            append("- {\"action\":\"search\",\"text\":\"query\",\"reason\":\"Searching query\"}\n")
            append("- {\"action\":\"web_search\",\"text\":\"query\",\"reason\":\"Searching live web\"}\n")
            append("- {\"action\":\"tap\",\"x\":500,\"y\":300,\"reason\":\"Tapping item\"} (x,y in 0..1000)\n")
            append("- {\"action\":\"tap_text\",\"text\":\"exact label\",\"reason\":\"Tapping button\"}\n")
            append("- {\"action\":\"type\",\"text\":\"hello\",\"submit\":true,\"reason\":\"Typing\"}\n")
            append("- {\"action\":\"swipe\",\"x1\":500,\"y1\":750,\"x2\":500,\"y2\":250,\"reason\":\"Scrolling\"}\n")
            append("- {\"action\":\"back\",\"reason\":\"Going back\"} or {\"action\":\"home\",\"reason\":\"Going home\"}\n")
            append("- {\"action\":\"done\",\"say\":\"Short spoken reply\",\"reason\":\"Completed\"}\n")
            if (custom.isNotBlank()) append("User standing instructions: ").append(custom).append("\n")
        }

        val userPrompt = buildString {
            append("Goal: ").append(goal).append("\nStep: ").append(step).append("\n")
            if (history.isNotEmpty()) append("Previous steps:\n").append(history.takeLast(4).joinToString("\n")).append("\n")
            if (uiTree.isNotBlank()) append("Visible UI nodes (0..1000 coords):\n").append(uiTree)
        }

        when (provider) {
            "groq" -> callGroqVision(resolveGroqKey(), sysPrompt, userPrompt, jpeg)
            "openai" -> callOpenAi(Prefs.getApiKey(context), sysPrompt, userPrompt, jpeg)
            else -> callGeminiWithFallback(Prefs.getApiKey(context), sysPrompt, userPrompt, jpeg)
        }
    }

    private fun callGroqVision(
        apiKey: String, sysPrompt: String, userPrompt: String, jpeg: ByteArray?
    ): JSONObject? {
        try {
            val contentArr = JSONArray().apply {
                put(JSONObject().put("type", "text").put("text", userPrompt))
                if (jpeg != null) {
                    val b64 = Base64.encodeToString(jpeg, Base64.NO_WRAP)
                    put(JSONObject().put("type", "image_url")
                        .put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$b64")))
                }
            }
            val payload = JSONObject()
                .put("model", "qwen/qwen3.8-27b")
                .put("temperature", 0.1)
                .put("max_completion_tokens", 240)
                .put("reasoning_effort", "none")
                .put("response_format", JSONObject().put("type", "json_object"))
                .put("messages", JSONArray()
                    .put(JSONObject().put("role", "system").put("content", sysPrompt))
                    .put(JSONObject().put("role", "user").put("content", contentArr)))

            val req = Request.Builder()
                .url("https://api.groq.com/openai/v1/chat/completions")
                .addHeader("Authorization", "Bearer $apiKey")
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            http.newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) return JSONObject().put("action", "error").put("reason", "Groq HTTP ${resp.code}")
                val txt = JSONObject(bodyStr)
                    .optJSONArray("choices")?.optJSONObject(0)
                    ?.optJSONObject("message")?.optString("content", "").orEmpty()
                return extractJsonObject(txt)
            }
        } catch (t: Throwable) {
            return JSONObject().put("action", "error").put("reason", "Groq error: ${t.message?.take(36)}")
        }
    }

    private fun callGeminiWithFallback(
        apiKey: String, sysPrompt: String, userPrompt: String, jpeg: ByteArray?
    ): JSONObject? {
        val models = listOf(
            "gemini-2.5-flash-lite" to true,
            "gemini-3.5-flash-lite" to false,
            "gemini-3.8-flash" to false
        )
        val b64 = jpeg?.let { Base64.encodeToString(it, Base64.NO_WRAP) }
        var lastErr = "timeout"

        for ((model, disableThinking) in models) {
            if (cancelled) return null
            var resultObj: JSONObject? = null
            try {
                val parts = JSONArray().apply {
                    put(JSONObject().put("text", userPrompt))
                    if (b64 != null) {
                        put(JSONObject().put("inline_data", JSONObject()
                            .put("mime_type", "image/jpeg").put("data", b64)))
                    }
                }
                val genCfg = JSONObject()
                    .put("temperature", 0.1)
                    .put("maxOutputTokens", 220)
                    .put("responseMimeType", "application/json")
                if (disableThinking) genCfg.put("thinkingConfig", JSONObject().put("thinkingBudget", 0))

                val payload = JSONObject()
                    .put("system_instruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", sysPrompt))))
                    .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
                    .put("generationConfig", genCfg)

                val req = Request.Builder()
                    .url("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey")
                    .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()

                http.newCall(req).execute().use { resp ->
                    val bodyStr = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) { lastErr = "HTTP ${resp.code}"; return@use }
                    val txt = JSONObject(bodyStr)
                        .optJSONArray("candidates")?.optJSONObject(0)
                        ?.optJSONObject("content")?.optJSONArray("parts")
                        ?.optJSONObject(0)?.optString("text", "").orEmpty()
                    val parsed = extractJsonObject(txt)
                    if (parsed != null) resultObj = parsed else lastErr = "bad json"
                }
            } catch (t: Throwable) {
                lastErr = t.message?.take(40) ?: "timeout"
            }
            if (resultObj != null) return resultObj
        }
        return JSONObject().put("action", "error").put("reason", "Network busy ($lastErr)")
    }

    private fun callOpenAi(
        apiKey: String, sysPrompt: String, userPrompt: String, jpeg: ByteArray?
    ): JSONObject? {
        try {
            val contentArr = JSONArray().apply {
                put(JSONObject().put("type", "text").put("text", userPrompt))
                if (jpeg != null) {
                    val b64 = Base64.encodeToString(jpeg, Base64.NO_WRAP)
                    put(JSONObject().put("type", "image_url")
                        .put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$b64").put("detail", "low")))
                }
            }
            val payload = JSONObject()
                .put("model", "gpt-4o-mini")
                .put("temperature", 0.1)
                .put("max_tokens", 220)
                .put("response_format", JSONObject().put("type", "json_object"))
                .put("messages", JSONArray()
                    .put(JSONObject().put("role", "system").put("content", sysPrompt))
                    .put(JSONObject().put("role", "user").put("content", contentArr)))

            val req = Request.Builder()
                .url("https://api.openai.com/v1/chat/completions")
                .addHeader("Authorization", "Bearer $apiKey")
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            http.newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) return JSONObject().put("action", "error").put("reason", "OpenAI HTTP ${resp.code}")
                val txt = JSONObject(bodyStr)
                    .optJSONArray("choices")?.optJSONObject(0)
                    ?.optJSONObject("message")?.optString("content", "").orEmpty()
                return extractJsonObject(txt)
            }
        } catch (t: Throwable) {
            return JSONObject().put("action", "error").put("reason", "OpenAI error: ${t.message?.take(40)}")
        }
    }

    private fun extractJsonObject(raw: String): JSONObject? {
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return try { JSONObject(raw.substring(start, end + 1)) } catch (_: Throwable) { null }
    }
}
