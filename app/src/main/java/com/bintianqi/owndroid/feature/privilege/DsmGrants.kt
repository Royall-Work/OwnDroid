package com.bintianqi.owndroid.feature.privilege

import android.app.AppOpsManager
import android.app.PendingIntent
import android.app.admin.DevicePolicyManager
import android.content.*
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.content.res.XmlResourceParser
import android.database.Cursor
import android.net.Uri
import android.os.*
import android.os.Build.VERSION
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.*
import androidx.compose.material3.MaterialTheme.colorScheme
import androidx.compose.material3.MaterialTheme.typography
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bintianqi.owndroid.MyApplication
import com.bintianqi.owndroid.R
import com.bintianqi.owndroid.Receiver
import com.bintianqi.owndroid.ui.ErrorDialog
import com.bintianqi.owndroid.ui.MyLazyScaffold
import com.bintianqi.owndroid.ui.theme.OwnDroidTheme
import com.bintianqi.owndroid.utils.HorizontalPadding
import com.bintianqi.owndroid.utils.getAppInfo
import com.bintianqi.owndroid.utils.viewModelFactory
import com.google.accompanist.drawablepainter.rememberDrawablePainter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import java.io.IOException
import java.lang.reflect.InvocationTargetException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

private fun dsmUserId(uid: Int): Int = try {
    UserHandle::class.java.getDeclaredMethod("getUserId", Int::class.javaPrimitiveType!!)
        .apply { isAccessible = true }
        .invoke(null, uid) as Int
} catch (_: Exception) {
    uid / 100000
}

const val DSM_SDK_VERSION = 3
const val DSM_DEVICE_DELEGATION_ACTION = "android.app.develop.action.DEVICE_DELEGATION"
const val DSM_APP_LIST_ACTION = "android.app.develop.action.APP_DELEGATION_LIST"
const val DSM_APP_AUTH_ACTION = "android.app.develop.action.APP_DELEGATION_AUTH"
const val DSM_APP_AUTH_PERMISSIONS = "android.app.develop.action.APP_DELEGATION_AUTH_PERMISSIONS"
const val DSM_METADATA = "android.app.develop.delegation"
const val DSM_SCOPE_INSTALL_UNINSTALL = "dsm-delegation-install-uninstall-app"
const val DSM_SCOPE_SET_APP_OPS = "dsm-delegation-set-app-ops"

const val DSM_METHOD_GET_SELF_SCOPES = "CenterAppBridge:METHOD_GET_SELF_SCOPES"
const val DSM_METHOD_GET_SDK_VERSION = "CenterAppBridge:METHOD_GET_SDK_VERSION"
const val DSM_METHOD_INSTALL_APP = "CenterAppBridge:METHOD_INSTALL_APP"
const val DSM_METHOD_UNINSTALL_APP = "CenterAppBridge:METHOD_UNINSTALL_APP"
const val DSM_METHOD_SET_APP_OPS = "CenterAppBridge:METHOD_SET_APP_OPS"
const val DSM_METHOD_RESET_APP_OPS = "CenterAppBridge:METHOD_RESET_APP_OPS"
const val DSM_EXTRA_SCOPES = "CenterAppBridge:EXTRA_SCOPES"
const val DSM_EXTRA_SDK_VERSION = "CenterAppBridge:EXTRA_SDK_VERSION"
const val DSM_EXTRA_APP_OP_CODE = "CenterAppBridge:EXTRA_APP_OP_CODE"
const val DSM_EXTRA_APP_OP_MODE = "CenterAppBridge:EXTRA_APP_OP_MODE"
const val DSM_EXTRA_USER_ID = "CenterAppBridge:EXTRA_USER_ID"

