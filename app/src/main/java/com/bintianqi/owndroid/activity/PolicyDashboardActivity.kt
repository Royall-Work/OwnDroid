package com.bintianqi.owndroid.activity

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.os.Build.VERSION
import android.os.Bundle
import android.os.Process
import android.os.UserManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bintianqi.owndroid.MyApplication
import com.bintianqi.owndroid.R
import com.bintianqi.owndroid.feature.password.keyguardDisabledFeatures
import com.bintianqi.owndroid.feature.user_restriction.UserRestrictionCategory
import com.bintianqi.owndroid.feature.user_restriction.UserRestrictionsRepository
import com.bintianqi.owndroid.ui.theme.OwnDroidTheme
import com.bintianqi.owndroid.utils.adaptiveInsets
import com.bintianqi.owndroid.utils.getPrivilegeStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class PolicyDashboardActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val app = application as MyApplication
        setContent {
            val theme by app.container.themeState.collectAsState()
            var refreshKey by remember { mutableIntStateOf(0) }
            var snapshot by remember { mutableStateOf<PolicyDashboardSnapshot?>(null) }
            var loading by remember { mutableStateOf(true) }
            LaunchedEffect(refreshKey) {
                loading = true
                snapshot = withContext(Dispatchers.IO) { loadPolicyDashboard(app) }
                loading = false
            }
            OwnDroidTheme(theme) {
                PolicyDashboardScreen(snapshot, loading, { refreshKey++ }, ::finish)
            }
        }
    }
}

private data class DashboardMetric(
    val label: Int,
    val value: String,
    val detail: String? = null,
    val active: Boolean = false
)

private data class DashboardRestrictionGroup(
    val title: String,
    val icon: Int,
    val restrictions: List<String>
)

private data class PolicyDashboardSnapshot(
    val ownerTitle: String,
    val userId: Int,
    val ownerFlags: List<String>,
    val activeRestrictionCount: Int?,
    val restrictionGroups: List<DashboardRestrictionGroup>,
    val controlledAppCount: Int?,
    val securityPolicyCount: Int?,
    val appPolicies: List<DashboardMetric>,
    val networkPolicies: List<DashboardMetric>,
    val securityPolicies: List<DashboardMetric>,
    val unavailableCount: Int
)

