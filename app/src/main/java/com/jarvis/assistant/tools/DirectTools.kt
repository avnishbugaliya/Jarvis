package com.jarvis.assistant.tools

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.view.KeyEvent
import com.google.gson.JsonObject

class DirectTools(private val context: Context) {

    private val calledContacts = HashSet<String>()

    fun openApp(appName: String): JsonObject {
        val query = appName.trim()
        if (query.isEmpty()) return err("invalid_args", "Missing app_name.")
        if (BlockedApps.isBlockedPackageOrName(query)) {
            return err("blocked_app", "Banking, payment, wallet, authenticator, and password apps are blocked.")
        }

        val pm = context.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(mainIntent, PackageManager.ResolveInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(mainIntent, 0)
        }

        val normQuery = query.lowercase()
        val match = apps.firstOrNull {
            it.loadLabel(pm).toString().trim().equals(normQuery, ignoreCase = true)
        } ?: apps.firstOrNull {
            it.loadLabel(pm).toString().trim().lowercase().startsWith(normQuery)
        } ?: apps.firstOrNull {
            it.loadLabel(pm).toString().trim().lowercase().contains(normQuery) ||
                it.activityInfo.packageName.lowercase().contains(normQuery)
        } ?: return err("app_not_found", "Could not find installed app \"$query\".")

        val pkg = match.activityInfo.packageName
        if (BlockedApps.isBlockedPackageOrName(pkg)) {
            return err("blocked_app", "That app is blocked for safety.")
        }

        val launch = pm.getLaunchIntentForPackage(pkg)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } ?: return err("launch_failed", "Could not launch $query.")

        context.startActivity(launch)
        return ok().apply {
            addProperty("app", match.loadLabel(pm).toString())
            addProperty("package", pkg)
        }
    }

    fun openUrl(url: String): JsonObject {
        val trimmed = url.trim()
        val uri = runCatching { Uri.parse(trimmed) }.getOrNull()
        val scheme = uri?.scheme?.lowercase()
        if (uri == null || (scheme != "http" && scheme != "https")) {
            return err("invalid_url", "Only http or https URLs are supported.")
        }
        if (BlockedApps.isBlockedPackageOrName(uri.host)) {
            return err("blocked_app", "Financial or credential sites are blocked.")
        }
        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            ok().apply { addProperty("url", trimmed) }
        }.getOrElse {
            err("open_url_failed", "Could not open URL.")
        }
    }

    fun mediaControl(action: String): JsonObject {
        val keyCode = when (action.trim().lowercase()) {
            "play" -> KeyEvent.KEYCODE_MEDIA_PLAY
            "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
            "play_pause", "toggle" -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            "next", "skip" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "previous", "prev" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            "stop" -> KeyEvent.KEYCODE_MEDIA_STOP
            else -> return err("invalid_action", "Unsupported media action: $action")
        }
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        return ok().apply { addProperty("action", action.lowercase()) }
    }

    fun setVolume(percent: Int?, direction: String?): JsonObject {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        when {
            percent != null -> {
                val clamped = percent.coerceIn(0, 100)
                val target = ((clamped / 100f) * max).toInt().coerceIn(0, max)
                am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
            }
            direction.equals("up", ignoreCase = true) -> {
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, 0)
            }
            direction.equals("down", ignoreCase = true) -> {
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, 0)
            }
            direction.equals("mute", ignoreCase = true) -> {
                am.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
            }
            else -> return err("invalid_args", "Specify percent or direction.")
        }
        val currentPct = ((am.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / max) * 100).toInt()
        return ok().apply { addProperty("percent", currentPct) }
    }

    fun setFlashlight(on: Boolean): JsonObject {
        val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val camId = cm.cameraIdList.firstOrNull { id ->
            val chars = cm.getCameraCharacteristics(id)
            val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            val facing = chars.get(CameraCharacteristics.LENS_FACING)
            hasFlash && facing == CameraCharacteristics.LENS_FACING_BACK
        } ?: cm.cameraIdList.firstOrNull { id ->
            cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } ?: return err("no_flashlight", "No flashlight available on this device.")

        return runCatching {
            cm.setTorchMode(camId, on)
            ok().apply { addProperty("on", on) }
        }.getOrElse {
            err("flashlight_failed", "Could not toggle flashlight.")
        }
    }

    fun setAlarm(hour: Int, minute: Int, label: String?): JsonObject {
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, hour.coerceIn(0, 23))
            putExtra(AlarmClock.EXTRA_MINUTES, minute.coerceIn(0, 59))
            if (!label.isNullOrBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, label.trim())
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            ok().apply {
                addProperty("hour", hour.coerceIn(0, 23))
                addProperty("minute", minute.coerceIn(0, 59))
            }
        }.getOrElse {
            err("alarm_failed", "No clock app could set the alarm.")
        }
    }

    fun setTimer(seconds: Int, label: String?): JsonObject {
        val len = seconds.coerceAtLeast(1)
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, len)
            if (!label.isNullOrBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, label.trim())
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            ok().apply { addProperty("seconds", len) }
        }.getOrElse {
            err("timer_failed", "No clock app could start the timer.")
        }
    }

    @SuppressLint("MissingPermission")
    fun callContact(name: String, userConfirmed: Boolean): JsonObject {
        val query = name.trim()
        if (query.isEmpty()) return err("invalid_args", "Missing contact name.")

        val granted = PermissionProxyActivity.ensurePermissions(
            context,
            arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE)
        )
        if (!granted) {
            return err("permission_denied", "Contacts and phone permissions are needed to place calls.")
        }

        val matches = lookupContact(query)
        if (matches.isEmpty()) {
            return err("contact_not_found", "No contact matching \"$query\" was found.")
        }
        if (matches.size > 1 && matches.none { it.first.equals(query, ignoreCase = true) }) {
            val names = matches.take(3).joinToString(", ") { it.first }
            return err("ambiguous_contact", "Multiple contacts match: $names. Ask which one.")
        }

        val (displayName, number) = matches.firstOrNull {
            it.first.equals(query, ignoreCase = true)
        } ?: matches.first()

        val key = displayName.lowercase()
        if (!calledContacts.contains(key) && !userConfirmed) {
            return err(
                "needs_confirmation",
                "Ask the user to confirm calling $displayName before setting user_confirmed=true."
            ).apply {
                addProperty("contact", displayName)
            }
        }

        val callIntent = Intent(Intent.ACTION_CALL, Uri.parse("tel:${Uri.encode(number)}")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(callIntent)
            calledContacts.add(key)
            ok().apply { addProperty("contact", displayName) }
        }.getOrElse {
            err("call_failed", "Could not start the phone call.")
        }
    }

    private fun lookupContact(query: String): List<Pair<String, String>> {
        val results = ArrayList<Pair<String, String>>()
        val uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )
        val selection = "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?"
        val args = arrayOf("%$query%")

        context.contentResolver.query(uri, projection, selection, args, null)?.use { cursor ->
            val nameCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
            val numCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
            while (cursor.moveToNext() && results.size < 5) {
                val n = cursor.getString(nameCol)?.trim().orEmpty()
                val num = cursor.getString(numCol)?.trim().orEmpty()
                if (n.isNotEmpty() && num.isNotEmpty() && results.none { it.first.equals(n, ignoreCase = true) }) {
                    results.add(n to num)
                }
            }
        }
        return results
    }

    private fun ok() = JsonObject().apply { addProperty("ok", true) }

    private fun err(code: String, hint: String) = JsonObject().apply {
        addProperty("ok", false)
        addProperty("error", code)
        addProperty("hint", hint)
    }
}