data class DsmScope(
    val id: String, val title: String, val description: String, val minApi: Int = 26,
    val ownerRequirement: DsmOwnerRequirement = DsmOwnerRequirement.AnyOwner
)
enum class DsmOwnerRequirement { AnyOwner, DeviceOwnerOrOrgOwnedProfile, NetworkLoggingOwner }
val dsmScopes = listOf(
    DsmScope(DevicePolicyManager.DELEGATION_APP_RESTRICTIONS, "Manage application restrictions", "Read and update managed application restrictions."),
    DsmScope(DevicePolicyManager.DELEGATION_BLOCK_UNINSTALL, "Block app uninstall", "Control whether selected apps can be uninstalled."),
    DsmScope(DevicePolicyManager.DELEGATION_CERT_INSTALL, "Manage certificates", "Install and manage certificates through DevicePolicyManager."),
    DsmScope(DevicePolicyManager.DELEGATION_CERT_SELECTION, "Select KeyChain certificates", "Receive delegated KeyChain certificate selection requests.", 29),
    DsmScope(DevicePolicyManager.DELEGATION_ENABLE_SYSTEM_APP, "Enable system apps", "Enable preinstalled system applications."),
    DsmScope(DevicePolicyManager.DELEGATION_INSTALL_EXISTING_PACKAGE, "Install existing packages", "Install packages already present on the device into this user.", 28),
    DsmScope(DevicePolicyManager.DELEGATION_KEEP_UNINSTALLED_PACKAGES, "Keep uninstalled packages", "Keep selected packages available for later installation.", 28),
    DsmScope(DevicePolicyManager.DELEGATION_NETWORK_LOGGING, "Network logging", "Receive network logs for this user. Delegating this scope transfers log callbacks to the client.", 29, DsmOwnerRequirement.NetworkLoggingOwner),
    DsmScope(DevicePolicyManager.DELEGATION_PACKAGE_ACCESS, "Change package state", "Manage package access and package visibility state."),
    DsmScope(DevicePolicyManager.DELEGATION_PERMISSION_GRANT, "Grant runtime permissions", "Manage runtime permission grants and permission policy."),
    DsmScope(DevicePolicyManager.DELEGATION_SECURITY_LOGGING, "Security logging", "Receive security logs. Delegating this scope transfers log callbacks to the client.", 31, DsmOwnerRequirement.DeviceOwnerOrOrgOwnedProfile),
    DsmScope(DSM_SCOPE_INSTALL_UNINSTALL, "Install and uninstall apps (DSM)", "Use OwnDroid as the package installer provider. System confirmation may still be required.", 23),
    DsmScope(DSM_SCOPE_SET_APP_OPS, "Set AppOps (DSM)", "Change or reset AppOps for apps in this Android user. Reading AppOps is not included.", 28)
)
data class DsmClient(
    val app: com.bintianqi.owndroid.utils.AppInfo,
    val requiredScopes: List<String>,
    val grantedScopes: Set<String>,
    val protectedNativeScopes: Set<String>
)
data class DsmOwnerState(
    val isOwner: Boolean = false, val isDeviceOwner: Boolean = false, val isProfileOwner: Boolean = false,
    val isOrgOwnedProfile: Boolean = false, val userId: Int = 0
)

class DsmGrantsRepository(context: Context) {
    private val app = context.applicationContext
    private val pm = app.packageManager
    private val dpm = app.getSystemService(DevicePolicyManager::class.java)!!
    private val admin = ComponentName(app, Receiver::class.java)
    private val prefs = app.getSharedPreferences("dsm-delegations", Context.MODE_PRIVATE)

    fun ownerState(): DsmOwnerState {
        val deviceOwner = dpm.isDeviceOwnerApp(app.packageName)
        val profileOwner = dpm.isProfileOwnerApp(app.packageName)
        val orgOwned = VERSION.SDK_INT >= 30 && profileOwner && dpm.isOrganizationOwnedDeviceWithManagedProfile()
        return DsmOwnerState(deviceOwner || profileOwner, deviceOwner, profileOwner, orgOwned, dsmUserId(Process.myUid()))
    }

    fun requireOwner() {
        if (!ownerState().isOwner) throw SecurityException("OwnDroid must be the active Device Owner or Profile Owner in this Android user.")
    }

    private fun nativeScopesKey(packageName: String) = "native:$packageName"

    private fun getNativeScopes(packageName: String): Set<String> =
        if (VERSION.SDK_INT >= 26) dpm.getDelegatedScopes(admin, packageName).toSet() else emptySet()

    fun getGrantedScopes(packageName: String): Set<String> {
        requireOwner()
        return getNativeScopes(packageName) + prefs.getStringSet(packageName, emptySet()).orEmpty()
    }

    private fun createClient(
        packageName: String,
        info: android.content.pm.ApplicationInfo,
        required: List<String>
    ): DsmClient {
        val declared = required.toSet()
        val native = getNativeScopes(packageName).intersect(declared)
        val managedNative = prefs.getStringSet(nativeScopesKey(packageName), emptySet()).orEmpty().intersect(native)
        val custom = prefs.getStringSet(packageName, emptySet()).orEmpty().intersect(declared)
        return DsmClient(
            getAppInfo(pm, info), required, native + custom, native - managedNative
        )
    }

    fun getRequiredScopes(packageName: String): List<String> {
        val receiver = queryReceivers(Intent(DSM_DEVICE_DELEGATION_ACTION).setPackage(packageName)).firstOrNull()
            ?: throw IllegalArgumentException("The application does not advertise a DSM device delegation receiver.")
        return readRequiredScopes(receiver)
    }

    fun findClient(packageName: String): DsmClient {
        requireOwner()
        val flags = if (VERSION.SDK_INT >= 24) PackageManager.MATCH_DISABLED_COMPONENTS else 0
        val info = pm.getApplicationInfo(packageName, flags)
        return createClient(packageName, info, getRequiredScopes(packageName))
    }

    fun getClients(): List<DsmClient> {
        requireOwner()
        val receivers = queryReceivers(Intent(DSM_DEVICE_DELEGATION_ACTION))
        return receivers.map { it.activityInfo.packageName }.distinct().filter { it != app.packageName }
            .mapNotNull { packageName ->
                try {
                    val info = pm.getApplicationInfo(packageName, 0)
                    val receiver = receivers.firstOrNull { it.activityInfo.packageName == packageName } ?: return@mapNotNull null
                    val required = readRequiredScopes(receiver)
                    if (required.isEmpty()) return@mapNotNull null
                    createClient(packageName, info, required)
                } catch (_: Exception) { null }
            }.sortedBy { it.app.label.lowercase() }
    }

