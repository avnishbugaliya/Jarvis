package com.jarvis.assistant.live

import android.content.Context
import com.jarvis.assistant.audio.AudioSessionRouter
import com.jarvis.assistant.audio.PcmPlayer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class VoicePreviewPlayer(private val context: Context) {

    @Volatile
    private var activeClient: GeminiLiveClient? = null
    @Volatile
    private var activePlayer: PcmPlayer? = null

    fun playPreview(
        apiKey: String,
        voiceName: String,
        onFinished: (Boolean) -> Unit
    ) {
        stop()
        if (apiKey.isBlank()) {
            onFinished(false)
            return
        }

        Thread({
            val router = AudioSessionRouter(context)
            val player = PcmPlayer()
            val client = GeminiLiveClient()
            activePlayer = player
            activeClient = client

            val doneLatch = CountDownLatch(1)
            var succeeded = false

            router.acquire()
            player.start()

            client.connect(
                apiKey = apiKey,
                voiceName = voiceName,
                systemInstruction = "Repeat the user prompt exactly and warmly.",
                includeTools = false,
                listener = object : GeminiLiveListener {
                    override fun onSetupComplete() {
                        client.sendUserTextTurn("Say only: Hi, this is my new voice.")
                    }

                    override fun onAudioChunk(pcm24k: ByteArray) {
                        succeeded = true
                        player.enqueue(pcm24k)
                    }

                    override fun onInterrupted() {
                        player.interrupt()
                    }

                    override fun onTurnComplete() {
                        doneLatch.countDown()
                    }

                    override fun onToolCalls(calls: List<LiveFunctionCall>) {}
                    override fun onGoAway() {}

                    override fun onClosedOrFailed(code: Int?, reason: String, isFailure: Boolean) {
                        doneLatch.countDown()
                    }
                }
            )

            doneLatch.await(12, TimeUnit.SECONDS)
            player.awaitDrain(3500)
            client.disconnect()
            player.stop()
            router.release()
            activeClient = null
            activePlayer = null
            onFinished(succeeded)
        }, "JarvisVoicePreview").start()
    }

    fun stop() {
        runCatching { activeClient?.disconnect() }
        runCatching { activePlayer?.stop() }
        activeClient = null
        activePlayer = null
    }
}
