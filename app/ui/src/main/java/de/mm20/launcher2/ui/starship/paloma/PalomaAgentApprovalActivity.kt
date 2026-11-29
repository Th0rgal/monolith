package de.mm20.launcher2.ui.starship.paloma

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal

/**
 * Transparent activity that asks the user to approve an agent lease with biometrics
 * (or device credential). Fails closed on anything it cannot authenticate.
 */
class PalomaAgentApprovalActivity : Activity() {
    companion object {
        const val EXTRA_ID = "request_id"
    }

    private var cancel: CancellationSignal? = null
    private var requestId: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestId = intent.getStringExtra(EXTRA_ID).orEmpty()
        val p = PalomaAgentMcpServer.pendingRequest(requestId)
        if (p == null || p.status != "pending" || Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            finish(); return
        }
        val mins = p.ttlSec / 60
        val builder = BiometricPrompt.Builder(this)
            .setTitle("Let \"${p.label}\" control this phone?")
            .setSubtitle("${if (mins >= 1) "$mins min" else "${p.ttlSec}s"}${if (p.remote) " · reachable over WireGuard" else " · this phone only"}")
            .setDescription("You can stop it at any time from the Dynamic Island or notification.")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            builder.setAllowedAuthenticators(
                BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL
            )
        } else {
            builder.setNegativeButton("Deny", mainExecutor) { _, _ -> deny() }
        }
        val signal = CancellationSignal().also { cancel = it }
        builder.build().authenticate(signal, mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                PalomaAgentMcpServer.resolveRequest(applicationContext, requestId, approved = true)
                finish()
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) = deny()
        })
    }

    private fun deny() {
        PalomaAgentMcpServer.resolveRequest(applicationContext, requestId, approved = false)
        finish()
    }

    override fun onDestroy() {
        cancel?.cancel()
        super.onDestroy()
    }
}

/** Handles the "Stop" action on the persistent agent-control notification. */
class PalomaAgentStopReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == PalomaAgentMcpServer.ACTION_STOP) PalomaHarness.stopActiveRun()
    }
}