    fun setGrantedScopes(packageName: String, requested: Collection<String>) {
        requireOwner()
        val declared = getRequiredScopes(packageName).toSet()
        val granted = requested.toSet()
        if (!declared.containsAll(granted)) throw SecurityException("A client can only receive scopes declared in its DSM metadata.")
        val owner = ownerState()
        val supported = granted.filter { isScopeSupported(it, owner) }.toSet()
        val requestedNative = supported.filter { id -> dsmScopes.any { it.id == id && !it.id.startsWith("dsm-") } }.toSet()
        val customScopes = supported.filter { it == DSM_SCOPE_INSTALL_UNINSTALL || it == DSM_SCOPE_SET_APP_OPS }.toSet()
        if (VERSION.SDK_INT >= 26) {
            val existingNative = getNativeScopes(packageName)
            val previouslyManaged = prefs.getStringSet(nativeScopesKey(packageName), emptySet()).orEmpty().intersect(existingNative)
            val externallyManaged = existingNative - previouslyManaged
            val stillManaged = previouslyManaged.intersect(requestedNative)
            val newlyManaged = requestedNative - existingNative
            val managedByDsm = stillManaged + newlyManaged
            dpm.setDelegatedScopes(admin, packageName, (externallyManaged + requestedNative).toList())
            prefs.edit()
                .putStringSet(nativeScopesKey(packageName), managedByDsm)
                .putStringSet(packageName, customScopes)
                .apply()
        } else {
            if (requestedNative.isNotEmpty()) throw UnsupportedOperationException("Native delegated scopes require Android 8.0 or later.")
            prefs.edit().putStringSet(nativeScopesKey(packageName), emptySet())
                .putStringSet(packageName, customScopes).apply()
        }
    }

    fun isScopeSupported(scope: String, owner: DsmOwnerState = ownerState()): Boolean {
        val definition = dsmScopes.firstOrNull { it.id == scope } ?: return false
        if (VERSION.SDK_INT < definition.minApi || !owner.isOwner) return false
        return when (definition.ownerRequirement) {
            DsmOwnerRequirement.AnyOwner -> true
            DsmOwnerRequirement.DeviceOwnerOrOrgOwnedProfile -> owner.isDeviceOwner || owner.isOrgOwnedProfile
            DsmOwnerRequirement.NetworkLoggingOwner -> owner.isDeviceOwner || (owner.isProfileOwner && VERSION.SDK_INT >= 31)
        }
    }

    fun scopeUnavailableReason(scope: String, owner: DsmOwnerState = ownerState()): String? {
        val definition = dsmScopes.firstOrNull { it.id == scope } ?: return "This scope is not supported by OwnDroid."
        if (!owner.isOwner) return "OwnDroid is not the active Device Owner or Profile Owner in this user."
        if (VERSION.SDK_INT < definition.minApi) return "Requires Android API ${definition.minApi} or later."
        if (definition.ownerRequirement == DsmOwnerRequirement.DeviceOwnerOrOrgOwnedProfile && !owner.isDeviceOwner && !owner.isOrgOwnedProfile) {
            return "Requires Device Owner or an organization-owned managed-profile owner."
        }
        if (definition.ownerRequirement == DsmOwnerRequirement.NetworkLoggingOwner && owner.isProfileOwner && VERSION.SDK_INT < 31) {
            return "A Profile Owner requires Android 12 or later for network logging."
        }
        return null
    }

    fun removeClient(packageName: String) {
        prefs.edit().remove(packageName).remove(nativeScopesKey(packageName)).apply()
    }

    private fun queryReceivers(intent: Intent): List<ResolveInfo> =
        if (VERSION.SDK_INT >= 33) pm.queryBroadcastReceivers(intent, PackageManager.ResolveInfoFlags.of(PackageManager.GET_META_DATA.toLong()))
        else {
            @Suppress("DEPRECATION")
            pm.queryBroadcastReceivers(intent, PackageManager.GET_META_DATA)
        }

    private fun readRequiredScopes(info: ResolveInfo): List<String> {
        val parser = info.activityInfo.loadXmlMetaData(pm, DSM_METADATA)
            ?: throw IllegalArgumentException("Missing $DSM_METADATA metadata.")
        try {
            val result = linkedSetOf<String>()
            var inPolicies = false
            var policiesDepth = -1
            var rootVerified = false
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG) {
                    if (!rootVerified) {
                        if (parser.name != "device-delegation") throw IllegalArgumentException("Invalid DSM metadata root element.")
                        rootVerified = true
                    } else if (parser.name == "uses-policies") {
                        inPolicies = true
                        policiesDepth = parser.depth
                    } else if (inPolicies && parser.depth > policiesDepth) {
                        if (dsmScopes.any { it.id == parser.name }) result += parser.name
                    }
                } else if (event == XmlPullParser.END_TAG && inPolicies && parser.name == "uses-policies" && parser.depth == policiesDepth) {
                    inPolicies = false
                }
                event = parser.next()
            }
            return result.toList()
        } finally {
            parser.close()
        }
    }
}

data class DsmGrantsState(
    val owner: DsmOwnerState = DsmOwnerState(), val clients: List<DsmClient> = emptyList(),
    val loading: Boolean = false, val error: String? = null
)