private fun loadPolicyDashboard(app: MyApplication): PolicyDashboardSnapshot {
    val context = app
    val helper = app.container.privilegeHelper
    var unavailableCount = 0

    fun <T> read(block: () -> T): Pair<Boolean, T?> = try {
        true to block()
    } catch (_: Exception) {
        unavailableCount++
        false to null
    }

    val manager = read { helper.dpm }.second
    val admin = read { helper.dar }.second

    fun <T> readDpm(block: (DevicePolicyManager, ComponentName) -> T): Pair<Boolean, T?> {
        if (manager == null || admin == null) {
            unavailableCount++
            return false to null
        }
        return read { block(manager, admin) }
    }

    val owner = if (manager != null && admin != null) {
        read { getPrivilegeStatus(manager, admin, helper.dhizuku) }.second
    } else null
    val privilege = owner ?: app.container.privilegeState.value

    val restrictionsQuery = read {
        context.getSystemService(UserManager::class.java)!!.userRestrictions
    }
    val restrictions = restrictionsQuery.second ?: Bundle.EMPTY
    val activeIds = restrictions.keySet().filter { restrictions.getBoolean(it) }
    val knownIds = mutableSetOf<String>()
    val restrictionGroups = UserRestrictionCategory.entries.mapNotNull { category ->
        val items = UserRestrictionsRepository.getData(category.name).second
            .filter { it.id in activeIds }
        knownIds.addAll(items.map { it.id })
        if (items.isEmpty()) null else DashboardRestrictionGroup(
            context.getString(category.title), category.icon,
            items.map { context.getString(it.name) }
        )
    }.toMutableList()
    val unknownRestrictions = activeIds.filterNot { it in knownIds }
    if (unknownRestrictions.isNotEmpty()) {
        restrictionGroups += DashboardRestrictionGroup(
            context.getString(R.string.dashboard_other_restrictions),
            R.drawable.more_horiz_fill0,
            unknownRestrictions
        )
    }

    val appPolicies = mutableListOf<DashboardMetric>()
    val controlledPackages = mutableSetOf<String>()
    var appPolicyQueriesAvailable = 0

    if (VERSION.SDK_INT >= 30) {
        val (available, packages) = readDpm { dpm, component ->
            dpm.getUserControlDisabledPackages(component)
        }
        val values = packages.orEmpty()
        if (available) appPolicyQueriesAvailable++
        controlledPackages.addAll(values)
        appPolicies += DashboardMetric(
            R.string.dashboard_user_control_disabled,
            if (!available) context.getString(R.string.dashboard_unavailable)
            else app.getString(R.string.dashboard_apps_count, values.size),
            packageDetails(context, values), values.isNotEmpty()
        )
    }
    if (VERSION.SDK_INT >= 28) {
        val (available, packages) = readDpm { dpm, component ->
            dpm.getMeteredDataDisabledPackages(component)
        }
        val values = packages.orEmpty()
        if (available) appPolicyQueriesAvailable++
        controlledPackages.addAll(values)
        appPolicies += DashboardMetric(
            R.string.dashboard_metered_data_disabled,
            if (!available) context.getString(R.string.dashboard_unavailable)
            else app.getString(R.string.dashboard_apps_count, values.size),
            packageDetails(context, values), values.isNotEmpty()
        )
    }
    if (VERSION.SDK_INT >= 23) {
        val (available, packages) = readDpm { dpm, component ->
            dpm.getLockTaskPackages(component).toList()
        }
        val values = packages.orEmpty()
        if (available) appPolicyQueriesAvailable++
        controlledPackages.addAll(values)
        appPolicies += DashboardMetric(
            R.string.dashboard_lock_task_allowlist,
            if (!available) context.getString(R.string.dashboard_unavailable)
            else app.getString(R.string.dashboard_apps_count, values.size),
            packageDetails(context, values), values.isNotEmpty()
        )
    }

    val networkPolicies = mutableListOf<DashboardMetric>()
    if (VERSION.SDK_INT >= 24) {
        val (vpnAvailable, vpnPackage) = readDpm { dpm, component ->
            dpm.getAlwaysOnVpnPackage(component)
        }
        networkPolicies += DashboardMetric(
            R.string.dashboard_always_on_vpn,
            if (!vpnAvailable) context.getString(R.string.dashboard_unavailable)
            else vpnPackage ?: context.getString(R.string.dashboard_not_configured),
            active = !vpnPackage.isNullOrEmpty()
        )
    }
    if (VERSION.SDK_INT >= 29) {
        val (lockdownAvailable, lockdown) = readDpm { dpm, component ->
            dpm.isAlwaysOnVpnLockdownEnabled(component)
        }
        networkPolicies += DashboardMetric(
            R.string.dashboard_vpn_lockdown,
            if (!lockdownAvailable) context.getString(R.string.dashboard_unavailable)
            else context.getString(
                if (lockdown == true) R.string.dashboard_enabled
                else R.string.dashboard_disabled
            ),
            active = lockdown == true
        )
    }

    val securityPolicies = mutableListOf<DashboardMetric>()
    val (qualityAvailable, quality) = readDpm { dpm, component ->
        dpm.getPasswordQuality(component)
    }
    securityPolicies += DashboardMetric(
        R.string.dashboard_password_quality,
        if (!qualityAvailable) context.getString(R.string.dashboard_unavailable)
        else passwordQualityLabel(
            context, quality ?: DevicePolicyManager.PASSWORD_QUALITY_UNSPECIFIED
        ),
        active = qualityAvailable && quality != null &&
                quality != DevicePolicyManager.PASSWORD_QUALITY_UNSPECIFIED
    )

    val (minimumLengthAvailable, minimumLength) = readDpm { dpm, component ->
        dpm.getPasswordMinimumLength(component)
    }
    securityPolicies += DashboardMetric(
        R.string.dashboard_min_password_length,
        if (!minimumLengthAvailable) context.getString(R.string.dashboard_unavailable)
        else if ((minimumLength ?: 0) == 0) context.getString(R.string.dashboard_not_configured)
        else minimumLength.toString(),
        active = (minimumLength ?: 0) > 0
    )

    val (maxLockAvailable, maxLockTime) = readDpm { dpm, component ->
        dpm.getMaximumTimeToLock(component)
    }
    securityPolicies += DashboardMetric(
        R.string.dashboard_max_time_to_lock,
        if (!maxLockAvailable) context.getString(R.string.dashboard_unavailable)
        else if ((maxLockTime ?: 0L) == 0L) context.getString(R.string.dashboard_no_limit)
        else formatPolicyDuration(maxLockTime!!),
        active = (maxLockTime ?: 0L) > 0L
    )

    val (historyAvailable, historyLength) = readDpm { dpm, component ->
        dpm.getPasswordHistoryLength(component)
    }
    securityPolicies += DashboardMetric(
        R.string.dashboard_password_history,
        if (!historyAvailable) context.getString(R.string.dashboard_unavailable)
        else if ((historyLength ?: 0) == 0) context.getString(R.string.dashboard_not_configured)
        else historyLength.toString(),
        active = (historyLength ?: 0) > 0
    )

    val (wipeAvailable, wipeAttempts) = readDpm { dpm, component ->
        dpm.getMaximumFailedPasswordsForWipe(component)
    }
    securityPolicies += DashboardMetric(
        R.string.dashboard_failed_attempts,
        if (!wipeAvailable) context.getString(R.string.dashboard_unavailable)
        else if ((wipeAttempts ?: 0) == 0) context.getString(R.string.dashboard_not_configured)
        else wipeAttempts.toString(),
        active = (wipeAttempts ?: 0) > 0
    )

    val (expirationAvailable, expiration) = readDpm { dpm, component ->
        dpm.getPasswordExpirationTimeout(component)
    }
    securityPolicies += DashboardMetric(
        R.string.dashboard_password_expiration,
        if (!expirationAvailable) context.getString(R.string.dashboard_unavailable)
        else if ((expiration ?: 0L) == 0L) context.getString(R.string.dashboard_no_expiration)
        else formatPolicyDuration(expiration!!),
        active = (expiration ?: 0L) > 0L
    )

    if (VERSION.SDK_INT >= 31) {
        val (complexityAvailable, complexity) = readDpm { dpm, _ ->
            dpm.requiredPasswordComplexity
        }
        securityPolicies += DashboardMetric(
            R.string.dashboard_password_complexity,
            if (!complexityAvailable) context.getString(R.string.dashboard_unavailable)
            else passwordComplexityLabel(
                context, complexity ?: DevicePolicyManager.PASSWORD_COMPLEXITY_NONE
            ),
            active = (complexity ?: 0) != DevicePolicyManager.PASSWORD_COMPLEXITY_NONE
        )
    }

    val (keyguardAvailable, keyguardFlags) = readDpm { dpm, component ->
        dpm.getKeyguardDisabledFeatures(component)
    }
    val disabledKeyguardFeatures = if (keyguardAvailable && keyguardFlags != null) {
        keyguardDisabledFeatures.filter { keyguardFlags and it.id != 0 }
            .map { context.getString(it.text) }
    } else emptyList()
    securityPolicies += DashboardMetric(
        R.string.dashboard_keyguard_features,
        if (!keyguardAvailable) context.getString(R.string.dashboard_unavailable)
        else if (disabledKeyguardFeatures.isEmpty()) context.getString(R.string.dashboard_none)
        else app.getString(R.string.dashboard_items_count, disabledKeyguardFeatures.size),
        disabledKeyguardFeatures.takeIf { it.isNotEmpty() }?.joinToString("\n"),
        disabledKeyguardFeatures.isNotEmpty()
    )

    if (VERSION.SDK_INT >= 24) {
        val (captureAvailable, captureDisabled) = readDpm { dpm, component ->
            dpm.getScreenCaptureDisabled(component)
        }
        securityPolicies += DashboardMetric(
            R.string.dashboard_screen_capture,
            if (!captureAvailable) context.getString(R.string.dashboard_unavailable)
            else context.getString(
                if (captureDisabled == true) R.string.dashboard_disabled
                else R.string.dashboard_allowed
            ),
            active = captureDisabled == true
        )
    }

    val ownerFlags = buildList {
        if (privilege.work) add(context.getString(R.string.dashboard_managed_profile))
        if (privilege.org) add(context.getString(R.string.dashboard_org_owned))
        if (privilege.affiliated) add(context.getString(R.string.dashboard_affiliated))
        if (privilege.dhizuku) add(context.getString(R.string.dashboard_dhizuku))
    }
    val ownerTitle = when {
        privilege.device -> context.getString(R.string.dashboard_device_owner)
        privilege.profile -> context.getString(R.string.dashboard_profile_owner)
        else -> context.getString(R.string.dashboard_not_managed)
    }

    return PolicyDashboardSnapshot(
        ownerTitle = ownerTitle,
        userId = Process.myUid() / 100000,
        ownerFlags = ownerFlags,
        activeRestrictionCount = if (restrictionsQuery.first) activeIds.size else null,
        restrictionGroups = restrictionGroups,
        controlledAppCount = controlledPackages.size.takeIf { appPolicyQueriesAvailable > 0 },
        securityPolicyCount = securityPolicies.count { it.active }.takeIf {
            securityPolicies.any { metric ->
                metric.value != context.getString(R.string.dashboard_unavailable)
            }
        },
        appPolicies = appPolicies,
        networkPolicies = networkPolicies,
        securityPolicies = securityPolicies,
        unavailableCount = unavailableCount
    )
}

