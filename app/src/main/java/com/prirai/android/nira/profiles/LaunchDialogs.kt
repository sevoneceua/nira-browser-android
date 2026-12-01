package com.prirai.android.nira.profiles

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.prirai.android.nira.R
import com.prirai.android.nira.browser.profile.BrowserProfile
import com.prirai.android.nira.proxy.ProxyTester
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * "Sure you want to switch?" dialog: the browser is running another profile.
 * 1. close it and open the new one, 2. go back to the running one, 3. cancel.
 */
@Composable
internal fun SwitchProfileDialog(
    runningName: String,
    targetName: String,
    onCloseAndOpen: () -> Unit,
    onReturn: () -> Unit,
    onCancel: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(R.string.np_switch_title, runningName)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = onCloseAndOpen) {
                    Text("1. " + stringResource(R.string.np_switch_close_open, runningName, targetName))
                }
                TextButton(onClick = onReturn) {
                    Text("2. " + stringResource(R.string.np_switch_return, runningName))
                }
                TextButton(onClick = onCancel) { Text("3. " + stringResource(R.string.np_action_cancel)) }
            }
        },
        confirmButton = {},
    )
}

/**
 * Checks every proxy of the profile before launching. Starts the profile automatically as soon
 * as at least one proxy works; if none does, the profile is NOT launched (fail closed).
 */
@Composable
internal fun LaunchCheckDialog(
    profile: BrowserProfile,
    onProceed: (Map<String, ProxyTester.Result?>) -> Unit,
    onCancel: () -> Unit,
) {
    var attempt by remember { mutableIntStateOf(0) }
    var results by remember { mutableStateOf<Map<String, ProxyTester.Result?>>(emptyMap()) }

    LaunchedEffect(attempt) {
        results = profile.proxies.associate { it.id to null }
        coroutineScope {
            val jobs = profile.proxies.map { p ->
                async(Dispatchers.IO) { p.id to ProxyTester.test(p) }
            }
            jobs.forEach { j ->
                val (id, r) = j.await()
                results = results + (id to r)
            }
        }
    }

    val done = results.isNotEmpty() && results.values.all { it != null }
    val anyOk = results.values.any { it is ProxyTester.Result.Ok }
    LaunchedEffect(done, anyOk) {
        if (done && anyOk) {
            delay(600)
            onProceed(results)
        }
    }

    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(R.string.np_check_title, profile.name)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                profile.proxies.forEachIndexed { i, p ->
                    val r = results[p.id]
                    Column {
                        Text(
                            "${i + 1}. ${typeLabel(p.type)} ${p.displayName}",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            when (r) {
                                null -> stringResource(R.string.np_check_checking)
                                is ProxyTester.Result.Ok -> r.summary()
                                is ProxyTester.Result.Failed -> "✗ ${r.reason}"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = when (r) {
                                is ProxyTester.Result.Failed -> MaterialTheme.colorScheme.error
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                }
                if (done && !anyOk) {
                    Text(
                        stringResource(R.string.np_check_none_work),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        },
        confirmButton = {
            if (done && !anyOk) {
                TextButton(onClick = { attempt++ }) { Text(stringResource(R.string.np_check_retry)) }
            }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.np_action_cancel)) } },
    )
}
