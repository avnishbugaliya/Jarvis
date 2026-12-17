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
import android.os.Build
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.view.KeyEvent
import com.google.gson.JsonObject
import com.jarvis.assistant.data.JarvisPreferences
import com.jarvis.assistant.service.JarvisAccessibilityService

class DirectTools(
    private val context: Context,
    private val prefs: JarvisPreferences,
    private val onFocusBlocked: (FocusBlockCategory) -> Unit = {}
) {

    private val calledContacts = HashSet<String>()

    fun openApp(appName: String): JsonObject {
        val rawQuery = appName.trim()
        if (rawQuery.isEmpty()) return err("invalid_args", "Missing app_name.")
        if (BlockedApps.isBlockedPackageOrName(rawQuery)) {
            return err("blocked_app", "Banking, payment, wallet, authenticator, and password apps are blocked.")
        }

        val resolvedTarget = prefs.resolveAppAlias(rawQuery)
            ?: COMMON_SHORT_NAMES[normalizeCompact(rawQuery)]
            ?: rawQuery

        if (BlockedApps.isBlockedPackageOrName(resolvedTarget)) {
            return err("blocked_app", "Banking, payment, wallet, authenticator, and password apps are blocked.")
        }

        if (prefs.isFocusModeEnabled()) {
            FocusGuard.checkAppOrName(context, rawQuery)?.let { cat ->
                onFocusBlocked(cat)
                return err("focus_blocked", cat.hintMessage)
            }
            FocusGuard.checkAppOrName(context, resolvedTarget)?.let { cat ->
                onFocusBlocked(cat)
                return err("focus_blocked", cat.hintMessage)
            }
        }

        val pm = context.packageManager
        val match = findLauncherApp(resolvedTarget)
            ?: return err("app_not_found", "Could not find installed app \"$resolvedTarget\".")

        val pkg = match.activityInfo.packageName
        if (BlockedApps.isBlockedPackageOrName(pkg)) {
            return err("blocked_app", "That app is blocked for safety.")
        }
        if (prefs.isFocusModeEnabled()) {
            FocusGuard.checkAppOrName(context, pkg)?.let { cat ->
                onFocusBlocked(cat)
                return err("focus_blocked", cat.hintMessage)
            }
        }

        val launch = pm.getLaunchIntentForPackage(pkg)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        } ?: return err("launch_failed", "Could not launch $resolvedTarget.")

        val launched = runCatching {
            context.startActivity(launch)
            true
        }.getOrElse {
            val fallback = pm.getLaunchIntentForPackage(pkg)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            } ?: return err("launch_failed", "Could not launch $resolvedTarget.")
            runCatching {
                context.startActivity(fallback)
                true
            }.getOrDefault(false)
        }

        if (!launched) {
            return err("launch_failed", "Could not launch $resolvedTarget.")
        }

        // Wait briefly for the target package window to enter the foreground so a subsequent
        // inspect_screen call sees the opened app rather than the previous screen.
        val service = JarvisAccessibilityService.instance
        var confirmed = false
        if (service != null) {
            val deadline = System.currentTimeMillis() + 950L
            while (System.currentTimeMillis() < deadline) {
                if (service.currentForegroundPackage().equals(pkg, ignoreCase = true)) {
                    confirmed = true
                    Thread.sleep(160L)
                    break
                }
                Thread.sleep(70L)
            }
        } else {
            Thread.sleep(250L)
        }

        return ok().apply {
            addProperty("app", match.loadLabel(pm).toString())
            addProperty("package", pkg)
            addProperty("foreground_confirmed", confirmed)
        }
    }

    fun setFocusMode(enabled: Boolean): JsonObject {
        prefs.setFocusModeEnabled(enabled)
        return ok().apply {
            addProperty("focus_mode", enabled)
        }
    }

    fun setAppAlias(alias: String, targetApp: String): JsonObject {
        val cleanAlias = alias.trim()
        val cleanTarget = targetApp.trim()
        if (cleanAlias.isEmpty() || cleanTarget.isEmpty()) {
            return err("invalid_args", "Provide both alias and target_app.")
        }
        if (BlockedApps.isBlockedPackageOrName(cleanAlias) || BlockedApps.isBlockedPackageOrName(cleanTarget)) {
            return err("blocked_app", "Cannot create aliases for blocked banking, payment, wallet, or password apps.")
        }

        val pm = context.packageManager
        val matched = findLauncherApp(cleanTarget)
            ?: return err("app_not_found", "Could not find installed app \"$cleanTarget\" to bind alias \"$cleanAlias\".")

        val pkg = matched.activityInfo.packageName
        if (BlockedApps.isBlockedPackageOrName(pkg)) {
            return err("blocked_app", "That app is blocked for safety.")
        }

        val displayName = matched.loadLabel(pm).toString().trim()
        prefs.setAppAlias(cleanAlias, displayName)
        return ok().apply {
            addProperty("alias", cleanAlias.lowercase())
            addProperty("target_app", displayName)
        }
    }

    fun removeAppAlias(alias: String): JsonObject {
        val cleanAlias = alias.trim()
        if (cleanAlias.isEmpty()) return err("invalid_args", "Provide alias to remove.")
        val removed = prefs.removeAppAlias(cleanAlias)
        return if (removed) {
            ok().apply { addProperty("removed", cleanAlias.lowercase()) }
        } else {
            err("alias_not_found", "No saved custom word found for \"$cleanAlias\".")
        }
    }

    private fun findLauncherApp(query: String): android.content.pm.ResolveInfo? {
        val pm = context.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(mainIntent, PackageManager.ResolveInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(mainIntent, 0)
        }

        val normQuery = normalizeWords(query)
        val compactQuery = normalizeCompact(query)
        if (normQuery.isEmpty() && compactQuery.isEmpty()) return null

        val labeled = apps.map { info ->
            val rawLabel = info.loadLabel(pm).toString()
            Triple(info, normalizeWords(rawLabel), normalizeCompact(rawLabel))
        }

        return labeled.firstOrNull { (_, w, _) -> w == normQuery }?.first
            ?: labeled.firstOrNull { (_, _, c) -> c == compactQuery }?.first
            ?: labeled.firstOrNull { (info, _, _) -> info.activityInfo.packageName.equals(query.trim(), ignoreCase = true) }?.first
            ?: labeled.firstOrNull { (_, w, _) -> w.startsWith(normQuery) }?.first
            ?: labeled.firstOrNull { (_, _, c) -> c.startsWith(compactQuery) }?.first
            ?: labeled.firstOrNull { (_, w, _) ->
                w.split(' ').any { word -> word == normQuery }
            }?.first
            ?: labeled.firstOrNull { (_, w, c) ->
                w.contains(normQuery) || c.contains(compactQuery)
            }?.first
            ?: labeled.firstOrNull { (info, _, _) ->
                val pkgTail = info.activityInfo.packageName.substringAfterLast('.').lowercase()
                pkgTail == compactQuery || info.activityInfo.packageName.lowercase().contains(compactQuery)
            }?.first
    }

    private fun normalizeWords(raw: String): String =
        raw.replace('\u00A0', ' ')
            .lowercase()
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    private fun normalizeCompact(raw: String): String =
        raw.lowercase().filter { it.isLetterOrDigit() }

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
        if (prefs.isFocusModeEnabled()) {
            FocusGuard.checkUrl(trimmed)?.let { cat ->
                onFocusBlocked(cat)
                return err("focus_blocked", cat.hintMessage)
            }
        }
        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            Thread.sleep(220L)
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

    companion object {
        private val COMMON_SHORT_NAMES = mapOf(
            "ig" to "Instagram",
            "insta" to "Instagram",
            "yt" to "YouTube",
            "wa" to "WhatsApp",
            "fb" to "Facebook",
            "tg" to "Telegram",
            "gm" to "Gmail",
            "playstore" to "Google Play Store"
        )
    }
}