class DsmGrantsViewModel(application: MyApplication) : ViewModel() {
    private val repository = DsmGrantsRepository(application)
    val state = MutableStateFlow(DsmGrantsState())

    fun refresh() {
        viewModelScope.launch {
            state.value = state.value.copy(loading = true, error = null)
            try {
                state.value = withContext(Dispatchers.IO) {
                    val owner = repository.ownerState()
                    if (owner.isOwner) DsmGrantsState(owner, repository.getClients()) else DsmGrantsState(owner, emptyList())
                }
            } catch (e: Exception) {
                state.value = state.value.copy(loading = false, error = e.localizedMessage ?: e.javaClass.simpleName)
            }
        }
    }

    fun isScopeSupported(scope: String) = repository.isScopeSupported(scope, state.value.owner)
    fun scopeUnavailableReason(scope: String) = repository.scopeUnavailableReason(scope, state.value.owner)

    fun setScopes(packageName: String, scopes: Collection<String>, onComplete: (String?) -> Unit) {
        viewModelScope.launch {
            val error = withContext(Dispatchers.IO) {
                try { repository.setGrantedScopes(packageName, scopes); null }
                catch (e: Exception) { e.localizedMessage ?: e.javaClass.simpleName }
            }
            if (error == null) refresh()
            onComplete(error)
        }
    }
}

