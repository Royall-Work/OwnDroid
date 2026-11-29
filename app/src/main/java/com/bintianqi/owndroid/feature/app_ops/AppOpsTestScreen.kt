package com.bintianqi.owndroid.feature.app_ops

import android.app.AppOpsManager
import android.content.pm.PackageManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.bintianqi.owndroid.R
import com.bintianqi.owndroid.ui.MyScaffold
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.lang.reflect.InvocationTargetException

private const val TARGET_PACKAGE = "com.whatsapp"
private const val VIBRATE_OP = "android:vibrate"

@Composable
fun AppOpsTestScreen(onNavigateUp: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var targetLabel by rememberSaveable { mutableStateOf("WhatsApp") }
    var targetUid by rememberSaveable { mutableStateOf<Int?>(null) }
    var currentMode by rememberSaveable { mutableStateOf<Int?>(null) }
    var busy by rememberSaveable { mutableStateOf(false) }
    var notInstalled by rememberSaveable { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf("") }

    suspend fun updateMode(mode: Int? = null) {
        if (busy) return
        busy = true
        error = ""
        notInstalled = false
        try {
            val result = withContext(Dispatchers.IO) {
                val pm = context.packageManager
                val appInfo = pm.getApplicationInfo(TARGET_PACKAGE, 0)
                val appOps = context.getSystemService(AppOpsManager::class.java)
                    ?: throw IllegalStateException("AppOpsManager unavailable")

                if (mode != null) {
                    val setMode = AppOpsManager::class.java.getDeclaredMethod(
                        "setMode", String::class.java, Int::class.javaPrimitiveType!!,
                        String::class.java, Int::class.javaPrimitiveType!!
                    )
                    setMode.isAccessible = true
                    setMode.invoke(appOps, VIBRATE_OP, appInfo.uid, TARGET_PACKAGE, mode)
                }

                val getMode = AppOpsManager::class.java.getDeclaredMethod(
                    "unsafeCheckOpRawNoThrow", String::class.java,
                    Int::class.javaPrimitiveType!!, String::class.java
                )
                getMode.isAccessible = true
                val rawMode = getMode.invoke(appOps, VIBRATE_OP, appInfo.uid, TARGET_PACKAGE) as Int
                Triple(pm.getApplicationLabel(appInfo).toString(), appInfo.uid, rawMode)
            }
            targetLabel = result.first
            targetUid = result.second
            currentMode = result.third
        } catch (e: PackageManager.NameNotFoundException) {
            notInstalled = true
            currentMode = null
            targetUid = null
        } catch (e: Exception) {
            val cause = (e as? InvocationTargetException)?.targetException ?: e
            error = "${cause.javaClass.simpleName}: ${cause.localizedMessage ?: "Unknown error"}"
        } finally {
            busy = false
        }
    }

    LaunchedEffect(Unit) {
        updateMode()
    }

    MyScaffold(R.string.app_ops_test, onNavigateUp) {
        Text(
            stringResource(R.string.app_ops_test_description),
            Modifier.padding(top = 8.dp, bottom = 16.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(targetLabel, style = MaterialTheme.typography.titleLarge)
        Text(TARGET_PACKAGE, style = MaterialTheme.typography.bodyMedium)
        if (targetUid != null) {
            Text("UID: $targetUid", Modifier.padding(top = 4.dp))
        }
        Text(VIBRATE_OP, Modifier.padding(top = 12.dp))
        Text(
            stringResource(
                R.string.app_ops_test_current_mode,
                currentMode?.let { modeLabel(context, it) } ?: stringResource(R.string.unknown)
            ),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(top = 8.dp)
        )
        if (notInstalled) {
            Text(
                stringResource(R.string.app_ops_test_not_installed),
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 8.dp)
            )
        }
        if (error.isNotEmpty()) {
            Text(
                stringResource(R.string.app_ops_test_error, error),
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 8.dp)
            )
        }
        Spacer(Modifier.padding(vertical = 8.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = { scope.launch { updateMode(AppOpsManager.MODE_ALLOWED) } },
                enabled = !busy && !notInstalled,
                modifier = Modifier.weight(1F)
            ) {
                Text(stringResource(R.string.allow))
            }
            OutlinedButton(
                onClick = { scope.launch { updateMode(AppOpsManager.MODE_IGNORED) } },
                enabled = !busy && !notInstalled,
                modifier = Modifier.weight(1F)
            ) {
                Text(stringResource(R.string.app_ops_mode_ignored))
            }
        }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = { scope.launch { updateMode(AppOpsManager.MODE_DEFAULT) } },
                enabled = !busy && !notInstalled,
                modifier = Modifier.weight(1F)
            ) {
                Text(stringResource(R.string.app_ops_mode_default))
            }
            OutlinedButton(
                onClick = { scope.launch { updateMode() } },
                enabled = !busy,
                modifier = Modifier.weight(1F)
            ) {
                Text(stringResource(R.string.refresh))
            }
        }
    }
}

private fun modeLabel(context: android.content.Context, mode: Int): String {
    return when (mode) {
        AppOpsManager.MODE_ALLOWED -> context.getString(R.string.app_ops_mode_allowed)
        AppOpsManager.MODE_IGNORED -> context.getString(R.string.app_ops_mode_ignored)
        AppOpsManager.MODE_ERRORED -> context.getString(R.string.app_ops_mode_errored)
        AppOpsManager.MODE_DEFAULT -> context.getString(R.string.app_ops_mode_default)
        else -> context.getString(R.string.app_ops_mode_unknown, mode)
    }
}
