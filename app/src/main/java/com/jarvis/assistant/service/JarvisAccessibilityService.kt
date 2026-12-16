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
import com.jarvis.assistant.tools.BlockedApps
import com.jarvis.assistant.tools.ScreenInspector
import com.jarvis.assistant.tools.ScreenSnapshot
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

class JarvisAccessibilityService : AccessibilityService() {

    private var handlerThread: HandlerThread? = null
    private var workerHandler: Handler? = null

    @Volatile
    private var lastSnapshot: ScreenSnapshot? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        handlerThread = HandlerThread("JarvisAccessibilityThread").apply { start() }
        workerHandler = Handler(handlerThread!!.looper)
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Screen snapshots are pulled on demand via ScreenInspector on workerHandler.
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

    fun inspectScreen(): ScreenSnapshot = runOnWorker {
        val snap = captureCurrent(previousSignature = null)
        if (snap.ok && BlockedApps.isBlockedPackageOrName(snap.packageName)) {
            return@runOnWorker blockedSnapshot(snap)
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
        if (!currentCheck.ok) return@runOnWorker currentCheck
        if (currentCheck.signature != prev.signature) {
            lastSnapshot = currentCheck
            return@runOnWorker currentCheck.copy(
                ok = false,
                error = "stale_screen",
                hint = "Screen changed before tap; inspect the updated elements."
            )
        }

        val target = currentCheck.elements.firstOrNull { it.number == number }
            ?: return@runOnWorker currentCheck.copy(
                ok = false,
                error = "stale_screen",
                hint = "Element [$number] not found on screen."
            )

        if (!target.label.equals(label.trim(), ignoreCase = true) &&
            !target.label.contains(label.trim(), ignoreCase = true)
        ) {
            return@runOnWorker currentCheck.copy(
                ok = false,
                error = "label_mismatch",
                hint = "Element [$number] is \"${target.label}\", not \"$label\"."
            )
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

        val settled = waitAndSettle(prev.signature)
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
        if (!currentCheck.ok) return@runOnWorker currentCheck
        if (currentCheck.signature != prev.signature) {
            lastSnapshot = currentCheck
            return@runOnWorker currentCheck.copy(
                ok = false,
                error = "stale_screen",
                hint = "Screen changed before typing; use the updated elements."
            )
        }

        val target = currentCheck.elements.firstOrNull { it.number == number }
            ?: return@runOnWorker currentCheck.copy(
                ok = false,
                error = "stale_screen",
                hint = "Element [$number] not found."
            )

        if (!target.label.equals(label.trim(), ignoreCase = true) &&
            !target.label.contains(label.trim(), ignoreCase = true)
        ) {
            return@runOnWorker currentCheck.copy(
                ok = false,
                error = "label_mismatch",
                hint = "Element [$number] is \"${target.label}\", not \"$label\"."
            )
        }

        if (BlockedApps.isBlockedTextInput(target.label, target.isPassword, text)) {
            return@runOnWorker currentCheck.copy(
                ok = false,
                error = "blocked_text",
                hint = "Cannot type passwords, PINs, CVVs, or card numbers."
            )
        }

        val editableNode = findEditableNode(target.node) ?: target.node
        editableNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        editableNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)

        if (clearFirst) {
            val clearArgs = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "")
            }
            editableNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, clearArgs)
        }

        val setArgs = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        val typed = editableNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, setArgs)
        if (!typed) {
            return@runOnWorker currentCheck.copy(
                ok = false,
                error = "type_failed",
                hint = "Field refused text entry; tap it first or ask user."
            )
        }

        if (submit && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Thread.sleep(120)
            editableNode.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        }

        val settled = waitAndSettle(prev.signature)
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

        val settled = waitAndSettle(prev.signature)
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
        val settled = waitAndSettle(prev.signature)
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
        lastSnapshot = snap
        snap
    }

    private fun captureCurrent(previousSignature: String?): ScreenSnapshot =
        ScreenInspector.capture(this, rootInActiveWindow, windows, previousSignature)

    private fun waitAndSettle(previousSignature: String?): ScreenSnapshot {
        Thread.sleep(300L)
        val deadline = System.currentTimeMillis() + 1500L
        var stableSince = System.currentTimeMillis()
        var latest = captureCurrent(previousSignature)
        var lastSig = latest.signature

        while (System.currentTimeMillis() < deadline) {
            Thread.sleep(100L)
            val next = captureCurrent(previousSignature)
            if (next.signature != lastSig) {
                lastSig = next.signature
                stableSince = System.currentTimeMillis()
            }
            latest = next
            if (!next.loading && System.currentTimeMillis() - stableSince >= 250L) {
                break
            }
        }

        val finalLoading = latest.loading || (System.currentTimeMillis() - stableSince < 250L)
        return latest.copy(
            screenChanged = previousSignature != null && latest.signature != previousSignature,
            loading = finalLoading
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
        @Volatile
        var instance: JarvisAccessibilityService? = null
            private set

        fun isConnected(): Boolean = instance != null
    }
}
