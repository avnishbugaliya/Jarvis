package com.jarvis.assistant.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.jarvis.assistant.audio.FocusAudioPlayer
import com.jarvis.assistant.data.JarvisPreferences
import com.jarvis.assistant.tools.BlockedApps
import com.jarvis.assistant.tools.FocusBlockCategory
import com.jarvis.assistant.tools.FocusGuard
import com.jarvis.assistant.tools.InspectedElement
import com.jarvis.assistant.tools.ScreenInspector
import com.jarvis.assistant.tools.ScreenSnapshot
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

class JarvisAccessibilityService : AccessibilityService() {

    private var handlerThread: HandlerThread? = null
    private var workerHandler: Handler? = null
    private lateinit var prefs: JarvisPreferences

    @Volatile
    private var lastSnapshot: ScreenSnapshot? = null
    @Volatile
    private var lastFocusScanMs: Long = 0L
    @Volatile
    private var lastFocusKickMs: Long = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        prefs = JarvisPreferences(applicationContext)
        handlerThread = HandlerThread("JarvisAccessibilityThread").apply { start() }
        workerHandler = Handler(handlerThread!!.looper)
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || !::prefs.isInitialized || !prefs.isFocusModeEnabled()) return
        val handler = workerHandler ?: return

        val now = System.currentTimeMillis()
        val isWindowChange = event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        if (!isWindowChange && (now - lastFocusScanMs) < FOCUS_SCAN_THROTTLE_MS) {
            return
        }
        lastFocusScanMs = now

        handler.post {
            checkAndEnforceFocusMode()
        }
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        handlerThread?.quitSafely()
        handlerThread = null
        workerHandler = null
        lastSnapshot = null
        super.onDestroy()
    }

    fun currentForegroundPackage(): String =
        runCatching { rootInActiveWindow?.packageName?.toString().orEmpty() }.getOrDefault("")

    fun inspectScreen(): ScreenSnapshot = runOnWorker {
        val snap = captureCurrent(previousSignature = null)
        if (snap.ok && BlockedApps.isBlockedPackageOrName(snap.packageName)) {
            return@runOnWorker blockedSnapshot(snap)
        }
        if (snap.ok && ::prefs.isInitialized && prefs.isFocusModeEnabled()) {
            FocusGuard.checkActiveScreen(this, rootInActiveWindow)?.let { cat ->
                enforceFocusKick(cat)
                return@runOnWorker focusBlockedSnapshot(snap, cat)
            }
        }
        lastSnapshot = snap
        snap
    }

    fun tapElement(
        number: Int,
        label: String,
        mode: String,
        userConfirmed: Boolean
    ): ScreenSnapshot = runOnWorker {
        val prev = lastSnapshot
            ?: return@runOnWorker errorSnapshot("stale_screen", "Call inspect_screen first.")

        val currentCheck = captureCurrent(prev.signature)
        if (currentCheck.ok && BlockedApps.isBlockedPackageOrName(currentCheck.packageName)) {
            return@runOnWorker blockedSnapshot(currentCheck)
        }
        if (currentCheck.ok && ::prefs.isInitialized && prefs.isFocusModeEnabled()) {
            FocusGuard.checkActiveScreen(this, rootInActiveWindow)?.let { cat ->
                enforceFocusKick(cat)
                return@runOnWorker focusBlockedSnapshot(currentCheck, cat)
            }
        }
        if (!currentCheck.ok) return@runOnWorker currentCheck

        val target = resolveTargetElement(
            prev = prev,
            current = currentCheck,
            number = number,
            requestedLabel = label,
            preferEditable = false
        ) ?: run {
            lastSnapshot = currentCheck
            val exactAtNumber = currentCheck.elements.firstOrNull { it.number == number }
            return@runOnWorker if (currentCheck.packageName != prev.packageName || exactAtNumber == null) {
                currentCheck.copy(
                    ok = false,
                    error = "stale_screen",
                    hint = "Screen changed before tap; inspect the updated elements."
                )
            } else {
                currentCheck.copy(
                    ok = false,
                    error = "label_mismatch",
                    hint = "Element [$number] is \"${exactAtNumber.label}\", not \"$label\"."
                )
            }
        }

        if (BlockedApps.isRiskyTapLabel(target.label) && !userConfirmed) {
            return@runOnWorker currentCheck.copy(
                ok = false,
                error = "needs_confirmation",
                hint = "Ask the user for explicit yes before tapping \"${target.label}\"."
            )
        }

        val longClick = mode.equals("long_click", ignoreCase = true)
        val performed = performNodeClick(target.node, target.bounds, longClick)
        if (!performed) {
            return@runOnWorker currentCheck.copy(
                ok = false,
                error = "tap_failed",
                hint = "Element could not be clicked; try another element or scroll."
            )
        }

        val settled = waitAndSettle(prev.signature, prev.stableStructureKey)
        lastSnapshot = settled
        settled
    }

    fun typeText(
        number: Int,
        label: String,
        text: String,
        submit: Boolean,
        clearFirst: Boolean
    ): ScreenSnapshot = runOnWorker {
        val prev = lastSnapshot
            ?: return@runOnWorker errorSnapshot("stale_screen", "Call inspect_screen first.")

        val currentCheck = captureCurrent(prev.signature)
        if (currentCheck.ok && BlockedApps.isBlockedPackageOrName(currentCheck.packageName)) {
            return@runOnWorker blockedSnapshot(currentCheck)
        }
        if (currentCheck.ok && ::prefs.isInitialized && prefs.isFocusModeEnabled()) {
            FocusGuard.checkTextInput(text)?.let { cat ->
                enforceFocusKick(cat)
                return@runOnWorker focusBlockedSnapshot(currentCheck, cat)
            }
            FocusGuard.checkActiveScreen(this, rootInActiveWindow)?.let { cat ->
                enforceFocusKick(cat)
                return@runOnWorker focusBlockedSnapshot(currentCheck, cat)
            }
        }
        if (!currentCheck.ok) return@runOnWorker currentCheck

        val target = resolveTargetElement(
            prev = prev,
            current = currentCheck,
            number = number,
            requestedLabel = label,
            preferEditable = true
        ) ?: run {
            lastSnapshot = currentCheck
            val exactAtNumber = currentCheck.elements.firstOrNull { it.number == number }
            return@runOnWorker if (currentCheck.packageName != prev.packageName || exactAtNumber == null) {
                currentCheck.copy(
                    ok = false,
                    error = "stale_screen",
                    hint = "Screen changed before typing; use the updated elements."
                )
            } else {
                currentCheck.copy(
                    ok = false,
                    error = "label_mismatch",
                    hint = "Element [$number] is \"${exactAtNumber.label}\", not \"$label\"."
                )
            }
        }

        if (BlockedApps.isBlockedTextInput(target.label, target.isPassword, text)) {
            return@runOnWorker currentCheck.copy(
                ok = false,
                error = "blocked_text",
                hint = "Cannot type passwords, PINs, CVVs, or card numbers."
            )
        }

        var editableNode = findEditableNode(target.node) ?: target.node
        if (!editableNode.isFocused) {
            editableNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        }

        if (clearFirst) {
            val clearArgs = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "")
            }
            editableNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, clearArgs)
        }

        val setArgs = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        var typed = editableNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, setArgs)

        if (!typed) {
            // Focus/click first and re-resolve live focused EditText (fixes Instagram/Compose wrappers).
            performNodeClick(editableNode, target.bounds, longClick = false)
            Thread.sleep(180L)
            val focusedInput = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                ?.takeIf { it.isEditable }
            if (focusedInput != null) {
                editableNode = focusedInput
            }
            editableNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            if (clearFirst) {
                val clearArgs = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "")
                }
                editableNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, clearArgs)
            }
            typed = editableNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, setArgs)
        }

        if (!typed) {
            return@runOnWorker currentCheck.copy(
                ok = false,
                error = "type_failed",
                hint = "Field refused text entry; tap it first or ask user."
            )
        }

        if (submit && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Thread.sleep(120L)
            editableNode.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        }

        val settled = waitAndSettle(prev.signature, prev.stableStructureKey)
        lastSnapshot = settled
        settled
    }

    fun scrollScreen(direction: String, amount: Int): ScreenSnapshot = runOnWorker {
        val prev = lastSnapshot ?: captureCurrent(null)
        if (prev.ok && BlockedApps.isBlockedPackageOrName(prev.packageName)) {
            return@runOnWorker blockedSnapshot(prev)
        }

        val steps = amount.coerceIn(1, 3)
        val root = rootInActiveWindow
        if (root != null) {
            val scrollable = findScrollableNode(root)
            val action = when (direction.lowercase()) {
                "up", "left" -> AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                else -> AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            }
            var moved = false
            if (scrollable != null) {
                repeat(steps) {
                    if (scrollable.performAction(action)) moved = true
                }
            }
            if (!moved) {
                performScrollGesture(root, direction.lowercase())
            }
        }

        val settled = waitAndSettle(prev.signature, prev.stableStructureKey)
        lastSnapshot = settled
        settled
    }

    fun pressNavKey(key: String): ScreenSnapshot = runOnWorker {
        val prev = lastSnapshot ?: captureCurrent(null)
        val action = when (key.lowercase()) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recents" -> GLOBAL_ACTION_RECENTS
            else -> return@runOnWorker errorSnapshot("invalid_key", "Use back, home, or recents.")
        }
        performGlobalAction(action)
        val settled = waitAndSettle(prev.signature, prev.stableStructureKey)
        lastSnapshot = settled
        settled
    }

    fun waitAndInspect(ms: Long): ScreenSnapshot = runOnWorker {
        val prevSig = lastSnapshot?.signature
        Thread.sleep(ms.coerceIn(100L, 3000L))
        val snap = captureCurrent(prevSig)
        if (snap.ok && BlockedApps.isBlockedPackageOrName(snap.packageName)) {
            return@runOnWorker blockedSnapshot(snap)
        }
        if (snap.ok && ::prefs.isInitialized && prefs.isFocusModeEnabled()) {
            FocusGuard.checkActiveScreen(this, rootInActiveWindow)?.let { cat ->
                enforceFocusKick(cat)
                return@runOnWorker focusBlockedSnapshot(snap, cat)
            }
        }
        lastSnapshot = snap
        snap
    }

    private fun checkAndEnforceFocusMode() {
        if (!::prefs.isInitialized || !prefs.isFocusModeEnabled()) return
        val cat = FocusGuard.checkActiveScreen(this, rootInActiveWindow) ?: return
        enforceFocusKick(cat)
    }

    private fun enforceFocusKick(category: FocusBlockCategory) {
        val now = System.currentTimeMillis()
        if ((now - lastFocusKickMs) < FOCUS_KICK_DEBOUNCE_MS) return
        lastFocusKickMs = now

        if (category == FocusBlockCategory.YOUTUBE_SHORTS) {
            performGlobalAction(GLOBAL_ACTION_BACK)
            workerHandler?.postDelayed({
                performGlobalAction(GLOBAL_ACTION_HOME)
            }, 130L) ?: performGlobalAction(GLOBAL_ACTION_HOME)
        } else {
            performGlobalAction(GLOBAL_ACTION_HOME)
        }

        FocusAudioPlayer.playIntervention(applicationContext)
        onFocusBlockedEvent?.invoke(category)
    }

    /**
     * Resolves an element even if dynamic UI ticks (blinking cursors, animated feeds, keyboard
     * open/close shifting element bounds/indices) changed the raw pixel signature in the same app.
     */
    private fun resolveTargetElement(
        prev: ScreenSnapshot,
        current: ScreenSnapshot,
        number: Int,
        requestedLabel: String,
        preferEditable: Boolean
    ): InspectedElement? {
        val cleanReq = requestedLabel.trim()
        if (cleanReq.isEmpty()) return null

        val samePackage = current.packageName == prev.packageName

        // 1. Exact index + label match
        val atNum = current.elements.firstOrNull { it.number == number }
        if (atNum != null && labelsMatch(atNum.label, cleanReq)) {
            return atNum
        }

        // 2. If screen signature didn't change, don't remap across indices so label_mismatch triggers accurately.
        if (!samePackage || current.signature == prev.signature) {
            return null
        }

        // 3. Semantic rebind within the same package (e.g., keyboard opened & shifted element numbers)
        val prevElem = prev.elements.firstOrNull { it.number == number }
        val candidates = current.elements.filter { el ->
            labelsMatch(el.label, cleanReq) &&
                (!preferEditable || el.isEditable || findEditableNode(el.node) != null)
        }
        if (candidates.isEmpty()) return null
        if (candidates.size == 1) return candidates.first()

        return if (prevElem != null) {
            candidates.minByOrNull {
                val dx = it.bounds.centerX() - prevElem.bounds.centerX()
                val dy = it.bounds.centerY() - prevElem.bounds.centerY()
                dx * dx + dy * dy
            }
        } else {
            candidates.first()
        }
    }

    private fun labelsMatch(actual: String, requested: String): Boolean {
        if (actual.equals(requested, ignoreCase = true)) return true
        if (requested.length >= 2 && actual.contains(requested, ignoreCase = true)) return true
        return false
    }

    private fun captureCurrent(previousSignature: String?): ScreenSnapshot =
        ScreenInspector.capture(this, rootInActiveWindow, windows, previousSignature)

    private fun waitAndSettle(
        previousSignature: String?,
        previousStructKey: String? = null
    ): ScreenSnapshot {
        Thread.sleep(260L)
        val deadline = System.currentTimeMillis() + 1200L
        var stableSince = System.currentTimeMillis()
        var latest = captureCurrent(previousSignature)
        var lastStruct = latest.stableStructureKey

        while (System.currentTimeMillis() < deadline) {
            Thread.sleep(100L)
            val next = captureCurrent(previousSignature)
            if (next.stableStructureKey != lastStruct || next.packageName != latest.packageName) {
                lastStruct = next.stableStructureKey
                stableSince = System.currentTimeMillis()
            }
            latest = next
            if (!next.loading && System.currentTimeMillis() - stableSince >= 200L) {
                break
            }
        }

        val structureStillMoving = System.currentTimeMillis() - stableSince < 200L
        val changed = (previousSignature != null && latest.signature != previousSignature) ||
            (previousStructKey != null && latest.stableStructureKey != previousStructKey)
        return latest.copy(
            screenChanged = changed,
            loading = latest.loading || structureStillMoving
        )
    }

    private fun performNodeClick(node: AccessibilityNodeInfo, bounds: Rect, longClick: Boolean): Boolean {
        val action = if (longClick) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK
        var cur: AccessibilityNodeInfo? = node
        var depth = 0
        while (cur != null && depth < 5) {
            val canAct = if (longClick) cur.isLongClickable else cur.isClickable
            if (canAct && cur.performAction(action)) {
                return true
            }
            cur = cur.parent
            depth++
        }
        return dispatchTapGesture(bounds.centerX().toFloat(), bounds.centerY().toFloat())
    }

    private fun dispatchTapGesture(x: Float, y: Float): Boolean {
        if (x < 0f || y < 0f) return false
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 45L))
            .build()
        val latch = CompletableFuture<Boolean>()
        val ok = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                latch.complete(true)
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                latch.complete(false)
            }
        }, workerHandler)
        if (!ok) return false
        return runCatching { latch.get(1500, TimeUnit.MILLISECONDS) }.getOrDefault(false)
    }

    private fun performScrollGesture(root: AccessibilityNodeInfo, direction: String): Boolean {
        val bounds = Rect()
        root.getBoundsInScreen(bounds)
        val cx = bounds.centerX().toFloat()
        val cy = bounds.centerY().toFloat()
        val path = Path()
        when (direction) {
            "up" -> {
                path.moveTo(cx, bounds.height() * 0.30f)
                path.lineTo(cx, bounds.height() * 0.72f)
            }
            "left" -> {
                path.moveTo(bounds.width() * 0.25f, cy)
                path.lineTo(bounds.width() * 0.75f, cy)
            }
            "right" -> {
                path.moveTo(bounds.width() * 0.75f, cy)
                path.lineTo(bounds.width() * 0.25f, cy)
            }
            else -> {
                path.moveTo(cx, bounds.height() * 0.72f)
                path.lineTo(cx, bounds.height() * 0.30f)
            }
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 240L))
            .build()
        return dispatchGesture(gesture, null, workerHandler)
    }

    private fun findEditableNode(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isEditable) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findEditableNode(child)
            if (found != null) return found
        }
        return null
    }

    private fun findScrollableNode(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isScrollable && node.isVisibleToUser) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findScrollableNode(child)
            if (found != null) return found
        }
        return null
    }

    private fun <T> runOnWorker(block: () -> T): T {
        val handler = workerHandler ?: throw IllegalStateException("Accessibility handler unavailable")
        if (Thread.currentThread() === handler.looper.thread) {
            return block()
        }
        val future = CompletableFuture<T>()
        handler.post {
            runCatching { block() }
                .onSuccess { future.complete(it) }
                .onFailure { future.completeExceptionally(it) }
        }
        return future.get(4500, TimeUnit.MILLISECONDS)
    }

    private fun blockedSnapshot(snap: ScreenSnapshot) = snap.copy(
        ok = false,
        elementsText = "",
        elements = emptyList(),
        error = "blocked_app",
        hint = "Sensitive financial, wallet, authenticator, or password app is blocked for safety."
    )

    private fun focusBlockedSnapshot(snap: ScreenSnapshot, category: FocusBlockCategory) = snap.copy(
        ok = false,
        elementsText = "",
        elements = emptyList(),
        error = "focus_blocked",
        hint = category.hintMessage
    )

    private fun errorSnapshot(error: String, hint: String) = ScreenSnapshot(
        ok = false,
        screenChanged = false,
        app = "",
        packageName = "",
        title = "",
        keyboardOpen = false,
        loading = false,
        elementsText = "",
        elements = emptyList(),
        signature = "",
        error = error,
        hint = hint
    )

    companion object {
        private const val FOCUS_SCAN_THROTTLE_MS = 450L
        private const val FOCUS_KICK_DEBOUNCE_MS = 1100L

        @Volatile
        var instance: JarvisAccessibilityService? = null
            private set

        @Volatile
        var onFocusBlockedEvent: ((FocusBlockCategory) -> Unit)? = null

        fun isConnected(): Boolean = instance != null
    }
}
