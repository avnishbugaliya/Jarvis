package com.jarvis.assistant.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager

/**
 * Detects when the device itself is actively playing media, video, game, or system audio
 * through the built-in speaker so Jarvis ignores "Jarvis" spoken from videos/apps.
 */
object DeviceAudioMonitor {

    fun isSpeakerPlaybackActive(context: Context): Boolean {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false

        // If user is listening solely via wired/USB/Bluetooth headset, the built-in mic
        // cannot pick up the video/media audio directly from the speaker.
        if (isExternalHeadsetConnected(am)) {
            return false
        }

        if (am.isMusicActive) return true

        val mode = am.mode
        if (mode == AudioManager.MODE_RINGTONE || mode == AudioManager.MODE_IN_COMMUNICATION) {
            return true
        }

        val configs = runCatching { am.activePlaybackConfigurations }.getOrNull().orEmpty()
        for (cfg in configs) {
            val attrs = cfg.audioAttributes ?: continue
            when (attrs.usage) {
                AudioAttributes.USAGE_MEDIA,
                AudioAttributes.USAGE_GAME,
                AudioAttributes.USAGE_ASSISTANT,
                AudioAttributes.USAGE_ALARM,
                AudioAttributes.USAGE_NOTIFICATION_RINGTONE,
                AudioAttributes.USAGE_VOICE_COMMUNICATION,
                AudioAttributes.USAGE_UNKNOWN -> return true
            }
        }
        return false
    }

    private fun isExternalHeadsetConnected(am: AudioManager): Boolean {
        val outputs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        return outputs.any { dev ->
            when (dev.type) {
                AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                AudioDeviceInfo.TYPE_USB_HEADSET,
                AudioDeviceInfo.TYPE_HEARING_AID -> true
                else -> {
                    android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S &&
                        (dev.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                            dev.type == AudioDeviceInfo.TYPE_BLE_SPEAKER)
                }
            }
        }
    }
}