private fun packageDetails(context: android.content.Context, packages: List<String>): String? {
    if (packages.isEmpty()) return null
    val lines = packages.take(4).toMutableList()
    if (packages.size > 4) {
        lines += context.getString(R.string.dashboard_more_items, packages.size - 4)
    }
    return lines.joinToString("\n")
}

private fun passwordQualityLabel(context: android.content.Context, quality: Int): String {
    val label = when (quality) {
        DevicePolicyManager.PASSWORD_QUALITY_SOMETHING -> R.string.dashboard_password_pattern
        DevicePolicyManager.PASSWORD_QUALITY_NUMERIC -> R.string.dashboard_password_numeric
        DevicePolicyManager.PASSWORD_QUALITY_NUMERIC_COMPLEX -> R.string.dashboard_password_numeric_complex
        DevicePolicyManager.PASSWORD_QUALITY_ALPHABETIC -> R.string.dashboard_password_alphabetic
        DevicePolicyManager.PASSWORD_QUALITY_ALPHANUMERIC -> R.string.dashboard_password_alphanumeric
        DevicePolicyManager.PASSWORD_QUALITY_COMPLEX -> R.string.dashboard_password_complex
        else -> R.string.dashboard_password_unspecified
    }
    return context.getString(label)
}

private fun passwordComplexityLabel(context: android.content.Context, complexity: Int): String {
    val label = when (complexity) {
        DevicePolicyManager.PASSWORD_COMPLEXITY_LOW -> R.string.dashboard_complexity_low
        DevicePolicyManager.PASSWORD_COMPLEXITY_MEDIUM -> R.string.dashboard_complexity_medium
        DevicePolicyManager.PASSWORD_COMPLEXITY_HIGH -> R.string.dashboard_complexity_high
        else -> R.string.dashboard_complexity_none
    }
    return context.getString(label)
}

