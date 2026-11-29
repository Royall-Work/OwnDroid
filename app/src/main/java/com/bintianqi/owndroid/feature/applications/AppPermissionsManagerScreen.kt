package com.bintianqi.owndroid.feature.applications

import android.os.Build.VERSION
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bintianqi.owndroid.R
import com.bintianqi.owndroid.ui.NavIcon
import com.bintianqi.owndroid.ui.NoneText
import com.bintianqi.owndroid.utils.BottomPadding
import com.bintianqi.owndroid.utils.adaptiveInsets
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppPermissionsManagerScreen(vm: AppDetailsViewModel, onNavigateUp: () -> Unit) {
    val appInfo by vm.appInfo.collectAsStateWithLifecycle()
    val privilege by vm.privilegeState.collectAsStateWithLifecycle()
    val permissions by vm.permissionsState.collectAsStateWithLifecycle()
    val permissionsLoading by vm.permissionsLoading.collectAsStateWithLifecycle()
    val operations by vm.appOpsState.collectAsStateWithLifecycle()
    val modes by vm.appOpsModes.collectAsStateWithLifecycle()
    val operationsLoading by vm.appOpsLoading.collectAsStateWithLifecycle()
    val updating by vm.appOpsUpdating.collectAsStateWithLifecycle()
    val operationsError by vm.appOpsError.collectAsStateWithLifecycle()
    val pagerState = rememberPagerState(initialPage = 0, pageCount = { 2 })
    val scope = rememberCoroutineScope()
    var selectedOperationCode by rememberSaveable { mutableStateOf<Int?>(null) }
    val selectedOperation = operations.firstOrNull { it.code == selectedOperationCode }

    LaunchedEffect(Unit) {
        vm.getPermissions()
        vm.getAppOps()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            appInfo?.label ?: stringResource(R.string.permissions),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            vm.packageName,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                navigationIcon = { NavIcon(onNavigateUp) },
                actions = {
                    IconButton({
                        vm.getPermissions()
                        vm.getAppOps()
                    }) {
                        Icon(Icons.Default.Refresh, stringResource(R.string.refresh))
                    }
                }
            )
        },
        contentWindowInsets = adaptiveInsets()
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            TabRow(selectedTabIndex = pagerState.currentPage) {
                Tab(
                    selected = pagerState.currentPage == 0,
                    onClick = { scope.launch { pagerState.animateScrollToPage(0) } },
                    text = { Text(stringResource(R.string.runtime_permissions_tab)) }
                )
                Tab(
                    selected = pagerState.currentPage == 1,
                    onClick = { scope.launch { pagerState.animateScrollToPage(1) } },
                    text = { Text(stringResource(R.string.app_ops_tab)) }
                )
            }
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.weight(1F)
            ) { page ->
                when (page) {
                    0 -> RuntimePermissionsPage(
                        permissions, privilege.profile, permissionsLoading, vm::setPermission
                    )
                    1 -> AppOpsPage(
                        operations, modes, operationsLoading, updating, operationsError
                    ) { selectedOperationCode = it.code }
                }
            }
        }
    }

    if (selectedOperation != null) {
        AppOpsModeSheet(
            selectedOperation, modes, updating,
            { mode -> vm.setAppOpMode(selectedOperation, mode) },
            { selectedOperationCode = null }
        )
    }
}

