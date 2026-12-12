package com.bintianqi.owndroid.feature.applications

import android.app.admin.DevicePolicyManager
import android.app.admin.PackagePolicy
import android.content.ComponentName
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bintianqi.owndroid.MyApplication
import com.bintianqi.owndroid.PrivilegeHelper
import com.bintianqi.owndroid.feature.settings.SettingsRepository
import com.bintianqi.owndroid.utils.AppInfo
import com.bintianqi.owndroid.utils.PrivilegeStatus
import com.bintianqi.owndroid.utils.ToastChannel
import com.bintianqi.owndroid.utils.getAppInfo
import com.bintianqi.owndroid.utils.getInstalledAppsFlags
import com.bintianqi.owndroid.utils.plusOrMinus
import com.bintianqi.owndroid.utils.uninstallPackage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private val userControlPolicyLock = Any()



class AppFeaturesViewModel(
    val application: MyApplication, val ph: PrivilegeHelper,
    val privilegeState: StateFlow<PrivilegeStatus>,
    val toastChannel: ToastChannel, val settingsRepo: SettingsRepository
) : ViewModel() {

    private val policyStatePrefs by lazy {
        application.getSharedPreferences("application_policy_state", android.content.Context.MODE_PRIVATE)
    }

    private fun ucdPolicyKey(dar: ComponentName) =
        "user_control_disabled:" + dar.flattenToString()

    /**
     * Android 14+ returns the resolved union of every admin's UCD policy. Keep this DPC's
     * contribution locally so future changes never copy another admin's packages into our policy.
     * On first use, the currently resolved list is the only migration baseline available.
     */
    private fun getOwnedUcdPackages(dpm: DevicePolicyManager, dar: ComponentName): List<String> {
        val key = ucdPolicyKey(dar)
        val stored = policyStatePrefs.getStringSet(key, null)
        if (stored != null) {
            val owned = stored.toList()
            val effective = dpm.getUserControlDisabledPackages(dar).toSet()
            if (owned.any { it !in effective }) {
                // Recover our policy if the process was stopped during a temporary removal.
                dpm.setUserControlDisabledPackages(dar, owned)
            }
            return owned
        }
        val initial = dpm.getUserControlDisabledPackages(dar).distinct()
        policyStatePrefs.edit().putStringSet(key, initial.toSet()).commit()
        return initial
    }

    private fun saveOwnedUcdPackages(dar: ComponentName, packages: Collection<String>) {
        policyStatePrefs.edit()
            .putStringSet(ucdPolicyKey(dar), packages.toSet())
            .commit()
    }

    private fun <T> withUserControlTemporarilyRemoved(
        dpm: DevicePolicyManager, dar: ComponentName,
        packages: Collection<String>, action: () -> T
    ): T = synchronized(userControlPolicyLock) {
        if (Build.VERSION.SDK_INT < 30 || packages.isEmpty()) return@synchronized action()
        val targets = packages.toSet()
        val original = getOwnedUcdPackages(dpm, dar)
        val removed = original.filter { it in targets }
        if (removed.isEmpty()) return@synchronized action()
        val temporary = original.filterNot { it in targets }
        try {
            dpm.setUserControlDisabledPackages(dar, temporary)

            // The effective policy can still contain a target when another admin protects it.
            val stillProtected = dpm.getUserControlDisabledPackages(dar).toSet()
                .intersect(removed.toSet())
            check(stillProtected.isEmpty()) {
                "User control is still disabled by another active policy: $stillProtected"
            }
            action()
        } finally {
            dpm.setUserControlDisabledPackages(dar, original)
            saveOwnedUcdPackages(dar, original)
            val restored = dpm.getUserControlDisabledPackages(dar).toSet()
            check(removed.all { it in restored }) {
                "Could not restore user-control policy for: " +
                        removed.filterNot { it in restored }
            }
        }
    }


    val pm = application.packageManager!!

    val suspendedPackages = MutableStateFlow(emptyList<String>())

    @RequiresApi(24)
    fun getSuspendedPackages() {
        viewModelScope.launch(Dispatchers.IO) {
            ph.safeDpmCall {
                val packages = pm.getInstalledApplications(getInstalledAppsFlags).filter {
                    dpm.isPackageSuspended(dar, it.packageName)
                }
                suspendedPackages.value = packages.map { it.packageName }
            }
        }
    }

    @RequiresApi(24)
    fun setPackageSuspended(packages: List<String>, status: Boolean) = ph.safeDpmCall {
        val names = packages.distinct()
        if (names.isEmpty()) return@safeDpmCall
        val hiddenBefore = names.filter { name ->
            try {
                dpm.isApplicationHidden(dar, name)
            } catch (e: Exception) {
                e.printStackTrace()
                false
            }
        }
        try {
            withUserControlTemporarilyRemoved(dpm, dar, names) {
                try {
                    hiddenBefore.forEach { name ->
                        dpm.setApplicationHidden(dar, name, false)
                    }
                    dpm.setPackagesSuspended(dar, names.toTypedArray(), status)
                } finally {
                    // Suspension must be independent of the package's original hidden state.
                    hiddenBefore.forEach { name ->
                        try {
                            dpm.setApplicationHidden(dar, name, true)
                        } catch (e: Exception) {
                            e.printStackTrace()
                        }
                    }
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }

        val actual = mutableMapOf<String, Boolean>()
        names.forEach { name ->
            try {
                actual[name] = dpm.isPackageSuspended(dar, name)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
        val actualHidden = mutableMapOf<String, Boolean>()
        hiddenBefore.forEach { name ->
            try {
                actualHidden[name] = dpm.isApplicationHidden(dar, name)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
        if (actualHidden.isNotEmpty()) {
            hiddenPackages.update { current ->
                val updated = current.toMutableSet()
                actualHidden.forEach { (name, hidden) ->
                    if (hidden) updated.add(name) else updated.remove(name)
                }
                updated.toList()
            }
        }
        if (actual.isNotEmpty() || actualHidden.isNotEmpty()) {
            suspendedPackages.update { current ->
                val updated = current.toMutableSet()
                actual.forEach { (name, suspended) ->
                    if (suspended) updated.add(name) else updated.remove(name)
                }
                updated.toList()
            }
            updateAllPackageEntries(names) { entry ->
                val suspended = actual[entry.info.name] ?: entry.suspended
                val hidden = actualHidden[entry.info.name] ?: entry.hidden
                AppChooserEntry(
                    entry.info, entry.hasMc, entry.mcModified, suspended, hidden, entry.ub,
                    entry.ucd, entry.mdd, entry.internet, entry.installTime, entry.updateTime
                )
            }
        }
        toastChannel.sendStatus(
            actual.size == names.size && actual.values.all { it == status } &&
                    hiddenBefore.all { actualHidden[it] == true }
        )
    }

    val hiddenPackages = MutableStateFlow(emptyList<String>())
    fun getHiddenPackages() {
        viewModelScope.launch(Dispatchers.IO) {
            ph.safeDpmCall {
                hiddenPackages.value = pm.getInstalledApplications(getInstalledAppsFlags).filter {
                    dpm.isApplicationHidden(dar, it.packageName)
                }.map { it.packageName }
            }
        }
    }

    fun setPackageHidden(packages: List<String>, status: Boolean) = ph.safeDpmCall {
        val names = packages.distinct()
        if (names.isEmpty()) return@safeDpmCall
        try {
            withUserControlTemporarilyRemoved(dpm, dar, names) {
                names.forEach { name ->
                    try {
                        // Reset first when hiding: some Android builds reject a hide request for
                        // a package that was already hidden while user control was disabled.
                        if (status) dpm.setApplicationHidden(dar, name, false)
                        dpm.setApplicationHidden(dar, name, status)
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }

        val actual = mutableMapOf<String, Boolean>()
        names.forEach { name ->
            try {
                actual[name] = dpm.isApplicationHidden(dar, name)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
        if (actual.isNotEmpty()) {
            hiddenPackages.update { current ->
                val updated = current.toMutableSet()
                actual.forEach { (name, hidden) ->
                    if (hidden) updated.add(name) else updated.remove(name)
                }
                updated.toList()
            }
            updateAllPackageEntries(names) { entry ->
                val value = actual[entry.info.name] ?: entry.hidden
                AppChooserEntry(
                    entry.info, entry.hasMc, entry.mcModified, entry.suspended, value, entry.ub,
                    entry.ucd, entry.mdd, entry.internet, entry.installTime, entry.updateTime
                )
            }
        }
        toastChannel.sendStatus(actual.size == names.size && actual.values.all { it == status })
    }

    // Uninstall blocked packages
    val ubPackages = MutableStateFlow(emptyList<String>())
    fun getUbPackages() {
        viewModelScope.launch(Dispatchers.IO) {
            ph.safeDpmCall {
                ubPackages.value = pm.getInstalledApplications(getInstalledAppsFlags).filter {
                    dpm.isUninstallBlocked(dar, it.packageName)
                }.map { it.packageName }
            }
        }
    }

    fun setPackageUb(packages: List<String>, status: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            ph.safeDpmCall {
                val names = packages.distinct()
                val actual = mutableMapOf<String, Boolean>()
                names.forEach { name ->
                    try {
                        dpm.setUninstallBlocked(dar, name, status)
                        actual[name] = dpm.isUninstallBlocked(dar, name)
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                }
                if (actual.isNotEmpty()) {
                    ubPackages.update { current ->
                        val updated = current.toMutableSet()
                        actual.forEach { (name, blocked) ->
                            if (blocked) updated.add(name) else updated.remove(name)
                        }
                        updated.toList()
                    }
                    updateAllPackageEntries(names) { entry ->
                        val value = actual[entry.info.name] ?: entry.ub
                        AppChooserEntry(
                            entry.info, entry.hasMc, entry.mcModified, entry.suspended,
                            entry.hidden, value, entry.ucd, entry.mdd, entry.internet,
                            entry.installTime, entry.updateTime
                        )
                    }
                }
                toastChannel.sendStatus(
                    actual.size == names.size && actual.values.all { it == status }
                )
            }
        }
    }

    // User control disabled packages
    val ucdPackages = MutableStateFlow(emptyList<String>())

    @RequiresApi(30)
    fun getUcdPackages() = synchronized(userControlPolicyLock) {
        ph.safeDpmCall {
            getOwnedUcdPackages(dpm, dar)
            ucdPackages.value = dpm.getUserControlDisabledPackages(dar).distinct()
        }
    }

    @RequiresApi(30)
    fun setPackageUcd(packages: List<String>, status: Boolean) =
        synchronized(userControlPolicyLock) {
            ph.safeDpmCall {
                val names = packages.distinct()
                if (names.isEmpty()) return@safeDpmCall
                val owned = getOwnedUcdPackages(dpm, dar)
                val desired = owned.plusOrMinus(status, names).distinct()
                saveOwnedUcdPackages(dar, desired)
                try {
                    dpm.setUserControlDisabledPackages(dar, desired)
                } catch (e: Exception) {
                    saveOwnedUcdPackages(dar, owned)
                    throw e
                }
                val actual = dpm.getUserControlDisabledPackages(dar).distinct()
                ucdPackages.value = actual
                updateAllPackageEntries(names) { entry ->
                    val value = entry.info.name in actual
                    AppChooserEntry(
                        entry.info, entry.hasMc, entry.mcModified, entry.suspended, entry.hidden,
                        entry.ub, value, entry.mdd, entry.internet, entry.installTime, entry.updateTime
                    )
                }
                toastChannel.sendStatus(names.all { (it in actual) == status })
            }
        }

    val availablePermissions = MutableStateFlow(emptyList<PermissionItem>())

    fun getAvailablePermissions() {
        viewModelScope.launch(Dispatchers.IO) {
            val pm = application.packageManager
            val allPermissions = mutableListOf<PermissionInfo>()
            pm.getAllPermissionGroups(0).forEach {
                allPermissions += pm.queryPermissionsByGroup(it.name, 0)
            }
            var allRequestedPermissions = mutableListOf<String>()
            pm.getInstalledPackages(
                PackageManager.GET_PERMISSIONS or getInstalledAppsFlags
            ).forEach {
                allRequestedPermissions += it.requestedPermissions ?: emptyArray()
            }
            allRequestedPermissions = allRequestedPermissions.distinct().toMutableList()
            availablePermissions.value = allPermissions.filter {
                it.protectionLevel and PermissionInfo.PROTECTION_DANGEROUS != 0 &&
                        it.name in allRequestedPermissions
            }.map {
                PermissionItem(
                    it.name, it.loadLabel(pm).toString(), getIconForPermission(it.name)
                )
            }
        }
    }

    val selectedPermissionItem = MutableStateFlow(PermissionItem("", "", null))

    fun setSelectedPermissionItem(permissionItem: PermissionItem) {
        selectedPermissionItem.value = permissionItem
        getPermissionPackages()
    }

    val permissionPackagesState = MutableStateFlow(emptyList<Pair<AppChooserEntry, Int>>())
    var getPermPkgJob: Job? = null

    private fun getPermissionPackages() {
        getPermPkgJob?.cancel()
        val perm = selectedPermissionItem.value
        getPermPkgJob = viewModelScope.launch(Dispatchers.IO) {
            val apps = pm.getInstalledPackages(
                getInstalledAppsFlags or PackageManager.GET_PERMISSIONS
            ).filter {
                it.requestedPermissions?.contains(perm.id) ?: false
            }
            apps.forEach { app ->
                launch(Dispatchers.IO) {
                    val appStatus = async(Dispatchers.IO) {
                        getAppStatus(application, ph, app.packageName)
                    }
                    val state = async(Dispatchers.IO) {
                        var result = DevicePolicyManager.PERMISSION_GRANT_STATE_DEFAULT
                        ph.safeDpmCall {
                            result = dpm.getPermissionGrantState(dar, app.packageName, perm.id)
                        }
                        return@async result
                    }
                    val appEntry = appStatus.await() ?: return@launch
                    permissionPackagesState.update { it + (appEntry to state.await()) }
                }
            }
        }
    }

    fun setPackagePermission(
        packageName: String, state: Int
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            var result = false
            try {
                ph.safeDpmCall {
                    result = dpm.setPermissionGrantState(
                        dar, packageName, selectedPermissionItem.value.id, state
                    )
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
            if (result) {
                permissionPackagesState.update { list ->
                    val muList = list.toMutableList()
                    val index = list.indexOfFirst { it.first.info.name == packageName }
                    muList[index] = list[index].first to state
                    muList
                }
            } else {
                toastChannel.sendStatus(false)
            }
        }
    }

    fun clearPermissionPackages() {
        permissionPackagesState.value = emptyList()
    }

    @RequiresApi(28)
    fun clearStorage(packageName: String, callback: () -> Unit) = ph.safeDpmCall {
        dpm.clearApplicationUserData(dar, packageName, application.mainExecutor) { _, result ->
            callback()
            toastChannel.sendStatus(result)
        }
    }

    fun uninstallApp(packageName: String, callback: (String?) -> Unit) {
        uninstallPackage(application, ph, packageName, callback)
    }

    // Metered data disabled packages
    val mddPackages = MutableStateFlow(emptyList<String>())

    @RequiresApi(28)
    fun getMddPackages() = ph.safeDpmCall {
        mddPackages.value = dpm.getMeteredDataDisabledPackages(dar).distinct()
    }

    @RequiresApi(28)
    fun setPackageMdd(packages: List<String>, status: Boolean) = ph.safeDpmCall {
        val names = packages.distinct()
        if (names.isEmpty()) return@safeDpmCall

        // The platform rejects hidden packages from the metered-data list as unavailable.
        // Unhide both the requested packages and existing restricted packages while applying
        // the complete list, otherwise changing one hidden app could silently drop other entries.
        val current = dpm.getMeteredDataDisabledPackages(dar).distinct()
        val completeList = current.plusOrMinus(status, names).distinct()
        val packagesToUnhide = (current + names).distinct()
        val hiddenBefore = packagesToUnhide.filter { name ->
            try {
                dpm.isApplicationHidden(dar, name)
            } catch (e: Exception) {
                e.printStackTrace()
                false
            }
        }
        val rejected = mutableSetOf<String>()

        try {
            withUserControlTemporarilyRemoved(dpm, dar, hiddenBefore) {
                try {
                    hiddenBefore.forEach { name ->
                        try {
                            dpm.setApplicationHidden(dar, name, false)
                        } catch (e: Exception) {
                            e.printStackTrace()
                            rejected.add(name)
                        }
                    }
                    rejected.addAll(dpm.setMeteredDataDisabledPackages(dar, completeList))
                } finally {
                    // Restore visibility before the UCD policy is restored.
                    hiddenBefore.forEach { name ->
                        try {
                            dpm.setApplicationHidden(dar, name, true)
                        } catch (e: Exception) {
                            e.printStackTrace()
                            rejected.add(name)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
            rejected.addAll(names)
        }

        val actualMdd = try {
            dpm.getMeteredDataDisabledPackages(dar).distinct()
        } catch (e: Exception) {
            e.printStackTrace()
            current
        }
        mddPackages.value = actualMdd

        val actualHidden = mutableMapOf<String, Boolean>()
        hiddenBefore.forEach { name ->
            try {
                actualHidden[name] = dpm.isApplicationHidden(dar, name)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
        if (actualHidden.isNotEmpty()) {
            hiddenPackages.update { currentHidden ->
                val updated = currentHidden.toMutableSet()
                actualHidden.forEach { (name, hidden) ->
                    if (hidden) updated.add(name) else updated.remove(name)
                }
                updated.toList()
            }
        }

        updateAllPackageEntries(names + hiddenBefore) { entry ->
            val hidden = actualHidden[entry.info.name] ?: entry.hidden
            val meteredDisabled = entry.info.name in actualMdd
            AppChooserEntry(
                entry.info, entry.hasMc, entry.mcModified, entry.suspended, hidden, entry.ub,
                entry.ucd, meteredDisabled, entry.internet, entry.installTime, entry.updateTime
            )
        }
        toastChannel.sendStatus(
            actualMdd.toSet() == completeList.toSet() &&
                    hiddenBefore.all { actualHidden[it] == true } &&
                    rejected.none { it in names }
        )
    }

    // Keep uninstalled packages
    val kuPackages = MutableStateFlow(emptyList<String>())

    @RequiresApi(28)
    fun getKuPackages() = ph.safeDpmCall {
        kuPackages.value = dpm.getKeepUninstalledPackages(dar)?.distinct() ?: emptyList()
    }

    @RequiresApi(28)
    fun setPackageKu(packages: List<String>, status: Boolean) = ph.safeDpmCall {
        val names = packages.distinct()
        if (names.isEmpty()) return@safeDpmCall
        val desired = (dpm.getKeepUninstalledPackages(dar) ?: emptyList())
            .plusOrMinus(status, names).distinct()
        dpm.setKeepUninstalledPackages(dar, desired)
        val actual = dpm.getKeepUninstalledPackages(dar)?.distinct() ?: emptyList()
        kuPackages.value = actual
        toastChannel.sendStatus(names.all { (it in actual) == status })
    }

    // Cross profile packages
    val cpPackages = MutableStateFlow(emptyList<String>())

    @RequiresApi(30)
    fun getCpPackages() = ph.safeDpmCall {
        cpPackages.value = dpm.getCrossProfilePackages(dar).toList()
    }

    @RequiresApi(30)
    fun setPackageCp(packages: List<String>, status: Boolean) = ph.safeDpmCall {
        val names = packages.distinct()
        if (names.isEmpty()) return@safeDpmCall
        val desired = dpm.getCrossProfilePackages(dar).toMutableSet().apply {
            if (status) addAll(names) else removeAll(names.toSet())
        }
        dpm.setCrossProfilePackages(dar, desired)
        val actual = dpm.getCrossProfilePackages(dar).toSet()
        cpPackages.value = actual.toList()
        toastChannel.sendStatus(names.all { (it in actual) == status })
    }

    // Cross-profile widget providers
    val cpwProviders = MutableStateFlow(emptyList<String>())
    fun getCpwProviders() = ph.safeDpmCall {
        cpwProviders.value = dpm.getCrossProfileWidgetProviders(dar).distinct()
    }

    fun setCpwProvider(packages: List<String>, status: Boolean) = ph.safeDpmCall {
        val names = packages.distinct()
        if (names.isEmpty()) return@safeDpmCall
        names.forEach { name ->
            if (status) dpm.addCrossProfileWidgetProvider(dar, name)
            else dpm.removeCrossProfileWidgetProvider(dar, name)
        }
        val actual = dpm.getCrossProfileWidgetProviders(dar).distinct()
        cpwProviders.value = actual
        toastChannel.sendStatus(names.all { (it in actual) == status })
    }

    @RequiresApi(28)
    fun installExistingApp(name: String) = ph.safeDpmCall {
        val result = dpm.installExistingPackage(dar, name)
        toastChannel.sendStatus(result)
    }

    // Credential manager policy
    val cmPolicyState = MutableStateFlow(-1)
    val cmPackagesState = MutableStateFlow(emptyList<AppInfo>())

    @RequiresApi(34)
    fun getCmPolicy() = ph.safeDpmCall {
        val policy = dpm.credentialManagerPolicy
        if (policy != null) {
            cmPackagesState.value = policy.packageNames.distinct().map { getAppInfo(pm, it) }
        }
        cmPolicyState.value = policy?.policyType ?: -1
    }

    fun setCmPolicy(type: Int) {
        cmPolicyState.value = type
    }

    fun setCmPackage(packages: List<String>, status: Boolean) {
        cmPackagesState.update {
            updateAppInfoList(it, packages, status)
        }
    }

    @RequiresApi(34)
    fun applyCmPolicy() = ph.safeDpmCall {
        val type = cmPolicyState.value
        dpm.credentialManagerPolicy = if (type != -1 && cmPackagesState.value.isNotEmpty()) {
            PackagePolicy(type, cmPackagesState.value.map { it.name }.toSet())
        } else null
        getCmPolicy()
    }

    fun updateAppInfoList(
        origin: List<AppInfo>, input: List<String>, status: Boolean
    ): List<AppInfo> {
        return if (status) {
            (origin + input.map { getAppInfo(pm, it) }).distinctBy { it.name }
        } else {
            origin.filter { it.name !in input }
        }
    }

    // Permitted input method
    val pimAllowAll = MutableStateFlow(true)
    val pimPackages = MutableStateFlow(emptyList<AppInfo>())

    fun getPimPolicy() = ph.safeDpmCall {
        val packages = dpm.getPermittedInputMethods(dar)
        pimAllowAll.value = packages == null
        if (packages != null) pimPackages.value = packages.distinct().map { getAppInfo(pm, it) }
    }

    fun setPimAllowAll(state: Boolean) {
        pimAllowAll.value = state
    }

    fun setPimPackage(packages: List<String>, status: Boolean) {
        pimPackages.update {
            updateAppInfoList(it, packages, status)
        }
    }

    fun applyPimPolicy() = ph.safeDpmCall {
        val result = dpm.setPermittedInputMethods(
            dar, if (pimAllowAll.value) null else pimPackages.value.map { it.name }
        )
        toastChannel.sendStatus(result)
        getPimPolicy()
    }

    // Permitted accessibility services
    val pasAllowAll = MutableStateFlow(true)
    val pasPackages = MutableStateFlow(emptyList<AppInfo>())
    fun getPasPolicy() = ph.safeDpmCall {
        val packages = dpm.getPermittedAccessibilityServices(dar)
        pasAllowAll.value = packages == null
        if (packages != null) pasPackages.value = packages.distinct().map { getAppInfo(pm, it) }
    }

    fun setPasAllowAll(state: Boolean) {
        pasAllowAll.value = state
    }

    fun setPasPackage(packages: List<String>, status: Boolean) {
        pasPackages.update {
            updateAppInfoList(it, packages, status)
        }
    }

    fun applyPasPolicy() = ph.safeDpmCall {
        val result = dpm.setPermittedAccessibilityServices(
            dar, if (pasAllowAll.value) null else pasPackages.value.map { it.name }
        )
        toastChannel.sendStatus(result)
        getPasPolicy()
    }

    fun enableSystemApp(name: String) = ph.safeDpmCall {
        dpm.enableSystemApp(dar, name)
    }

    @RequiresApi(34)
    fun setDefaultDialer(name: String) = ph.safeDpmCall {
        val result = try {
            dpm.setDefaultDialerApplication(name)
            true
        } catch (e: IllegalArgumentException) {
            e.printStackTrace()
            false
        }
        toastChannel.sendStatus(result)
    }

    val allPackagesState = MutableStateFlow(emptyList<AppChooserEntry>())
    var getAllPkgJob: Job? = null

    fun getAllPackages() {
        if (getAllPkgJob?.isCompleted == false) return
        getAllPkgJob = viewModelScope.launch(Dispatchers.IO) {
            val apps = application.packageManager.getInstalledApplications(getInstalledAppsFlags)
            apps.sortBy { it.flags and ApplicationInfo.FLAG_SYSTEM }
            val entries = kotlinx.coroutines.coroutineScope {
                apps.map { app ->
                    async(Dispatchers.IO) {
                        try {
                            getAppStatus(application, ph, app.packageName)
                        } catch (e: Exception) {
                            e.printStackTrace()
                            null
                        }
                    }
                }.let { jobs -> kotlinx.coroutines.awaitAll(*jobs.toTypedArray()) }
            }.filterNotNull()
            allPackagesState.value = entries
        }
    }

    private fun updateAllPackageEntries(
        packages: Collection<String>, transform: (AppChooserEntry) -> AppChooserEntry
    ) {
        val targets = packages.toSet()
        if (targets.isEmpty()) return
        allPackagesState.update { entries ->
            entries.map { entry ->
                if (entry.info.name in targets) transform(entry) else entry
            }
        }
    }

    fun isDefaultSwitchView(): Boolean {
        return settingsRepo.data.appFeatureSwitchView
    }

    fun saveSwitchViewSetting(enabled: Boolean) {
        settingsRepo.update { it.appFeatureSwitchView = enabled }
    }
}