private fun formatPolicyDuration(milliseconds: Long): String {
    val seconds = milliseconds / 1000
    return when {
        seconds >= 86400 && seconds % 86400 == 0L -> seconds.div(86400).toString() + " d"
        seconds >= 3600 && seconds % 3600 == 0L -> seconds.div(3600).toString() + " h"
        seconds >= 60 && seconds % 60 == 0L -> seconds.div(60).toString() + " min"
        else -> seconds.toString() + " sec"
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PolicyDashboardScreen(
    snapshot: PolicyDashboardSnapshot?,
    loading: Boolean,
    onRefresh: () -> Unit,
    onBack: () -> Unit
) {
    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Text(stringResource(R.string.policy_dashboard)) },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.Default.ArrowBack, null)
                        }
                    },
                    actions = {
                        IconButton(onClick = onRefresh, enabled = !loading) {
                            Icon(painterResource(R.drawable.refresh_fill0), null)
                        }
                    }
                )
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        contentWindowInsets = adaptiveInsets()
    ) { padding ->
        if (snapshot == null) {
            Box(
                Modifier.fillMaxSize().padding(padding),
                contentAlignment = Alignment.Center
            ) {
                if (loading) CircularProgressIndicator()
                else Text(stringResource(R.string.dashboard_load_failed))
            }
        } else {
            LazyColumn(
                Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item { DashboardOwnerCard(snapshot) }
                item {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        DashboardStat(
                            snapshot.activeRestrictionCount?.toString() ?: "—",
                            stringResource(R.string.dashboard_active_restrictions),
                            Modifier.weight(1f)
                        )
                        DashboardStat(
                            snapshot.controlledAppCount?.toString() ?: "—",
                            stringResource(R.string.dashboard_policy_apps),
                            Modifier.weight(1f)
                        )
                        DashboardStat(
                            snapshot.securityPolicyCount?.toString() ?: "—",
                            stringResource(R.string.dashboard_security_policies),
                            Modifier.weight(1f)
                        )
                    }
                }
                item { DashboardRestrictions(snapshot) }
                if (snapshot.appPolicies.isNotEmpty()) {
                    item {
                        DashboardSection(
                            R.string.dashboard_application_controls,
                            R.drawable.apps_fill0
                        ) {
                            DashboardMetrics(snapshot.appPolicies)
                        }
                    }
                }
                if (snapshot.networkPolicies.isNotEmpty()) {
                    item {
                        DashboardSection(
                            R.string.dashboard_network_policies,
                            R.drawable.wifi_fill0
                        ) {
                            DashboardMetrics(snapshot.networkPolicies)
                        }
                    }
                }
                item {
                    DashboardSection(R.string.dashboard_security, R.drawable.security_fill0) {
                        DashboardMetrics(snapshot.securityPolicies)
                    }
                }
                if (snapshot.unavailableCount > 0) {
                    item {
                        Text(
                            stringResource(R.string.dashboard_partial_info),
                            Modifier.padding(horizontal = 4.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DashboardOwnerCard(snapshot: PolicyDashboardSnapshot) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    painterResource(R.drawable.verified_fill0), null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(26.dp)
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(snapshot.ownerTitle, style = MaterialTheme.typography.titleLarge)
                    Text(
                        stringResource(R.string.dashboard_user_id, snapshot.userId),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (snapshot.ownerFlags.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    snapshot.ownerFlags.forEach { flag ->
                        AssistChip(
                            onClick = {},
                            label = { Text(flag) },
                            enabled = false
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DashboardStat(value: String, label: String, modifier: Modifier = Modifier) {
    Card(
        modifier,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer
        )
    ) {
        Column(Modifier.padding(vertical = 14.dp, horizontal = 10.dp)) {
            Text(
                value,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSecondaryContainer
            )
            Text(
                label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun DashboardRestrictions(snapshot: PolicyDashboardSnapshot) {
    DashboardSection(R.string.dashboard_effective_restrictions, R.drawable.person_off) {
        Text(
            stringResource(R.string.dashboard_restrictions_description),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (snapshot.activeRestrictionCount == null) {
            Text(
                stringResource(R.string.dashboard_unavailable),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else if (snapshot.activeRestrictionCount == 0) {
            Text(
                stringResource(R.string.dashboard_no_restrictions),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            snapshot.restrictionGroups.forEachIndexed { index, group ->
                if (index > 0) HorizontalDivider()
                Row(
                    Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        painterResource(group.icon), null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        group.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        group.restrictions.size.toString(),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                group.restrictions.forEach { restriction ->
                    Text(
                        restriction,
                        Modifier.fillMaxWidth().padding(start = 26.dp, top = 3.dp, bottom = 3.dp),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        }
    }
}

@Composable
private fun DashboardSection(
    title: Int,
    icon: Int,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(Modifier.fillMaxWidth()) {
        Column(
            Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    painterResource(icon), null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(Modifier.width(10.dp))
                Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
            }
            content()
        }
    }
}

@Composable
private fun DashboardMetrics(metrics: List<DashboardMetric>) {
    metrics.forEachIndexed { index, metric ->
        if (index > 0) HorizontalDivider()
        Column(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    stringResource(metric.label),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(Modifier.width(12.dp))
                Text(
                    metric.value,
                    color = if (metric.active) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (metric.active) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (metric.detail != null) {
                Text(
                    metric.detail,
                    Modifier.fillMaxWidth().padding(top = 3.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