@Composable
fun DsmGrantsScreen(vm: DsmGrantsViewModel, onNavigateUp: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    var selectedPackage by rememberSaveable { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val selectedClient = state.clients.firstOrNull { it.app.name == selectedPackage }
    LaunchedEffect(Unit) { vm.refresh() }

    if (selectedClient == null) {
        MyLazyScaffold(
            R.string.dsm_grants, onNavigateUp,
            actions = {
                IconButton(onClick = { showInfo = true }) { Icon(Icons.Default.Info, stringResource(R.string.dsm_grants_info)) }
                IconButton(vm::refresh) { Icon(Icons.Default.Refresh, null) }
            }
        ) {
            item {
                Column(Modifier.padding(HorizontalPadding, 12.dp)) {
                    Text(stringResource(R.string.dsm_grants_intro), style = typography.bodyLarge)
                    Text(stringResource(R.string.dsm_grants_user_scope), Modifier.padding(top = 8.dp),
                        style = typography.bodyMedium, color = colorScheme.onSurfaceVariant)
                }
                HorizontalDivider()
            }
            if (!state.owner.isOwner) {
                item { Text(stringResource(R.string.dsm_grants_not_owner), Modifier.padding(HorizontalPadding, 20.dp), color = colorScheme.error) }
            } else {
                item {
                    Text(stringResource(if (state.owner.isDeviceOwner) R.string.device_owner else R.string.profile_owner) +
                            " • Android user " + state.owner.userId,
                        Modifier.padding(horizontal = HorizontalPadding, vertical = 12.dp), style = typography.titleSmall)
                }
                items(state.clients, key = { it.app.name }) { client ->
                    Row(Modifier.fillMaxWidth().clickable { selectedPackage = client.app.name }
                        .padding(horizontal = HorizontalPadding, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Image(rememberDrawablePainter(client.app.icon), null, Modifier.padding(end = 14.dp).size(44.dp))
                        Column(Modifier.weight(1F)) {
                            Text(client.app.label, style = typography.titleMedium)
                            Text(client.app.name, style = typography.bodySmall, color = colorScheme.onSurfaceVariant)
                            Text(stringResource(R.string.dsm_grants_count,
                                client.grantedScopes.count { it in client.requiredScopes }, client.requiredScopes.size),
                                style = typography.bodySmall, color = colorScheme.primary)
                        }
                        Icon(Icons.AutoMirrored.Default.KeyboardArrowRight, null, tint = colorScheme.onSurfaceVariant)
                    }
                    HorizontalDivider(Modifier.alpha(0.45F))
                }
                if (state.clients.isEmpty() && !state.loading) {
                    item { Text(stringResource(R.string.dsm_grants_no_clients), Modifier.padding(HorizontalPadding, 24.dp), color = colorScheme.onSurfaceVariant) }
                }
                item {
                    Column(Modifier.padding(HorizontalPadding, 14.dp)) {
                        Text(stringResource(R.string.dsm_grants_appops_note), style = typography.bodyMedium)
                        Text(stringResource(R.string.dsm_grants_log_note), Modifier.padding(top = 8.dp),
                            style = typography.bodySmall, color = colorScheme.onSurfaceVariant)
                        Text(stringResource(R.string.dsm_grants_shared_native_note), Modifier.padding(top = 8.dp),
                            style = typography.bodySmall, color = colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (state.loading) item { Text(stringResource(R.string.loading), Modifier.padding(HorizontalPadding, 12.dp)) }
        }
    } else {
        val client = selectedClient
        val selectedScopes = remember(client.app.name) { mutableStateListOf(*client.grantedScopes.toTypedArray()) }
        LaunchedEffect(client.app.name, client.grantedScopes) {
            selectedScopes.clear()
            selectedScopes.addAll(client.grantedScopes)
        }
        MyLazyScaffold(R.string.dsm_client_access, { selectedPackage = null }) {
            item {
                Row(Modifier.fillMaxWidth().padding(HorizontalPadding, 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Image(rememberDrawablePainter(client.app.icon), null, Modifier.padding(end = 14.dp).size(48.dp))
                    Column {
                        Text(client.app.label, style = typography.titleMedium)
                        Text(client.app.name, style = typography.bodySmall, color = colorScheme.onSurfaceVariant)
                    }
                }
                Text(stringResource(R.string.dsm_requested_scopes), Modifier.padding(horizontal = HorizontalPadding, vertical = 8.dp),
                    style = typography.titleSmall)
            }
            items(client.requiredScopes, key = { it }) { scopeId ->
                val definition = dsmScopes.firstOrNull { it.id == scopeId }
                val granted = scopeId in selectedScopes
                val supported = vm.isScopeSupported(scopeId)
                val protectedByOtherFeature = scopeId in client.protectedNativeScopes
                val canChange = !protectedByOtherFeature && (supported || granted)
                Row(Modifier.fillMaxWidth().clickable(enabled = canChange) {
                    if (granted) selectedScopes.remove(scopeId) else selectedScopes.add(scopeId)
                }.padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(granted, {
                        if (it) { if (scopeId !in selectedScopes) selectedScopes.add(scopeId) }
                        else selectedScopes.remove(scopeId)
                    }, enabled = canChange)
                    Column(Modifier.weight(1F).padding(start = 4.dp)) {
                        Text(definition?.title ?: scopeId, style = typography.bodyLarge)
                        Text(scopeId, style = typography.bodySmall, color = colorScheme.onSurfaceVariant)
                        if (definition != null) Text(definition.description, style = typography.bodySmall, color = colorScheme.onSurfaceVariant)
                        if (protectedByOtherFeature) Text(
                            stringResource(R.string.dsm_scope_from_other),
                            style = typography.bodySmall, color = colorScheme.onSurfaceVariant
                        )
                        else if (!supported) Text(
                            vm.scopeUnavailableReason(scopeId) ?: stringResource(R.string.unsupported),
                            style = typography.bodySmall, color = colorScheme.error
                        )
                    }
                }
            }
            item {
                Column(Modifier.padding(horizontal = HorizontalPadding, vertical = 14.dp)) {
                    Button({ vm.setScopes(client.app.name, selectedScopes.toList()) {
                        if (it == null) selectedPackage = null else error = it
                    } }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.save)) }
                    TextButton({ vm.setScopes(client.app.name, emptyList()) {
                        if (it == null) selectedPackage = null else error = it
                    } }, Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.dsm_revoke_all), color = colorScheme.error)
                    }
                }
            }
        }
    }
    if (showInfo && selectedClient == null) DsmFeaturesInfoSheet { showInfo = false }
    if (state.error != null) ErrorDialog(state.error) { vm.refresh() }
    if (error != null) AlertDialog(
        onDismissRequest = { error = null },
        title = { Text(stringResource(R.string.error)) },
        text = { Text(error!!) },
        confirmButton = { TextButton({ error = null }) { Text(stringResource(R.string.ok)) } }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DsmFeaturesInfoSheet(onDismissRequest: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismissRequest) {
        Column(
            Modifier.fillMaxWidth().heightIn(max = 560.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp)
        ) {
            Text(stringResource(R.string.dsm_grants_info_title), style = typography.titleLarge)
            Text(
                stringResource(R.string.dsm_grants_info_description),
                Modifier.padding(top = 4.dp),
                style = typography.bodySmall,
                color = colorScheme.onSurfaceVariant
            )
            Text(
                stringResource(R.string.dsm_grants_native_features),
                Modifier.padding(top = 20.dp, bottom = 4.dp),
                style = typography.titleMedium
            )
            dsmScopes.filterNot { it.id.startsWith("dsm-") }.forEach { DsmFeatureInfoRow(it) }
            Text(
                stringResource(R.string.dsm_grants_custom_features),
                Modifier.padding(top = 16.dp, bottom = 4.dp),
                style = typography.titleMedium
            )
            dsmScopes.filter { it.id.startsWith("dsm-") }.forEach { DsmFeatureInfoRow(it) }
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun DsmFeatureInfoRow(scope: DsmScope) {
    Column(Modifier.fillMaxWidth().padding(vertical = 9.dp)) {
        Text(scope.title, style = typography.titleSmall)
        Text(
            scope.description,
            Modifier.padding(top = 3.dp),
            style = typography.bodySmall,
            color = colorScheme.onSurfaceVariant
        )
    }
    HorizontalDivider(Modifier.alpha(0.35F))
}

class DsmGrantsActivity : FragmentActivity() {
    private val vm by viewModels<DsmGrantsViewModel> {
        viewModelFactory { DsmGrantsViewModel(application as MyApplication) }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val myApp = application as MyApplication
        setContent {
            val theme by myApp.container.themeState.collectAsStateWithLifecycle()
            OwnDroidTheme(theme) { DsmGrantsScreen(vm, ::finish) }
        }
    }
}

class DsmAuthorizationActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(RESULT_CANCELED)
        val packageName = intent.getStringExtra(Intent.EXTRA_PACKAGE_NAME)
        val requested = intent.getStringArrayExtra(DSM_APP_AUTH_PERMISSIONS)?.toList().orEmpty()
        val caller = getCallingPackage()
        val app = application as MyApplication
        if (packageName.isNullOrBlank() || caller != packageName) {
            finish()
            return
        }
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    val repository = DsmGrantsRepository(app)
                    repository.findClient(packageName) to repository
                } catch (_: Exception) { null }
            }
            if (result == null) {
                finish()
                return@launch
            }
            val (client, repository) = result
            setContent {
                val theme by app.container.themeState.collectAsStateWithLifecycle()
                OwnDroidTheme(theme) {
                    DsmAuthorizationScreen(client, requested, repository, onConfirm = { selected ->
                        lifecycleScope.launch {
                            val succeeded = withContext(Dispatchers.IO) {
                                runCatching {
                                    repository.setGrantedScopes(packageName, selected)
                                    requested.all { it in repository.getGrantedScopes(packageName) }
                                }.getOrDefault(false)
                            }
                            setResult(if (succeeded) RESULT_OK else RESULT_CANCELED)
                            finish()
                        }
                    }, onCancel = { finish() })
                }
            }
        }
    }
}

@Composable
private fun DsmAuthorizationScreen(
    client: DsmClient, requested: List<String>, repository: DsmGrantsRepository,
    onConfirm: (Set<String>) -> Unit, onCancel: () -> Unit
) {
    val selected = remember(client.app.name, client.grantedScopes) { mutableStateListOf(*client.grantedScopes.toTypedArray()) }
    val scopes = client.requiredScopes.filter { requested.isEmpty() || it in requested }
    MyLazyScaffold(R.string.dsm_authorize_title, onCancel) {
        item {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Image(rememberDrawablePainter(client.app.icon), null, Modifier.padding(end = 12.dp).size(48.dp))
                Column {
                    Text(client.app.label, style = typography.titleMedium)
                    Text(client.app.name, style = typography.bodySmall, color = colorScheme.onSurfaceVariant)
                }
            }
            Text(stringResource(R.string.dsm_authorize_explanation), Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                style = typography.bodyMedium)
        }
        items(scopes) { scopeId ->
            val definition = dsmScopes.firstOrNull { it.id == scopeId }
            val protectedByOtherFeature = scopeId in client.protectedNativeScopes
            val enabled = repository.isScopeSupported(scopeId) && !protectedByOtherFeature
            val checked = scopeId in selected
            Row(Modifier.fillMaxWidth().clickable(enabled = enabled || (checked && !protectedByOtherFeature)) {
                if (checked) selected.remove(scopeId) else selected.add(scopeId)
            }.padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked, {
                    if (it) { if (scopeId !in selected) selected.add(scopeId) }
                    else selected.remove(scopeId)
                }, enabled = enabled || (checked && !protectedByOtherFeature))
                Column(Modifier.weight(1F).padding(start = 4.dp)) {
                    Text(definition?.title ?: scopeId)
                    Text(scopeId, style = typography.bodySmall, color = colorScheme.onSurfaceVariant)
                    if (definition != null) Text(definition.description, style = typography.bodySmall, color = colorScheme.onSurfaceVariant)
                    if (protectedByOtherFeature) Text(
                        stringResource(R.string.dsm_scope_from_other),
                        style = typography.bodySmall, color = colorScheme.onSurfaceVariant
                    ) else if (!enabled) Text(repository.scopeUnavailableReason(scopeId) ?: stringResource(R.string.unsupported),
                        style = typography.bodySmall, color = colorScheme.error)
                }
            }
        }
        item {
            Column(Modifier.padding(16.dp)) {
                Button({ onConfirm(selected.toSet()) }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.allow)) }
                TextButton(onCancel, Modifier.fillMaxWidth()) { Text(stringResource(R.string.cancel)) }
            }
        }
    }
}

