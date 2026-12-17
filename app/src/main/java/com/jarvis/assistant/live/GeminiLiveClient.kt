package com.jarvis.assistant.live

import android.util.Base64
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.jarvis.assistant.data.JarvisConstants
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

data class LiveFunctionCall(
    val id: String,
    val name: String,
    val args: JsonObject
)

interface GeminiLiveListener {
    fun onSetupComplete()
    fun onAudioChunk(pcm24k: ByteArray)
    fun onInterrupted()
    fun onTurnComplete()
    fun onToolCalls(calls: List<LiveFunctionCall>)
    fun onGoAway()
    fun onClosedOrFailed(code: Int?, reason: String, isFailure: Boolean)
}

class GeminiLiveClient(
    private val okHttpClient: OkHttpClient = defaultHttpClient()
) {
    @Volatile
    private var webSocket: WebSocket? = null

    fun connect(
        apiKey: String,
        voiceName: String,
        systemInstruction: String?,
        includeTools: Boolean,
        listener: GeminiLiveListener
    ) {
        disconnect()
        val request = Request.Builder()
            .url(ENDPOINT_PREFIX + apiKey.trim())
            .build()

        webSocket = okHttpClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) {
                val setupPayload = buildSetupPayload(voiceName, systemInstruction, includeTools)
                ws.send(setupPayload.toString())
            }

            override fun onMessage(ws: WebSocket, text: String) {
                handleJsonMessage(text, listener)
            }

            override fun onMessage(ws: WebSocket, bytes: ByteString) {
                // Gemini Live delivers UTF-8 JSON payloads inside binary WebSocket frames.
                handleJsonMessage(bytes.utf8(), listener)
            }

            override fun onClosing(ws: WebSocket, code: Int, reason: String) {
                ws.close(1000, null)
                listener.onClosedOrFailed(code, reason.ifBlank { "closed ($code)" }, isFailure = code != 1000)
            }

            override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                val httpCode = response?.code
                val msg = when {
                    httpCode != null -> "http $httpCode"
                    !t.message.isNullOrBlank() -> t.message!!.take(48)
                    else -> "connection failed"
                }
                listener.onClosedOrFailed(httpCode, msg, isFailure = true)
            }
        })
    }

    fun sendPcmChunk(pcm16k: ByteArray) {
        val ws = webSocket ?: return
        val encoded = Base64.encodeToString(pcm16k, Base64.NO_WRAP)
        val audioObj = JsonObject().apply {
            addProperty("mimeType", "audio/pcm;rate=16000")
            addProperty("data", encoded)
        }
        val realtimeInput = JsonObject().apply { add("audio", audioObj) }
        val root = JsonObject().apply { add("realtimeInput", realtimeInput) }
        ws.send(root.toString())
    }

    fun sendUserTextTurn(text: String) {
        val ws = webSocket ?: return
        val part = JsonObject().apply { addProperty("text", text) }
        val turn = JsonObject().apply {
            addProperty("role", "user")
            add("parts", JsonArray().apply { add(part) })
        }
        val clientContent = JsonObject().apply {
            add("turns", JsonArray().apply { add(turn) })
            addProperty("turnComplete", true)
        }
        val root = JsonObject().apply { add("clientContent", clientContent) }
        ws.send(root.toString())
    }

    fun sendToolResponses(responses: List<Pair<LiveFunctionCall, JsonObject>>) {
        val ws = webSocket ?: return
        val fnArray = JsonArray()
        for ((call, resultObj) in responses) {
            fnArray.add(JsonObject().apply {
                if (call.id.isNotEmpty()) addProperty("id", call.id)
                addProperty("name", call.name)
                add("response", resultObj)
            })
        }
        val toolResponse = JsonObject().apply { add("functionResponses", fnArray) }
        val root = JsonObject().apply { add("toolResponse", toolResponse) }
        ws.send(root.toString())
    }

    fun disconnect() {
        val ws = webSocket
        webSocket = null
        runCatching { ws?.close(1000, "done") }
    }

    private fun buildSetupPayload(
        voiceName: String,
        systemInstruction: String?,
        includeTools: Boolean
    ): JsonObject {
        val prebuilt = JsonObject().apply { addProperty("voiceName", voiceName) }
        val voiceConfig = JsonObject().apply { add("prebuiltVoiceConfig", prebuilt) }
        val speechConfig = JsonObject().apply { add("voiceConfig", voiceConfig) }
        val genConfig = JsonObject().apply {
            add("responseModalities", JsonArray().apply { add("AUDIO") })
            add("speechConfig", speechConfig)
        }

        val aad = JsonObject().apply {
            addProperty("disabled", false)
            addProperty("silenceDurationMs", 600)
        }
        val realtimeInputConfig = JsonObject().apply {
            add("automaticActivityDetection", aad)
        }

        val setup = JsonObject().apply {
            addProperty("model", JarvisConstants.GEMINI_LIVE_MODEL)
            add("generationConfig", genConfig)
            if (!systemInstruction.isNullOrBlank()) {
                add("systemInstruction", JsonObject().apply {
                    add("parts", JsonArray().apply {
                        add(JsonObject().apply { addProperty("text", systemInstruction) })
                    })
                })
            }
            add("realtimeInputConfig", realtimeInputConfig)
            add("inputAudioTranscription", JsonObject())
            if (includeTools) {
                add("tools", JsonArray().apply {
                    add(JsonObject().apply {
                        add("functionDeclarations", ToolSchemas.allDeclarations())
                    })
                })
            }
        }
        return JsonObject().apply { add("setup", setup) }
    }

    private fun handleJsonMessage(raw: String, listener: GeminiLiveListener) {
        val root = runCatching { JsonParser.parseString(raw).asJsonObject }.getOrNull() ?: return

        root.getAsJsonObject("error")?.let { errObj ->
            val code = errObj.get("code")?.asInt
            val msg = errObj.get("message")?.asString?.take(48) ?: "server error"
            listener.onClosedOrFailed(code, msg, isFailure = true)
            return
        }

        if (root.has("setupComplete")) {
            listener.onSetupComplete()
        }

        if (root.has("goAway")) {
            listener.onGoAway()
        }

        root.getAsJsonObject("serverContent")?.let { serverContent ->
            if (serverContent.get("interrupted")?.asBoolean == true) {
                listener.onInterrupted()
            }
            serverContent.getAsJsonObject("modelTurn")?.getAsJsonArray("parts")?.let { parts ->
                for (el in parts) {
                    val inlineData = el.asJsonObject.getAsJsonObject("inlineData") ?: continue
                    val mime = inlineData.get("mimeType")?.asString.orEmpty()
                    val b64 = inlineData.get("data")?.asString.orEmpty()
                    if (mime.startsWith("audio/") && b64.isNotEmpty()) {
                        val pcm = runCatching { Base64.decode(b64, Base64.DEFAULT) }.getOrNull()
                        if (pcm != null && pcm.isNotEmpty()) {
                            listener.onAudioChunk(pcm)
                        }
                    }
                }
            }
            if (serverContent.get("turnComplete")?.asBoolean == true) {
                listener.onTurnComplete()
            }
        }

        root.getAsJsonObject("toolCall")?.getAsJsonArray("functionCalls")?.let { callsArray ->
            val calls = callsArray.mapNotNull { el ->
                val obj = el.asJsonObject
                val name = obj.get("name")?.asString ?: return@mapNotNull null
                val id = obj.get("id")?.asString.orEmpty()
                val args = obj.getAsJsonObject("args") ?: JsonObject()
                LiveFunctionCall(id, name, args)
            }
            if (calls.isNotEmpty()) {
                listener.onToolCalls(calls)
            }
        }
    }

    companion object {
        private const val ENDPOINT_PREFIX =
            "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key="

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(20, TimeUnit.SECONDS)
            .build()

        fun testConnection(apiKey: String): Boolean {
            if (apiKey.isBlank()) return false
            val client = GeminiLiveClient()
            val latch = CountDownLatch(1)
            val ok = AtomicBoolean(false)

            client.connect(
                apiKey = apiKey,
                voiceName = JarvisConstants.DEFAULT_VOICE,
                systemInstruction = null,
                includeTools = false,
                listener = object : GeminiLiveListener {
                    override fun onSetupComplete() {
                        ok.set(true)
                        latch.countDown()
                    }

                    override fun onAudioChunk(pcm24k: ByteArray) {}
                    override fun onInterrupted() {}
                    override fun onTurnComplete() {}
                    override fun onToolCalls(calls: List<LiveFunctionCall>) {}
                    override fun onGoAway() {}
                    override fun onClosedOrFailed(code: Int?, reason: String, isFailure: Boolean) {
                        latch.countDown()
                    }
                }
            )

            latch.await(9, TimeUnit.SECONDS)
            client.disconnect()
            return ok.get()
        }
    }
}
