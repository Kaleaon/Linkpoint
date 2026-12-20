package app.linkpoint.viewer.appfunctions

import android.app.appfunctions.AppFunctionManager
import android.content.Context
import android.os.Build
import android.os.OutcomeReceiver
import android.util.Log
import androidx.annotation.RequiresApi
import app.linkpoint.core.mcp.McpAppFunctionsSchema
import app.linkpoint.core.mcp.McpToolPermission
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/** Observable snapshot of on-device Android 17 AppFunctions synchronization state. */
data class AppFunctionsSyncSnapshot(
    val masterEnabled: Boolean = true,
    val isPlatformSupported: Boolean = false,
    val enabledFunctionCount: Int = 0,
    val totalFunctionCount: Int = McpAppFunctionsSchema.allFunctionIds().size,
    val killSwitchEngaged: Boolean = false,
)

/**
 * Platform abstraction over Android's `AppFunctionManager.setAppFunctionEnabled` so
 * synchronization logic can be verified on `minSdk = 29` and JVM/Robolectric unit tests.
 */
internal interface AppFunctionStateBackend {
    val isSupported: Boolean
    fun setFunctionEnabled(functionId: String, enabled: Boolean)
}

/**
 * API-guarded production backend. On devices below API 36 (Android 16/17), [isSupported] is
 * `false` and [setFunctionEnabled] is a safe no-op that never references `AppFunctionManager`.
 */
internal class PlatformAppFunctionStateBackend(
    private val context: Context,
) : AppFunctionStateBackend {

    override val isSupported: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA

    override fun setFunctionEnabled(functionId: String, enabled: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            Api36AppFunctionManagerBridge.setFunctionEnabled(context, functionId, enabled)
        }
    }
}

@RequiresApi(Build.VERSION_CODES.BAKLAVA)
private object Api36AppFunctionManagerBridge {
    private const val TAG = "LinkpointAppFunctions"
    private val callbackExecutor: Executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "linkpoint-appfunctions-sync").apply { isDaemon = true }
    }

    fun setFunctionEnabled(context: Context, functionId: String, enabled: Boolean) {
        val manager = runCatching {
            context.getSystemService(AppFunctionManager::class.java)
        }.getOrNull() ?: return

        val state = if (enabled) {
            AppFunctionManager.APP_FUNCTION_STATE_ENABLED
        } else {
            AppFunctionManager.APP_FUNCTION_STATE_DISABLED
        }
        try {
            manager.setAppFunctionEnabled(
                functionId,
                state,
                callbackExecutor,
                object : OutcomeReceiver<Void?, Exception> {
                    override fun onResult(result: Void?) = Unit

                    override fun onError(error: Exception) {
                        Log.w(TAG, "setAppFunctionEnabled($functionId, $enabled) failed: ${error.message}")
                    }
                },
            )
        } catch (err: Throwable) {
            Log.w(TAG, "setAppFunctionEnabled($functionId, $enabled) threw: ${err.message}")
        }
    }
}

/**
 * Synchronizes Linkpoint's per-tool [McpToolPermission], Emergency Kill Switch, and on-device
 * AppFunctions master toggle with Android's platform [AppFunctionManager].
 */
internal class AppFunctionsSyncController(
    private val backend: AppFunctionStateBackend,
    initialMasterEnabled: Boolean = true,
) {
    private val syncLock = Any()
    private val lastAppliedStates = LinkedHashMap<String, Boolean>()

    private val _state = MutableStateFlow(
        AppFunctionsSyncSnapshot(
            masterEnabled = initialMasterEnabled,
            isPlatformSupported = backend.isSupported,
            enabledFunctionCount = 0,
            totalFunctionCount = McpAppFunctionsSchema.allFunctionIds().size,
            killSwitchEngaged = false,
        ),
    )
    val state: StateFlow<AppFunctionsSyncSnapshot> = _state.asStateFlow()

    /**
     * Recomputes enabled state for every projected AppFunction and pushes any changed flags
     * (or all flags when [forcePushAll] is true) to [backend].
     */
    fun sync(
        masterEnabled: Boolean,
        permissions: Map<String, McpToolPermission>,
        killSwitchEngaged: Boolean,
        forcePushAll: Boolean = false,
    ): AppFunctionsSyncSnapshot {
        val desired = computeDesiredStates(
            masterEnabled = masterEnabled,
            permissions = permissions,
            killSwitchEngaged = killSwitchEngaged,
        )
        return synchronized(syncLock) {
            for ((functionId, enabled) in desired) {
                val previous = lastAppliedStates[functionId]
                if (forcePushAll || previous != enabled) {
                    if (backend.isSupported) {
                        backend.setFunctionEnabled(functionId, enabled)
                    }
                    lastAppliedStates[functionId] = enabled
                }
            }
            val snapshot = AppFunctionsSyncSnapshot(
                masterEnabled = masterEnabled,
                isPlatformSupported = backend.isSupported,
                enabledFunctionCount = desired.values.count { it },
                totalFunctionCount = desired.size,
                killSwitchEngaged = killSwitchEngaged,
            )
            _state.value = snapshot
            snapshot
        }
    }

    companion object {
        fun computeDesiredStates(
            masterEnabled: Boolean,
            permissions: Map<String, McpToolPermission>,
            killSwitchEngaged: Boolean,
        ): Map<String, Boolean> {
            val exposedTools = McpAppFunctionsSchema.exposedMcpTools()
            val globallyAllowed = masterEnabled && !killSwitchEngaged
            val result = LinkedHashMap<String, Boolean>(exposedTools.size + 1)
            for (tool in exposedTools) {
                val perm = permissions[tool.name] ?: tool.defaultPermission
                val enabled = globallyAllowed && perm != McpToolPermission.OFF
                result[McpAppFunctionsSchema.functionIdForTool(tool.name)] = enabled
            }
            result[McpAppFunctionsSchema.RUN_QUICK_ROUTINE_FUNCTION_ID] = globallyAllowed
            return result
        }
    }
}