class DsmCenterProvider : ContentProvider() {
    override fun onCreate() = true
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        if (method == DSM_METHOD_GET_SDK_VERSION) {
            return Bundle().apply { putInt(DSM_EXTRA_SDK_VERSION, DSM_SDK_VERSION) }
        }
        val ctx = context ?: return errorBundle(IllegalStateException("Provider context is unavailable."))
        val caller = getCallingPackage() ?: return errorBundle(SecurityException("DSM caller package could not be identified."))
        val callerUid = Binder.getCallingUid()
        if (dsmUserId(callerUid) != dsmUserId(Process.myUid()) ||
            ctx.packageManager.getPackagesForUid(callerUid)?.contains(caller) != true
        ) {
            return errorBundle(SecurityException("DSM caller identity does not match its UID."))
        }
        val identity = Binder.clearCallingIdentity()
        return try {
            val repository = DsmGrantsRepository(ctx)
            repository.requireOwner()
            when (method) {
                DSM_METHOD_GET_SELF_SCOPES -> Bundle().apply {
                    val declared = repository.getRequiredScopes(caller).toSet()
                    putStringArrayList(
                        DSM_EXTRA_SCOPES,
                        ArrayList(repository.getGrantedScopes(caller).filter { it in declared })
                    )
                }
                DSM_METHOD_SET_APP_OPS -> {
                    requireScope(repository, caller, DSM_SCOPE_SET_APP_OPS)
                    val data = extras ?: throw IllegalArgumentException("Missing AppOps arguments.")
                    val op = data.getInt(DSM_EXTRA_APP_OP_CODE, -1)
                    val uid = data.getInt(Intent.EXTRA_UID, -1)
                    val mode = data.getInt(DSM_EXTRA_APP_OP_MODE, -1)
                    val packageName = data.getString(Intent.EXTRA_PACKAGE_NAME)
                    validateAppOpTarget(ctx, uid, packageName)
                    DsmAppOps.setMode(ctx, op, uid, packageName, mode)
                    Bundle()
                }
                DSM_METHOD_RESET_APP_OPS -> {
                    requireScope(repository, caller, DSM_SCOPE_SET_APP_OPS)
                    val data = extras ?: throw IllegalArgumentException("Missing AppOps reset arguments.")
                    val userId = data.getInt(DSM_EXTRA_USER_ID, -1)
                    val packageName = data.getString(Intent.EXTRA_PACKAGE_NAME)
                        ?: throw IllegalArgumentException("Missing target package name.")
                    validateResetTarget(ctx, userId, packageName)
                    DsmAppOps.resetAllModes(userId, packageName)
                    Bundle()
                }
                DSM_METHOD_INSTALL_APP -> {
                    requireScope(repository, caller, DSM_SCOPE_INSTALL_UNINSTALL)
                    DsmPackageInstaller.install(ctx, extras ?: throw IllegalArgumentException("Missing install arguments."))
                    Bundle()
                }
                DSM_METHOD_UNINSTALL_APP -> {
                    requireScope(repository, caller, DSM_SCOPE_INSTALL_UNINSTALL)
                    val packageName = extras?.getString(Intent.EXTRA_PACKAGE_NAME)
                        ?: throw IllegalArgumentException("Missing target package name.")
                    validateResetTarget(ctx, dsmUserId(Process.myUid()), packageName)
                    DsmPackageInstaller.uninstall(ctx, packageName)
                    Bundle()
                }
                else -> throw IllegalArgumentException("Unsupported DSM method: $method")
            }
        } catch (e: Exception) {
            errorBundle(e)
        } finally {
            Binder.restoreCallingIdentity(identity)
        }
    }

    private fun requireScope(repository: DsmGrantsRepository, packageName: String, scope: String) {
        if (scope !in repository.getRequiredScopes(packageName)) {
            throw SecurityException("Package $packageName no longer declares $scope.")
        }
        if (scope !in repository.getGrantedScopes(packageName)) {
            throw SecurityException("Package $packageName has not been granted $scope.")
        }
    }

    private fun validateAppOpTarget(ctx: Context, uid: Int, packageName: String?) {
        if (uid < 0 || dsmUserId(uid) != dsmUserId(Process.myUid())) {
            throw SecurityException("DSM cannot change AppOps for another Android user.")
        }
        if (packageName != null) {
            if (ctx.packageManager.getApplicationInfo(packageName, 0).uid != uid) throw SecurityException("Target package and UID do not match.")
        } else if (ctx.packageManager.getPackagesForUid(uid).isNullOrEmpty()) {
            throw IllegalArgumentException("Target UID is not installed in this Android user.")
        }
    }

    private fun validateResetTarget(ctx: Context, userId: Int, packageName: String) {
        val currentUser = dsmUserId(Process.myUid())
        if (userId != currentUser) throw SecurityException("DSM cannot reset AppOps for another Android user.")
        val target = ctx.packageManager.getApplicationInfo(packageName, 0)
        if (dsmUserId(target.uid) != currentUser) throw SecurityException("Target package is not installed in this Android user.")
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    private fun errorBundle(exception: Exception) = Bundle().apply { putSerializable(Intent.ACTION_APP_ERROR, exception) }
}

