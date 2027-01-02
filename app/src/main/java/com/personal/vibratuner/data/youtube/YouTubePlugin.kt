package com.personal.vibratuner.data.youtube

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.personal.vibratuner.ipc.IYouTubeEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal const val PLUGIN_PACKAGE = "com.personal.vibratuner.youtube"
internal val pluginService = ComponentName(PLUGIN_PACKAGE, "$PLUGIN_PACKAGE.YouTubeService")

internal enum class PluginStatus { MISSING, INCOMPATIBLE, AVAILABLE }

internal fun pluginStatus(context: Context): PluginStatus {
    val pm = context.packageManager
    return try {
        val info = pm.getServiceInfo(pluginService, PackageManager.GET_META_DATA)
        if (info.enabled && info.applicationInfo.enabled && info.exported &&
            info.permission == "$PLUGIN_PACKAGE.BIND_ENGINE" &&
            info.metaData?.getInt("youtube.protocol") == IYouTubeEngine.PROTOCOL &&
            pm.checkSignatures(context.packageName, PLUGIN_PACKAGE) == PackageManager.SIGNATURE_MATCH
        ) PluginStatus.AVAILABLE else PluginStatus.INCOMPATIBLE
    } catch (_: PackageManager.NameNotFoundException) {
        PluginStatus.MISSING
    } catch (_: SecurityException) {
        PluginStatus.INCOMPATIBLE
    }
}

/** Application lifetime. Package discovery never binds or initializes the engine. */
internal class YouTubePlugin(private val context: Context, private val invalidate: () -> Unit) {
    private val status = MutableStateFlow(pluginStatus(context))
    val state = status.asStateFlow()

    init {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(context, object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.data?.schemeSpecificPart != PLUGIN_PACKAGE) return
                refresh(intent.action == Intent.ACTION_PACKAGE_REPLACED)
            }
        }, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    fun refresh(replaced: Boolean = false) {
        val next = pluginStatus(context)
        if (replaced || status.value != next) {
            invalidate()
            status.value = next
        }
    }
}
