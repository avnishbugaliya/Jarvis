package com.jarvis.assistant.termux

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Receives Termux RUN_COMMAND PendingIntent execution result bundles containing
 * real stdout, stderr, exitCode, and Termux service error details.
 */
class TermuxResultReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val requestId = intent.getStringExtra(TermuxBridge.EXTRA_REQUEST_ID) ?: return
        val bundle = intent.getBundleExtra(TermuxBridge.BUNDLE_KEY_RESULT)
            ?: intent.getBundleExtra(TermuxBridge.BUNDLE_KEY_PLUGIN_FALLBACK)

        if (bundle == null) {
            TermuxBridge.deliverRawResult(
                requestId = requestId,
                stdout = intent.getStringExtra("stdout").orEmpty(),
                stderr = intent.getStringExtra("stderr").orEmpty(),
                exitCode = if (intent.hasExtra("exitCode")) intent.getIntExtra("exitCode", -1) else null,
                errCode = if (intent.hasExtra("err")) intent.getIntExtra("err", -1) else null,
                errMsg = intent.getStringExtra("errmsg")
            )
            return
        }

        bundle.classLoader = context.classLoader
        TermuxBridge.deliverRawResult(
            requestId = requestId,
            stdout = bundle.getString(TermuxBridge.BUNDLE_EXTRA_STDOUT).orEmpty(),
            stderr = bundle.getString(TermuxBridge.BUNDLE_EXTRA_STDERR).orEmpty(),
            exitCode = if (bundle.containsKey(TermuxBridge.BUNDLE_EXTRA_EXIT_CODE)) {
                bundle.getInt(TermuxBridge.BUNDLE_EXTRA_EXIT_CODE)
            } else {
                null
            },
            errCode = if (bundle.containsKey(TermuxBridge.BUNDLE_EXTRA_ERR)) {
                bundle.getInt(TermuxBridge.BUNDLE_EXTRA_ERR)
            } else {
                null
            },
            errMsg = bundle.getString(TermuxBridge.BUNDLE_EXTRA_ERRMSG)
        )
    }
}