private object DsmAppOps {
    fun setMode(context: Context, op: Int, uid: Int, packageName: String?, mode: Int) {
        if (VERSION.SDK_INT < 28) throw UnsupportedOperationException("Setting AppOps through DSM requires Android 9 or later.")
        if (op !in 0..1000) throw IllegalArgumentException("Invalid AppOps operation code: $op")
        if (mode !in 0..5) throw IllegalArgumentException("Invalid AppOps mode: $mode")
        val manager = context.getSystemService(Context.APP_OPS_SERVICE)
        try {
            val methodName = if (packageName == null) "setUidMode" else "setMode"
            val params = if (packageName == null) {
                arrayOf(Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!)
            } else {
                arrayOf(Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!, String::class.java, Int::class.javaPrimitiveType!!)
            }
            val args: Array<Any> = if (packageName == null) {
                arrayOf<Any>(op, uid, mode)
            } else {
                arrayOf<Any>(op, uid, packageName, mode)
            }
            AppOpsManager::class.java.getDeclaredMethod(methodName, *params).apply { isAccessible = true }.invoke(manager, *args)
        } catch (e: InvocationTargetException) {
            throw (e.targetException as? Exception ?: RuntimeException(e.targetException))
        } catch (e: Exception) {
            throw IllegalStateException("The system AppOps setter is unavailable on this Android build.", e)
        }
    }

