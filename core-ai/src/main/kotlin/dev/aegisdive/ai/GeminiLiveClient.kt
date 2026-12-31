package dev.aegisdive.ai

import dev.aegisdive.safety.NetworkGuard
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.Base64
import java.util.concurrent.TimeUnit

/**
 * Gemini Live 1 (`gemini-live-1`) WebSocket client over `v1beta` `BidiGenerateContent`.
 *
 * Designed specifically for:
 * - Natural Hinglish / Hindi + English code-switching (70+ languages on `gemini-live-1`).
 * - Preserving the Free Tier 20 RPD session cap by keeping one connection per active task.
 * - Full-duplex voice barge-in (`serverContent.interrupted` clears queued 24 kHz audio).
 * - Proper `BidiGenerateContent` field casing: UPPERCASE `thinkingLevel` (`"LOW"`/`"MINIMAL"`),
 *   `NON_BLOCKING` function declarations, and waiting for `interactionStatus == "IDLE"`.
 * - Key sent via `x-goog-api-key` header (never leaked into URL query strings).
 * - Filters tiny leading zero-byte PCM chunks (<= 4 bytes) before playback/TTFA.
 */
class GeminiLiveClient(
    private val voiceName: String = AiModels.DEFAULT_LIVE_VOICE,
    private val thinkingLevel: String = "LOW", // MUST be UPPERCASE on BidiGenerateContent!
    private val httpClient: OkHttpClient = defaultHttpClient(),
) : RealtimeVoiceClient {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private var webSocket: WebSocket? = null
    private var activeListener: RealtimeVoiceListener? = null
    private var firstAudioChunkSeen = false

    override fun connect(
        apiKey: String,
        systemInstruction: String,
        networkPolicy: NetworkGuard.Policy,
        listener: RealtimeVoiceListener,
    ) {
        disconnect()
        val safeWsUrl = NetworkGuard.requireAllowedEndpoint(
            rawUrl = WS_ENDPOINT,
            policy = networkPolicy,
            enforceDefaultAllowlist = true,
        )
        require(apiKey.isNotBlank()) { "Gemini API key is required for Live mode." }
        activeListener = listener
        firstAudioChunkSeen = false

        val request = Request.Builder()
            .url(safeWsUrl)
            .addHeader("x-goog-api-key", apiKey.trim())
            .build()

        webSocket = httpClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val setupJson = buildSetupFrame(systemInstruction)
                webSocket.send(setupJson)
                listener.onConnected()
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleIncomingFrame(text, listener)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                listener.onError("Live connection error (${response?.code ?: "network"})")
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                listener.onClosed(reason.ifBlank { "code=$code" })
            }
        })
    }

    internal fun buildSetupFrame(systemInstruction: String): String {
        val safeThinking = thinkingLevel.uppercase().takeIf { it in setOf("MINIMAL", "LOW", "MEDIUM", "HIGH") } ?: "LOW"
        val setup = buildJsonObject {
            put("setup", buildJsonObject {
                put("model", "models/${AiModels.LIVE_1}")
                put("generationConfig", buildJsonObject {
                    put("responseModalities", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("AUDIO")) })
                    put("thinkingConfig", buildJsonObject {
                        put("thinkingLevel", safeThinking)
                    })
                    put("speechConfig", buildJsonObject {
                        put("voiceConfig", buildJsonObject {
                            put("prebuiltVoiceConfig", buildJsonObject {
                                put("voiceName", voiceName)
                            })
                        })
                    })
                })
                put("inputAudioTranscription", buildJsonObject {})
                put("outputAudioTranscription", buildJsonObject {})
                put("systemInstruction", buildJsonObject {
                    put("parts", buildJsonArray {
                        add(buildJsonObject { put("text", systemInstruction) })
                    })
                })
                put("tools", buildJsonArray {
                    add(buildJsonObject {
                        put("functionDeclarations", buildJsonArray {
                            add(buildJsonObject {
                                put("name", "propose_phone_action")
                                put("description", "Request AegisDive's deterministic Safety Firewall and Decision 2 gate to execute or guide one phone UI action.")
                                put("behavior", "NON_BLOCKING")
                                put("parameters", buildJsonObject {
                                    put("type", "OBJECT")
                                    put("properties", buildJsonObject {
                                        put("action_type", buildJsonObject { put("type", "STRING") })
                                        put("node_id", buildJsonObject { put("type", "INTEGER") })
                                        put("text", buildJsonObject { put("type", "STRING") })
                                        put("risk", buildJsonObject { put("type", "STRING") })
                                        put("reason", buildJsonObject { put("type", "STRING") })
                                    })
                                    put("required", buildJsonArray {
                                        add(kotlinx.serialization.json.JsonPrimitive("action_type"))
                                        add(kotlinx.serialization.json.JsonPrimitive("risk"))
                                    })
                                })
                            })
                        })
                    })
                })
            })
        }
        return json.encodeToString(JsonObject.serializer(), setup)
    }

    internal fun handleIncomingFrame(raw: String, listener: RealtimeVoiceListener) {
        if (raw.length > MAX_FRAME_BYTES) {
            listener.onError("Oversized Live frame rejected.")
            return
        }
        runCatching {
            val root = json.parseToJsonElement(raw).jsonObject
            root["serverContent"]?.jsonObject?.let { sc ->
                if (sc["interrupted"]?.jsonPrimitive?.content == "true") {
                    firstAudioChunkSeen = false
                    listener.onInterrupted()
                }
                sc["inputTranscription"]?.jsonObject?.get("text")?.jsonPrimitive?.content?.let {
                    if (it.isNotEmpty()) listener.onTranscript("user", it, isFinal = true)
                }
                sc["outputTranscription"]?.jsonObject?.get("text")?.jsonPrimitive?.content?.let {
                    if (it.isNotEmpty()) listener.onTranscript("model", it, isFinal = true)
                }
                sc["modelTurn"]?.jsonObject?.get("parts")?.jsonArray?.forEach { partEl ->
                    val inline = partEl.jsonObject["inlineData"]?.jsonObject ?: return@forEach
                    val mime = inline["mimeType"]?.jsonPrimitive?.content.orEmpty()
                    val dataB64 = inline["data"]?.jsonPrimitive?.content ?: return@forEach
                    if (mime.startsWith("audio/")) {
                        val bytes = Base64.getDecoder().decode(dataB64)
                        // Filter tiny leading zero-byte PCM chunks per Gemini Live 1 skill rule
                        if (!firstAudioChunkSeen && bytes.size <= 4 && bytes.all { it == 0.toByte() }) {
                            return@forEach
                        }
                        firstAudioChunkSeen = true
                        listener.onAudioChunk24k(bytes)
                    }
                }
                val status = sc["interactionStatus"]?.jsonPrimitive?.content
                val turnComplete = sc["turnComplete"]?.jsonPrimitive?.content == "true"
                if (status == "IDLE" || (thinkingLevel.equals("MINIMAL", true) && turnComplete)) {
                    firstAudioChunkSeen = false
                    listener.onTurnIdle()
                }
            }
            root["toolCall"]?.jsonObject?.get("functionCalls")?.jsonArray?.forEach { fcEl ->
                val fc = fcEl.jsonObject
                val id = fc["id"]?.jsonPrimitive?.content.orEmpty()
                val name = fc["name"]?.jsonPrimitive?.content.orEmpty()
                val args = fc["args"]?.toString().orEmpty()
                if (id.isNotEmpty() && name.isNotEmpty()) {
                    listener.onToolCall(id, name, args)
                }
            }
        }.onFailure {
            listener.onError("Malformed Live frame.")
        }
    }

    override fun sendAudioChunk16k(pcmBytes: ByteArray) {
        if (pcmBytes.isEmpty()) return
        val b64 = Base64.getEncoder().encodeToString(pcmBytes)
        val frame = buildJsonObject {
            put("realtimeInput", buildJsonObject {
                put("audio", buildJsonObject {
                    put("mimeType", "audio/pcm;rate=16000")
                    put("data", b64)
                })
            })
        }
        webSocket?.send(json.encodeToString(JsonObject.serializer(), frame))
    }

    override fun sendScreenContextText(wrappedScreenJson: String) {
        val frame = buildJsonObject {
            put("realtimeInput", buildJsonObject {
                put("text", wrappedScreenJson)
            })
        }
        webSocket?.send(json.encodeToString(JsonObject.serializer(), frame))
    }

    override fun sendImmediateTextBargeIn(text: String) {
        val frame = buildJsonObject {
            put("realtimeInput", buildJsonObject {
                put("text", text)
            })
        }
        webSocket?.send(json.encodeToString(JsonObject.serializer(), frame))
    }

    override fun sendToolResult(callId: String, name: String, resultJson: String, isError: Boolean) {
        val frame = buildJsonObject {
            put("toolResponse", buildJsonObject {
                put("functionResponses", buildJsonArray {
                    add(buildJsonObject {
                        put("id", callId)
                        put("name", name)
                        put("response", buildJsonObject {
                            put("is_error", isError)
                            put("result", resultJson)
                        })
                    })
                })
            })
        }
        webSocket?.send(json.encodeToString(JsonObject.serializer(), frame))
    }

    override fun sendAudioStreamEnd() {
        val frame = buildJsonObject {
            put("realtimeInput", buildJsonObject {
                put("audioStreamEnd", true)
            })
        }
        webSocket?.send(json.encodeToString(JsonObject.serializer(), frame))
    }

    override fun disconnect() {
        webSocket?.close(1000, "Client stopped")
        webSocket = null
        activeListener = null
    }

    companion object {
        const val MAX_FRAME_BYTES = 2 * 1024 * 1024
        const val WS_ENDPOINT =
            "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS) // streaming WS
            .pingInterval(25, TimeUnit.SECONDS)
            .build()
    }
}
