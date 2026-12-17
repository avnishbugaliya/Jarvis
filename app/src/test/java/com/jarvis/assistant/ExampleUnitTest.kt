package com.jarvis.assistant

import com.jarvis.assistant.live.PromptBuilder
import com.jarvis.assistant.termux.TermuxCommandValidator
import com.jarvis.assistant.termux.TermuxNaturalLanguageParser
import com.jarvis.assistant.termux.TermuxSafetyTier
import com.jarvis.assistant.termux.TermuxValidationResult
import com.jarvis.assistant.tools.FocusBlockCategory
import com.jarvis.assistant.tools.FocusGuard
import com.jarvis.assistant.wake.SpeakerVerifier
import com.jarvis.assistant.wake.VoiceMatchResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

class ExampleUnitTest {

    @Test
    fun speakerVerifier_matchesOwnerAdaptsAndRejectsDifferentSpeaker() {
        val ownerSamples = listOf(122.0, 125.0, 127.0, 124.0).map { f0 ->
            val pcm = synthVoicePcm(f0Hz = f0, formantHz = 520.0 + (f0 - 122.0) * 2.0, amplitude = 0.45)
            SpeakerVerifier.extractUtterance(pcm)!!
        }
        val profile = SpeakerVerifier.buildProfile(ownerSamples)!!

        // Slightly quieter & shifted owner utterance should still match reliably
        val ownerTestPcm = synthVoicePcm(f0Hz = 131.0, formantHz = 532.0, amplitude = 0.25)
        val ownerRes = SpeakerVerifier.verify(profile, ownerTestPcm, hasFallbackPin = true)
        assertTrue("Expected owner to verify, got $ownerRes", ownerRes is VoiceMatchResult.Verified)

        val adapted = SpeakerVerifier.adaptProfile(profile, (ownerRes as VoiceMatchResult.Verified).utterance!!)
        assertEquals(5, adapted.samples.size)
        assertEquals(4, adapted.anchorCount)

        // Different vocal tract & pitch stranger should be rejected even with balanced sensitivity
        val closeMaleStrangerPcm = synthVoicePcm(f0Hz = 178.0, formantHz = 840.0, amplitude = 0.45)
        val strangerRes = SpeakerVerifier.verify(adapted, closeMaleStrangerPcm, hasFallbackPin = true)
        assertTrue("Expected stranger rejection, got $strangerRes", strangerRes is VoiceMatchResult.StrangerRejected)
    }

    @Test
    fun promptBuilder_usesIstAndBossPersona() {
        val customPrompt = PromptBuilder.build(
            userName = "Gaurav",
            seriousTitle = "Sir Xtray",
            focusModeEnabled = true
        )
        assertTrue("Prompt should include IST", customPrompt.contains("IST"))
        assertTrue("Prompt should include Gaurav", customPrompt.contains("Gaurav"))
        assertTrue("Prompt should include Sir Xtray", customPrompt.contains("Sir Xtray"))
        assertTrue("Prompt should include Boss", customPrompt.contains("Boss"))

        val unsetPrompt = PromptBuilder.build(focusModeEnabled = true)
        assertTrue("Unset prompt should include IST", unsetPrompt.contains("IST"))
        assertTrue("Unset prompt should include Boss", unsetPrompt.contains("Boss"))
        assertTrue("Unset prompt should guide voice name saving", unsetPrompt.contains("set_user_name"))
    }

    @Test
    fun focusGuard_blocksShortsInstagramAdultAllowsRegularYoutube() {
        assertEquals(FocusBlockCategory.INSTAGRAM, FocusGuard.checkUrl("https://www.instagram.com/direct/inbox/"))
        assertEquals(FocusBlockCategory.YOUTUBE_SHORTS, FocusGuard.checkUrl("https://www.youtube.com/shorts/abc123"))
        assertEquals(FocusBlockCategory.ADULT_CONTENT, FocusGuard.checkUrl("https://www.pornhub.com/view_video.php"))
        assertNull(FocusGuard.checkUrl("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertNull(FocusGuard.checkUrl("https://www.youtube.com/results?search_query=tarre"))
    }

    @Test
    fun termuxValidator_blocksInjectionAndClassifiesSafety() {
        // Safe routine command runs in background
        val safeRes = TermuxCommandValidator.validate(
            executable = "ls",
            arguments = listOf("-la", "~/projects"),
            requestedWorkdir = null,
            currentWorkdir = TermuxCommandValidator.TERMUX_HOME
        ) as TermuxValidationResult.Valid
        assertEquals("${TermuxCommandValidator.TERMUX_BIN}/ls", safeRes.command.executablePath)
        assertEquals(TermuxSafetyTier.SAFE, safeRes.command.safetyTier)
        assertTrue(safeRes.command.runInBackground)

        // Interactive tool auto-selects foreground
        val interactiveRes = TermuxCommandValidator.validate(
            executable = "nano",
            arguments = listOf("notes.txt"),
            requestedWorkdir = null,
            currentWorkdir = TermuxCommandValidator.TERMUX_HOME
        ) as TermuxValidationResult.Valid
        assertFalse(interactiveRes.command.runInBackground)

        // Destructive command requires confirmation
        val rmRes = TermuxCommandValidator.validate(
            executable = "rm",
            arguments = listOf("-r", "old_folder"),
            requestedWorkdir = null,
            currentWorkdir = TermuxCommandValidator.TERMUX_HOME
        ) as TermuxValidationResult.Valid
        assertEquals(TermuxSafetyTier.REQUIRES_CONFIRMATION, rmRes.command.safetyTier)

        // Injection payloads must be rejected
        val chained = TermuxCommandValidator.validate(
            executable = "ls",
            arguments = listOf(".; rm -rf ~"),
            requestedWorkdir = null,
            currentWorkdir = TermuxCommandValidator.TERMUX_HOME
        )
        assertTrue(chained is TermuxValidationResult.Invalid)

        val subshell = TermuxCommandValidator.validate(
            executable = "echo",
            arguments = listOf("\$(whoami)"),
            requestedWorkdir = null,
            currentWorkdir = TermuxCommandValidator.TERMUX_HOME
        )
        assertTrue(subshell is TermuxValidationResult.Invalid)

        val badDir = TermuxCommandValidator.validate(
            executable = "ls",
            arguments = emptyList(),
            requestedWorkdir = "/etc",
            currentWorkdir = TermuxCommandValidator.TERMUX_HOME
        )
        assertTrue(badDir is TermuxValidationResult.Invalid)
    }

    @Test
    fun termuxNaturalLanguageParser_understandsHindiHinglishAndEnglish() {
        val listFiles = TermuxNaturalLanguageParser.parseLocal("mere home folder ki files dikhao")!!
        assertEquals("ls", listFiles.executable)

        val makeDir = TermuxNaturalLanguageParser.parseLocal("projects naam ka naya folder banao")!!
        assertEquals("mkdir", makeDir.executable)
        assertEquals(listOf("-p", "projects"), makeDir.arguments)

        val pkgs = TermuxNaturalLanguageParser.parseLocal("kya packages installed hain")!!
        assertEquals("pkg", pkgs.executable)
        assertEquals(listOf("list-installed"), pkgs.arguments)

        val hindiOpen = TermuxNaturalLanguageParser.parseLocal("टर्मक्स खोलो")!!
        assertEquals("open_termux", hindiOpen.executable)

        val cliDirect = TermuxNaturalLanguageParser.parseLocal("grep -i \"error log\" app.log")!!
        assertEquals("grep", cliDirect.executable)
        assertEquals(listOf("-i", "error log", "app.log"), cliDirect.arguments)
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