    fun resetAllModes(userId: Int, packageName: String) {
        try {
            val binder = Class.forName("android.os.ServiceManager").getDeclaredMethod("getService", String::class.java)
                .apply { isAccessible = true }.invoke(null, Context.APP_OPS_SERVICE) as? IBinder
                ?: throw IllegalStateException("AppOps system service is unavailable.")
            val stub = Class.forName("com.android.internal.app.IAppOpsService\$Stub")
            val service = stub.getDeclaredMethod("asInterface", IBinder::class.java).apply { isAccessible = true }.invoke(null, binder)
                ?: throw IllegalStateException("Unable to connect to AppOps system service.")
            val iface = Class.forName("com.android.internal.app.IAppOpsService")
            iface.getDeclaredMethod("resetAllModes", Int::class.javaPrimitiveType, String::class.java)
                .apply { isAccessible = true }.invoke(service, userId, packageName)
        } catch (e: InvocationTargetException) {
            throw (e.targetException as? Exception ?: RuntimeException(e.targetException))
        } catch (e: Exception) {
            throw IllegalStateException("The system AppOps reset API is unavailable on this Android build.", e)
        }
    }
}

private object DsmPackageInstaller {
    fun install(context: Context, extras: Bundle) {
        if (VERSION.SDK_INT < 23) throw UnsupportedOperationException("DSM package installation requires Android 6.0 or later.")
        val uri = if (VERSION.SDK_INT >= 33) extras.getParcelable(Intent.EXTRA_ORIGINATING_URI, Uri::class.java) else {
            @Suppress("DEPRECATION")
            extras.getParcelable(Intent.EXTRA_ORIGINATING_URI) as? Uri
        } ?: throw IllegalArgumentException("Missing APK content URI.")
        val packageName = extras.getString(Intent.EXTRA_PACKAGE_NAME)
        val input = context.contentResolver.openInputStream(uri) ?: throw IOException("Unable to open the APK content URI.")
        input.use { apk ->
            awaitResult(context) { sender ->
                val installer = context.packageManager.packageInstaller
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                if (!packageName.isNullOrBlank()) params.setAppPackageName(packageName)
                val id = installer.createSession(params)
                val session = installer.openSession(id)
                try {
                    session.openWrite("dsm-install", 0, -1).use { output ->
                        apk.copyTo(output)
                        session.fsync(output)
                    }
                    session.commit(sender)
                } finally { session.close() }
            }
        }
    }

    fun uninstall(context: Context, packageName: String) {
        if (VERSION.SDK_INT < 23) throw UnsupportedOperationException("DSM package uninstallation requires Android 6.0 or later.")
        awaitResult(context) { context.packageManager.packageInstaller.uninstall(packageName, it) }
    }

    private fun awaitResult(context: Context, operation: (IntentSender) -> Unit) {
        val action = context.packageName + ".DSM_PACKAGE_RESULT." + UUID.randomUUID()
        val latch = CountDownLatch(1)
        val failure = AtomicReference<String?>(null)
        var registered = false
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                    PackageInstaller.STATUS_PENDING_USER_ACTION -> try {
                        val confirmation = if (VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java) else {
                            @Suppress("DEPRECATION")
                            intent.getParcelableExtra(Intent.EXTRA_INTENT) as? Intent
                        }
                        if (confirmation == null) throw IllegalStateException("The installer did not provide a confirmation screen.")
                        confirmation.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        ctx.startActivity(confirmation)
                    } catch (e: Exception) {
                        failure.set(e.localizedMessage ?: "Unable to open installer confirmation.")
                        latch.countDown()
                    }
                    PackageInstaller.STATUS_SUCCESS -> latch.countDown()
                    else -> {
                        failure.set(intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "Package operation failed.")
                        latch.countDown()
                    }
                }
            }
        }
        try {
            ContextCompat.registerReceiver(context, receiver, IntentFilter(action), null, null, ContextCompat.RECEIVER_NOT_EXPORTED)
            registered = true
            var flags = PendingIntent.FLAG_CANCEL_CURRENT
            if (VERSION.SDK_INT >= 31) flags = flags or PendingIntent.FLAG_MUTABLE
            if (VERSION.SDK_INT >= 34) flags = flags or PendingIntent.FLAG_ALLOW_UNSAFE_IMPLICIT_INTENT
            val pending = PendingIntent.getBroadcast(context, action.hashCode(), Intent(action).setPackage(context.packageName), flags)
            operation(pending.intentSender)
            if (!latch.await(5, TimeUnit.MINUTES)) throw IOException("Timed out waiting for package installer result.")
            failure.get()?.let { throw IOException(it) }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IOException("Interrupted while waiting for package installer.", e)
        } finally {
            if (registered) try { context.unregisterReceiver(receiver) } catch (_: Exception) { }
        }
    }
}

class DsmPackageRemovedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_PACKAGE_REMOVED && intent.action != Intent.ACTION_PACKAGE_FULLY_REMOVED) return
        if (intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) return
        val packageName = intent.data?.schemeSpecificPart ?: return
        context.getSharedPreferences("dsm-delegations", Context.MODE_PRIVATE).edit()
            .remove(packageName).remove("native:$packageName").apply()
    }
}
