package app.linkpoint.viewer.appfunctions

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Opt-in explicit BroadcastReceiver bridge for API 29-35 automation apps (Tasker, MacroDroid, ADB).
 *
 * Security invariants:
 * - Disabled by default (`Prefs.externalRoutineIntentEnabled == false`).
 * - Requires a user-generated per-install trigger token stored in Android Keystore-encrypted
 *   preferences (`EXTRA_TRIGGER_TOKEN`).
 * - Delegates directly to [AppFunctionsDispatcher.dispatchExternalRoutineIntent], enforcing
 *   `McpPolicyController.killSwitchEngaged`, `QuickRoutineRunner.isToolAllowedInRoutine`, and
 *   audit logging without starting `McpBridgeService` or auto-logging in saved accounts.
 * - Complements (and never replaces) `LinkpointAppFunctionService` on API 36+.
 */
class ExternalRoutineTriggerReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null || intent == null) return
        if (intent.action != ACTION_RUN_ROUTINE) return
        val appContext = context.applicationContext ?: context
        val pendingResult = goAsync()
        val _ = receiverScope.launch {
            try {
                val result = handleIntent(appContext, intent)
                if (pendingResult != null) {
                    applyBroadcastResult(pendingResult, appContext, result)
                }
            } finally {
                pendingResult?.finish()
            }
        }
    }

    companion object {
        const val ACTION_RUN_ROUTINE: String = "app.linkpoint.viewer.action.RUN_ROUTINE"
        const val EXTRA_ROUTINE_ID: String = "routine_id"
        const val EXTRA_ROUTINE_NAME: String = "routine_name"
        const val EXTRA_TRIGGER_TOKEN: String = "trigger_token"
        const val EXTRA_CALLER_LABEL: String = "caller_label"

        const val RESULT_CODE_OK: Int = 0
        const val RESULT_CODE_DISABLED: Int = 1
        const val RESULT_CODE_DENIED: Int = 2
        const val RESULT_CODE_INVALID_ARGUMENT: Int = 3
        const val RESULT_CODE_ERROR: Int = 4

        private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        internal suspend fun handleIntent(
            context: Context,
            intent: Intent,
            execContextOverride: AppFunctionsExecutionContext? = null,
        ): AppFunctionDispatchResult {
            if (intent.action != ACTION_RUN_ROUTINE) {
                return AppFunctionDispatchResult.Error(
                    kind = AppFunctionErrorKind.INVALID_ARGUMENT,
                    reason = AppFunctionErrorReason.UnknownFunction(intent.action.orEmpty()),
                )
            }
            val execContext = execContextOverride ?: AppFunctionsDispatcher.resolveExecutionContext(context)
                ?: return AppFunctionDispatchResult.Error(
                    kind = AppFunctionErrorKind.APP_ERROR,
                    reason = AppFunctionErrorReason.RuntimeUnavailable,
                )
            val routineId = intent.getStringExtra(EXTRA_ROUTINE_ID)
            val routineName = intent.getStringExtra(EXTRA_ROUTINE_NAME)
            val triggerToken = intent.getStringExtra(EXTRA_TRIGGER_TOKEN)
            val callerLabel = intent.getStringExtra(EXTRA_CALLER_LABEL).orEmpty()
            return AppFunctionsDispatcher.dispatchExternalRoutineIntent(
                routineId = routineId,
                routineName = routineName,
                triggerToken = triggerToken,
                callingSource = callerLabel,
                execContext = execContext,
            )
        }

        private fun applyBroadcastResult(
            pendingResult: PendingResult,
            context: Context,
            result: AppFunctionDispatchResult,
        ) {
            when (result) {
                is AppFunctionDispatchResult.Success -> {
                    pendingResult.resultCode = RESULT_CODE_OK
                    pendingResult.resultData = result.executionResult.text
                }

                is AppFunctionDispatchResult.Error -> {
                    pendingResult.resultCode = when (result.kind) {
                        AppFunctionErrorKind.DISABLED -> RESULT_CODE_DISABLED

                        AppFunctionErrorKind.DENIED -> RESULT_CODE_DENIED

                        AppFunctionErrorKind.INVALID_ARGUMENT,
                        AppFunctionErrorKind.FUNCTION_NOT_FOUND,
                        -> RESULT_CODE_INVALID_ARGUMENT

                        AppFunctionErrorKind.SYSTEM_ERROR,
                        AppFunctionErrorKind.APP_ERROR,
                        -> RESULT_CODE_ERROR
                    }
                    pendingResult.resultData = result.formatMessage(context)
                }
            }
        }
    }
}
