package com.jarvis.assistant

import com.jarvis.assistant.tools.FocusBlockCategory
import com.jarvis.assistant.tools.FocusGuard
import com.jarvis.assistant.wake.SpeakerVerifier
import com.jarvis.assistant.wake.VoiceMatchResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

class ExampleUnitTest {

    @Test
    fun speakerVerifier_matchesOwnerAndRejectsDifferentSpeaker() {
        val ownerSamples = listOf(122.0, 125.0, 127.0, 124.0).map { f0 ->
            val pcm = synthVoicePcm(f0Hz = f0, formantHz = 520.0 + (f0 - 122.0) * 2.0, amplitude = 0.45)
            SpeakerVerifier.extractUtterance(pcm)!!
        }
        val profile = SpeakerVerifier.buildProfile(ownerSamples)!!

        val ownerTestPcm = synthVoicePcm(f0Hz = 126.0, formantHz = 526.0, amplitude = 0.35)
        val ownerRes = SpeakerVerifier.verify(profile, ownerTestPcm, hasFallbackPin = true)
        assertTrue("Expected owner to verify, got $ownerRes", ownerRes is VoiceMatchResult.Verified)

        val closeMaleStrangerPcm = synthVoicePcm(f0Hz = 165.0, formantHz = 790.0, amplitude = 0.45)
        val strangerRes = SpeakerVerifier.verify(profile, closeMaleStrangerPcm, hasFallbackPin = true)
        assertTrue("Expected stranger rejection, got $strangerRes", strangerRes is VoiceMatchResult.StrangerRejected)
    }

    @Test
    fun focusGuard_blocksShortsInstagramAdultAllowsRegularYoutube() {
        assertEquals(FocusBlockCategory.INSTAGRAM, FocusGuard.checkUrl("https://www.instagram.com/direct/inbox/"))
        assertEquals(FocusBlockCategory.YOUTUBE_SHORTS, FocusGuard.checkUrl("https://www.youtube.com/shorts/abc123"))
        assertEquals(FocusBlockCategory.ADULT_CONTENT, FocusGuard.checkUrl("https://www.pornhub.com/view_video.php"))
        assertNull(FocusGuard.checkUrl("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertNull(FocusGuard.checkUrl("https://www.youtube.com/results?search_query=tarre"))
    }

    private fun synthVoicePcm(f0Hz: Double, formantHz: Double, amplitude: Double): ByteArray {
        val sampleRate = 16000
        val count = sampleRate // 1.0 second
        val bb = ByteBuffer.allocate(count * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until count) {
            val t = i.toDouble() / sampleRate
            val wave = (
                0.55 * sin(2.0 * PI * f0Hz * t) +
                    0.30 * sin(2.0 * PI * (f0Hz * 2.0) * t) +
                    0.25 * sin(2.0 * PI * formantHz * t) +
                    0.15 * sin(2.0 * PI * (formantHz * 1.8) * t)
                ) * amplitude
            val s = (wave.coerceIn(-0.99, 0.99) * 32767.0).toInt().toShort()
            bb.putShort(s)
        }
        return bb.array()
    }
}
