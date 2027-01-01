package com.praxis.orbit.intelligence

import android.util.Log
import com.praxis.orbit.models.TaskIntent
import com.praxis.orbit.models.TaskResponse
import com.praxis.orbit.security.SilentByokSanitizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Option 3 (Streaming BYOK Engine): Instant < 0.8s Gemini-Live Conversational Engine.
 * - Uses the user's own Gemini API key (never hardcoded, stored locally)
 * - Streams Server-Sent Events (SSE) token-by-token straight into sentence-chunked TTS
 * - Maintains clean multi-turn roles (user/model) for long coherent conversations
 * - Runs SilentByokSanitizer on every outbound message so emails, phone numbers, and IDs never leave the phone.
 */
class StreamingByokSLMEngine(
    private val apiKeyProvider: () -> String,
    private val modelName: String = DEFAULT_MODEL
) : SLMEngine {

    override val engineName: String = "Orbit Live (BYOK Streaming)"
    override val isMock: Boolean = false

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .build()

    private val turns = ArrayDeque<Pair<String, String>>() // role ("user" | "model") -> sanitized text

    fun isConfigured(): Boolean = apiKeyProvider().trim().length >= 15

    fun clearSession() {
        turns.clear()
    }

    override suspend fun initialize(): Boolean = isConfigured()

    suspend fun converseStreaming(
        userInput: String,
        systemInstruction: String = "",
        onToken: (String) -> Unit
    ): String = withContext(Dispatchers.IO) {
        val apiKey = apiKeyProvider().trim()
        if (apiKey.length < 15) {
            return@withContext "Add your personal Gemini API key in Model Setup to enable instant Orbit Live mode."
        }

        val sanitized = SilentByokSanitizer.sanitizeForDeepReasoning(userInput).standaloneQuery
        if (sanitized.isBlank()) return@withContext "I'm listening — go ahead."

        turns.addLast("user" to sanitized)
        while (turns.size > MAX_ROLLING_TURNS) {
            turns.removeFirst()
        }

        val contentsArray = JSONArray()
        for ((role, text) in turns) {
            contentsArray.put(
                JSONObject().apply {
                    put("role", role)
                    put("parts", JSONArray().put(JSONObject().put("text", text)))
                }
            )
        }

        val sysText = buildString {
            appendLine("You are Orbit, a warm, candid, deeply perceptive personal AI assistant talking live with the user.")
            appendLine("Keep spoken replies crisp and human (1-3 short sentences), ask thoughtful follow-up questions when natural, and never invent calendar events or facts not explicitly provided.")
            if (systemInstruction.isNotBlank()) {
                appendLine(SilentByokSanitizer.sanitizeForDeepReasoning(systemInstruction).standaloneQuery)
            }
        }.trim()

        val payload = JSONObject().apply {
            put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", sysText))))
            put("contents", contentsArray)
            put(
                "generationConfig",
                JSONObject().apply {
                    put("temperature", 0.7)
                    put("topP", 0.9)
                    put("maxOutputTokens", 180)
                }
            )
        }

        val url = "https://generativelanguage.googleapis.com/v1beta/models/$modelName:streamGenerateContent?alt=sse&key=$apiKey"
        val request = Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        val startNs = System.nanoTime()
        var firstTokenMs = -1L
        val fullReply = StringBuilder()

        try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    val err = response.body?.string()?.take(120).orEmpty()
                    Log.e("OrbitEval", "BYOK_HTTP_ERROR | code=${response.code} | $err")
                    return@withContext "Orbit Live couldn't connect (HTTP ${response.code}). Switching back to local voice is always available."
                }
                val source = response.body?.source() ?: return@withContext "Empty response from Orbit Live."
                while (!source.exhausted()) {
                    val line = source.readUtf8Line() ?: break
                    if (!line.startsWith("data:")) continue
                    val jsonStr = line.removePrefix("data:").trim()
                    if (jsonStr.isEmpty() || jsonStr == "[DONE]") continue
                    val chunkText = extractTextFromSseChunk(jsonStr)
                    if (chunkText.isNotEmpty()) {
                        if (firstTokenMs < 0L) {
                            firstTokenMs = (System.nanoTime() - startNs) / 1_000_000L
                        }
                        fullReply.append(chunkText)
                        onToken(chunkText)
                    }
                }
            }
            val finalReply = fullReply.toString().trim()
            if (finalReply.isNotEmpty()) {
                turns.addLast("model" to finalReply)
                while (turns.size > MAX_ROLLING_TURNS) turns.removeFirst()
            }
            val totalMs = (System.nanoTime() - startNs) / 1_000_000L
            Log.d(
                "OrbitEval",
                "BYOK_LIVE | ttft=${firstTokenMs}ms | total=${totalMs}ms | turns=${turns.size} | input=\"$sanitized\" | reply=\"$finalReply\""
            )
            finalReply.ifBlank { "I'm here — say that one more time?" }
        } catch (t: Throwable) {
            Log.e("OrbitEval", "BYOK_STREAM_ERROR | ${t.message}", t)
            "Connection dropped for a second — I'm still here offline."
        }
    }

    override suspend fun converse(
        userInput: String,
        memoryContext: String,
        conversationHistory: String
    ): String {
        val combinedContext = buildString {
            if (memoryContext.isNotBlank()) append(memoryContext).append("\n\n")
            if (conversationHistory.isNotBlank()) append("Recent Conversation:\n").append(conversationHistory)
        }.trim()
        return converseStreaming(userInput, combinedContext) {}
    }

    override suspend fun converseInCall(
        userName: String,
        userInput: String,
        lifeDossier: String,
        conversationHistory: String,
        moodToneHint: String
    ): String = converseStreaming(
        userInput = userInput,
        systemInstruction = "User name: $userName. $moodToneHint\n$lifeDossier"
    ) {}

    override suspend fun extractTasks(userInput: String): TaskResponse {
        FastIntentRouter.routeOrNull(userInput)?.let { return it }
        return DeterministicTaskParser.parseOrNull(userInput) ?: TaskResponse(
            intent = TaskIntent.UNKNOWN,
            tasks = emptyList(),
            missingInformation = emptyList(),
            requiresClarification = false,
            requiresApproval = true,
            rawInput = userInput
        )
    }

    override fun release() {
        turns.clear()
    }

    companion object {
        const val DEFAULT_MODEL = "gemini-2.5-flash"
        private const val MAX_ROLLING_TURNS = 24

        internal fun extractTextFromSseChunk(jsonStr: String): String {
            return runCatching {
                val root = JSONObject(jsonStr)
                val candidates = root.optJSONArray("candidates") ?: return ""
                if (candidates.length() == 0) return ""
                val parts = candidates.getJSONObject(0)
                    .optJSONObject("content")
                    ?.optJSONArray("parts") ?: return ""
                buildString {
                    for (i in 0 until parts.length()) {
                        append(parts.getJSONObject(i).optString("text", ""))
                    }
                }
            }.getOrDefault("")
        }
    }
}
