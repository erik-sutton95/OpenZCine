package com.opencapture.openzcine.diagnostics

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Stable support and public-project destinations shared by Settings and tests. */
internal object AndroidSupportLinks {
    const val SUPPORT: String = "https://openzcine.app/support/"
    const val FEATURE_REQUEST: String =
        "https://github.com/erik-sutton95/OpenZCine/discussions/new?category=ideas-feature-requests"
    const val SOURCE: String = "https://github.com/erik-sutton95/OpenZCine"
    const val PRIVACY: String = "https://openzcine.app/privacy/"
    const val TERMS: String = "https://openzcine.app/terms/"
}

/** Actions exposed by the Android System settings tab. */
internal interface SystemSettingsActions {
    fun openSupport(): Boolean

    fun requestFeature(): Boolean

    fun openSource(): Boolean

    fun openPrivacy(): Boolean

    fun openTerms(): Boolean

    fun shareDiagnostics(): Boolean
}

/**
 * Shares the diagnostics report, first reading the monitor camera's read-only capability scan
 * (#480) when [capabilityScan] offers one. With no camera it sends at once and returns whether it
 * could. With one it reads the scan in [scope] (seconds over Wi-Fi), sends, and reports a send that
 * then fails through [unavailable]. A second request while the scan reads is ignored. Main thread.
 */
internal class DiagnosticsShare(
    private val scope: CoroutineScope,
    private val capabilityScan: () -> (suspend () -> String?)?,
    private val unavailable: () -> Unit,
) {
    private var reading = false

    fun share(send: (capabilityScan: String?) -> Boolean): Boolean {
        val scan = capabilityScan() ?: return send(null)
        if (reading) return true
        reading = true
        scope.launch {
            val text = try { scan() } finally { reading = false }
            if (!send(text)) unavailable()
        }
        return true
    }
}

/** Native intent launcher that returns false instead of throwing when no handler exists. */
internal class AndroidSystemSettingsActions(
    private val context: Context,
    private val diagnostics: AndroidAppDiagnostics,
    private val intentLauncher: (Intent) -> Boolean = { intent -> safeLaunch(context, intent) },
    /** Adds the monitor camera's capability scan to the shared report; null shares without one. */
    private val diagnosticsShare: DiagnosticsShare? = null,
) : SystemSettingsActions {
    override fun openSupport(): Boolean = openUri(AndroidSupportLinks.SUPPORT)

    override fun requestFeature(): Boolean = openUri(AndroidSupportLinks.FEATURE_REQUEST)

    override fun openSource(): Boolean = openUri(AndroidSupportLinks.SOURCE)

    override fun openPrivacy(): Boolean = openUri(AndroidSupportLinks.PRIVACY)

    override fun openTerms(): Boolean = openUri(AndroidSupportLinks.TERMS)

    override fun shareDiagnostics(): Boolean {
        val send = { capabilityScan: String? ->
            val shareIntent = diagnostics.createShareIntent(capabilityScan)
            shareIntent != null &&
                intentLauncher(Intent.createChooser(shareIntent, "Share OpenZCine diagnostics"))
        }
        return diagnosticsShare?.share(send) ?: send(null)
    }

    private fun openUri(value: String): Boolean =
        intentLauncher(Intent(Intent.ACTION_VIEW, value.toUri()))

    internal companion object {
        fun safeLaunch(context: Context, intent: Intent): Boolean {
            if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return try {
                context.startActivity(intent)
                true
            } catch (_: ActivityNotFoundException) {
                false
            } catch (_: SecurityException) {
                false
            }
        }
    }
}
