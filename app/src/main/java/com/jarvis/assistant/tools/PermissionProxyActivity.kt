package com.jarvis.assistant.tools

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

class PermissionProxyActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val permissions = intent.getStringArrayExtra(EXTRA_PERMISSIONS)
        if (permissions.isNullOrEmpty()) {
            finishWithResult(false)
            return
        }
        ActivityCompat.requestPermissions(this, permissions, REQUEST_CODE)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val allGranted = grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }
        finishWithResult(allGranted)
    }

    private fun finishWithResult(granted: Boolean) {
        pendingFuture?.complete(granted)
        pendingFuture = null
        finish()
        overridePendingTransition(0, 0)
    }

    companion object {
        private const val EXTRA_PERMISSIONS = "extra_permissions"
        private const val REQUEST_CODE = 4401

        @Volatile
        private var pendingFuture: CompletableFuture<Boolean>? = null

        fun ensurePermissions(context: Context, permissions: Array<String>): Boolean {
            val missing = permissions.filter {
                ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
            }
            if (missing.isEmpty()) return true

            val future = CompletableFuture<Boolean>()
            pendingFuture = future

            val intent = Intent(context, PermissionProxyActivity::class.java).apply {
                putExtra(EXTRA_PERMISSIONS, missing.toTypedArray())
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)

            return runCatching { future.get(30, TimeUnit.SECONDS) }.getOrDefault(false)
        }
    }
}