@Composable
private fun RuntimePermissionsPage(
    permissions: Map<PermissionItem, Int>,
    isProfileOwner: Boolean,
    loading: Boolean,
    onSetPermission: (String, Int) -> Unit
) {
    LazyColumn(contentPadding = PaddingValues(bottom = BottomPadding)) {
        item {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                PermissionRadioButtonHint()
                Text(
                    stringResource(R.string.permission_policy_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        if (loading) item {
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp))
        }
        if (permissions.isEmpty() && !loading) item { NoneText() }
        items(permissions.toList(), key = { it.first.id }) { (permission, state) ->
            val grantRestricted = isProfileOwner && VERSION.SDK_INT >= 31 && (
                permission.id in profileOwnerRestrictedPermissions ||
                    (VERSION.SDK_INT >= 36 && permission.id.startsWith("android.permission.health."))
                )
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1F)) {
                    Text(permission.label, style = MaterialTheme.typography.titleMedium)
                    Text(
                        permission.id,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        stringResource(
                            if (permission.granted) R.string.permission_currently_granted
                            else R.string.permission_currently_denied
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (permission.granted) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.error
                    )
                }
                Column(horizontalAlignment = Alignment.End) {
                    PermissionRadioButtonRow(state, grantRestricted) { newState ->
                        onSetPermission(permission.id, newState)
                    }
                    if (grantRestricted) {
                        Text(
                            stringResource(R.string.permission_grant_restricted),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            HorizontalDivider()
        }
    }
}

@Composable
private fun AppOpsPage(
    operations: List<AppOpEntry>,
    modes: List<AppOpModeInfo>,
    loading: Boolean,
    updating: Boolean,
    error: String,
    onSelect: (AppOpEntry) -> Unit
) {
    var query by rememberSaveable { mutableStateOf("") }
    val search = query.trim().lowercase()
    val filtered = remember(operations, search) {
        operations.filter {
            search.isEmpty() || it.label.lowercase().contains(search) ||
                it.publicName.lowercase().contains(search) ||
                it.permission?.lowercase()?.contains(search) == true
        }
    }
    LazyColumn(contentPadding = PaddingValues(bottom = BottomPadding)) {
        item {
            OutlinedTextField(
                query,
                { query = it },
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                singleLine = true,
                label = { Text(stringResource(R.string.app_ops_search)) },
                leadingIcon = { Icon(Icons.Default.Search, null) }
            )
        }
        item {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    stringResource(R.string.app_ops_catalog_count, operations.size),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (updating) CircularProgressIndicator()
            }
        }
        item {
            Text(
                stringResource(R.string.app_ops_catalog_description),
                Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (loading) item {
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp))
        }
        if (error.isNotEmpty()) item {
            Text(
                stringResource(R.string.app_ops_load_error, error),
                Modifier.padding(16.dp),
                color = MaterialTheme.colorScheme.error
            )
        }
        if (filtered.isEmpty() && !loading) item { NoneText() }
        items(filtered, key = { it.code }) { operation ->
            val modeText = operation.currentMode?.let { value ->
                modes.firstOrNull { it.value == value }?.label ?: "Mode $value"
            } ?: stringResource(R.string.app_ops_unavailable)
            Row(
                Modifier.fillMaxWidth().clickable { onSelect(operation) }
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1F)) {
                    Text(operation.label, style = MaterialTheme.typography.titleMedium)
                    Text(
                        operation.publicName,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (operation.permission != null) {
                        Text(
                            operation.permission,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Text(
                    modeText,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(start = 8.dp)
                )
            }
            HorizontalDivider()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppOpsModeSheet(
    operation: AppOpEntry,
    modes: List<AppOpModeInfo>,
    updating: Boolean,
    onSetMode: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
            Text(operation.label, style = MaterialTheme.typography.headlineSmall)
            Text(
                operation.publicName,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                stringResource(R.string.app_ops_operation_code, operation.code),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (operation.permission != null) {
                Text(
                    stringResource(R.string.app_ops_associated_permission, operation.permission),
                    Modifier.padding(top = 12.dp),
                    style = MaterialTheme.typography.bodySmall
                )
            }
            if (operation.switchName != null && operation.switchCode != operation.code) {
                Text(
                    stringResource(R.string.app_ops_switch_operation, operation.switchName),
                    style = MaterialTheme.typography.bodySmall
                )
            }
            Text(
                stringResource(
                    if (operation.uidMode) R.string.app_ops_uid_scope
                    else R.string.app_ops_package_scope
                ),
                Modifier.padding(top = 8.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (operation.defaultMode != null) {
                val defaultLabel = modes.firstOrNull { it.value == operation.defaultMode }?.label
                    ?: "Mode ${operation.defaultMode}"
                Text(
                    stringResource(R.string.app_ops_default_mode, defaultLabel),
                    Modifier.padding(top = 8.dp),
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            if (operation.restrictsRead) {
                Text(
                    stringResource(R.string.app_ops_read_restricted),
                    Modifier.padding(top = 6.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (operation.readError != null) {
                Text(
                    stringResource(R.string.app_ops_read_error, operation.readError),
                    Modifier.padding(top = 6.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            HorizontalDivider(Modifier.padding(vertical = 12.dp))
            Text(stringResource(R.string.app_ops_choose_mode), style = MaterialTheme.typography.titleMedium)
            modes.forEach { mode ->
                Row(
                    Modifier.fillMaxWidth().clickable(enabled = !updating) {
                        onSetMode(mode.value)
                    }.padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(
                        selected = operation.currentMode == mode.value,
                        onClick = { onSetMode(mode.value) },
                        enabled = !updating
                    )
                    Column(Modifier.weight(1F)) {
                        Text(mode.label)
                        Text(
                            "Mode ${mode.value} · ${mode.name}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            if (updating) {
                CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally))
            }
        }
    }
}
