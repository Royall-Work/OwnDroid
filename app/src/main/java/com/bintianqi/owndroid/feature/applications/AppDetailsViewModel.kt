package com.bintianqi.owndroid.feature.applications

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.net.Uri
import android.os.Build.VERSION
import android.provider.Settings
import androidx.annotation.RequiresApi
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bintianqi.owndroid.MyApplication
import com.bintianqi.owndroid.PrivilegeHelper
import com.bintianqi.owndroid.utils.AppInfo
import com.bintianqi.owndroid.utils.PrivilegeStatus
import com.bintianqi.owndroid.utils.ToastChannel
import com.bintianqi.owndroid.utils.getAppInfo
import com.bintianqi.owndroid.utils.getInstalledAppsFlags
import com.bintianqi.owndroid.utils.plusOrMinus
import com.bintianqi.owndroid.utils.uninstallPackage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class AppDetailsViewModel(
    val packageName: String, val application: MyApplication, val ph: PrivilegeHelper,
    val privilegeState: StateFlow<PrivilegeStatus>, val toastChannel: ToastChannel
) : ViewModel() {
    val appInfo = MutableStateFlow<AppInfo?>(null)
    val detailedAppInfo = MutableStateFlow(DetailedAppInfo())
    val hasInternetPermission = MutableStateFlow(false)
    val hasManagedConfiguration = MutableStateFlow(false)
    val uiState = MutableStateFlow(AppDetailsUiState())

    fun getInfo() {
        viewModelScope.launch(Dispatchers.IO) {
            val pkgInfo = application.packageManager.getPackageInfo(
                packageName, PackageManager.GET_PERMISSIONS or getInstalledAppsFlags
            )
            hasInternetPermission.value =
                Manifest.permission.INTERNET in (pkgInfo.requestedPermissions ?: emptyArray())
            hasManagedConfiguration.value = hasManifestRestrictions(application, packageName)
            appInfo.value = getAppInfo(application.packageManager, packageName)
            detailedAppInfo.value = DetailedAppInfo(pkgInfo.versionName ?: "", pkgInfo.versionCode)
            getStatus()
        }
    }

    fun viewAppDetails(context: Context) {
        val intent = Intent()
        intent.action = Settings.ACTION_APPLICATION_DETAILS_SETTINGS
        intent.data = Uri.fromParts("package", packageName, null)
        try {
            context.startActivity(intent)
        } catch (_: Exception) {}
    }

    private fun getStatus() = ph.safeDpmCall {
        uiState.value = AppDetailsUiState(
            if (VERSION.SDK_INT >= 24) dpm.isPackageSuspended(dar, packageName) else false,
            dpm.isApplicationHidden(dar, packageName),
            dpm.isUninstallBlocked(dar, packageName),
            if (VERSION.SDK_INT >= 30) packageName in dpm.getUserControlDisabledPackages(dar)
            else false,
            if (VERSION.SDK_INT >= 28) packageName in dpm.getMeteredDataDisabledPackages(dar)
            else false,
            if (VERSION.SDK_INT >= 28 && privilegeState.value.device)
                dpm.getKeepUninstalledPackages(dar)?.contains(packageName) == true
            else false
        )
    }

    @RequiresApi(24)
    fun setSuspended(status: Boolean) = ph.safeDpmCall {
        try {
            dpm.setPackagesSuspended(dar, arrayOf(packageName), status)
            uiState.update { it.copy(suspend = dpm.isPackageSuspended(dar, packageName)) }
        } catch (_: Exception) {
        }
    }

    /** @see [AppFeaturesViewModel.setPackageHidden] */
    fun setHidden(status: Boolean) = ph.safeDpmCall {
        var ucdList = emptyList<String>()
        if (VERSION.SDK_INT >= 30) {
            ucdList = dpm.getUserControlDisabledPackages(dar)
            if (packageName in ucdList) {
                dpm.setUserControlDisabledPackages(dar, ucdList.filter { it != packageName })
            }
        }
        if (status) dpm.setApplicationHidden(dar, packageName, false)
        val result = dpm.setApplicationHidden(dar, packageName, status)
        if (result) uiState.update { it.copy(hide = status) }
        if (VERSION.SDK_INT >= 30 && packageName in ucdList) {
            dpm.setUserControlDisabledPackages(dar, ucdList)
        }
    }

    fun setUninstallBlocked(status: Boolean) = ph.safeDpmCall {
        dpm.setUninstallBlocked(dar, packageName, status)
        uiState.update { it.copy(uninstallBlocked = dpm.isUninstallBlocked(dar, packageName)) }
    }

    @RequiresApi(30)
    fun setUserControlDisabled(state: Boolean) = ph.safeDpmCall {
        dpm.setUserControlDisabledPackages(
            dar,
            dpm.getUserControlDisabledPackages(dar).plusOrMinus(state, packageName)
        )
        uiState.update {
            it.copy(userControlDisabled = packageName in dpm.getUserControlDisabledPackages(dar))
        }
    }

    @RequiresApi(28)
    fun setMeteredDataDisabled(state: Boolean) = ph.safeDpmCall {
        dpm.setMeteredDataDisabledPackages(
            dar,
            dpm.getMeteredDataDisabledPackages(dar).plusOrMinus(state, packageName)
        )
        uiState.update {
            it.copy(meteredDataDisabled = packageName in dpm.getMeteredDataDisabledPackages(dar))
        }
    }

    @RequiresApi(28)
    fun setKeepUninstalled(state: Boolean) = ph.safeDpmCall {
        dpm.setKeepUninstalledPackages(
            dar,
            (dpm.getKeepUninstalledPackages(dar) ?: emptyList()).plusOrMinus(state, packageName)
        )
        uiState.update {
            it.copy(
                keepUninstalled = dpm.getKeepUninstalledPackages(dar)?.contains(packageName) == true
            )
        }
    }

    val permissionsState = MutableStateFlow(emptyMap<PermissionItem, Int>())
    val permissionsLoading = MutableStateFlow(false)

    fun getPermissions() {
        viewModelScope.launch(Dispatchers.IO) {
            if (permissionsLoading.value) return@launch
            permissionsLoading.value = true
            try {
                getPermissionsInternal()
            } catch (e: Exception) {
                e.printStackTrace()
                toastChannel.sendStatus(false)
            } finally {
                permissionsLoading.value = false
            }
        }
    }

    private fun getPermissionsInternal() {
        val pm = application.packageManager
        val requestedPermissions = pm.getPackageInfo(
            packageName, PackageManager.GET_PERMISSIONS or getInstalledAppsFlags
        ).requestedPermissions ?: emptyArray()
        val actualPermissions = requestedPermissions.distinct().mapNotNull { permission ->
            val info = try {
                pm.getPermissionInfo(permission, 0)
            } catch (_: PackageManager.NameNotFoundException) {
                return@mapNotNull null
            }
            if (info.protectionLevel and PermissionInfo.PROTECTION_MASK_BASE !=
                PermissionInfo.PROTECTION_DANGEROUS
            ) return@mapNotNull null
            PermissionItem(
                permission, info.loadLabel(pm).toString(), getIconForPermission(permission),
                pm.checkPermission(permission, packageName) == PackageManager.PERMISSION_GRANTED
            )
        }.sortedBy { it.label.lowercase() }
        ph.safeDpmCall {
            permissionsState.value = actualPermissions.associateWith {
                dpm.getPermissionGrantState(dar, packageName, it.id)
            }
        }
    }

    fun setPermission(permission: String, status: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                ph.safeDpmCall {
                    val result = dpm.setPermissionGrantState(dar, packageName, permission, status)
                    if (result) {
                        getPermissions()
                    } else {
                        toastChannel.sendStatus(false)
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
                toastChannel.sendStatus(false)
            }
        }
    }


    val appOpsState = MutableStateFlow(emptyList<AppOpEntry>())
    val appOpsModes = MutableStateFlow(emptyList<AppOpModeInfo>())
    val appOpsLoading = MutableStateFlow(false)
    val appOpsUpdating = MutableStateFlow(false)
    val appOpsError = MutableStateFlow("")

    fun getAppOps() {
        viewModelScope.launch(Dispatchers.IO) {
            if (appOpsLoading.value || appOpsUpdating.value) return@launch
            appOpsLoading.value = true
            try {
                appOpsModes.value = AppOpsCatalog.getModes()
                appOpsState.value = AppOpsCatalog.getOperations(application, packageName)
                appOpsError.value = ""
            } catch (e: Exception) {
                appOpsError.value = AppOpsCatalog.describeError(e)
            } finally {
                appOpsLoading.value = false
            }
        }
    }

    fun setAppOpMode(operation: AppOpEntry, mode: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            if (appOpsUpdating.value) return@launch
            appOpsUpdating.value = true
            try {
                AppOpsCatalog.setMode(application, packageName, operation, mode)
                appOpsState.value = AppOpsCatalog.getOperations(application, packageName)
                appOpsError.value = ""
                toastChannel.sendStatus(true)
            } catch (e: Exception) {
                appOpsError.value = AppOpsCatalog.describeError(e)
                toastChannel.sendStatus(false)
            } finally {
                appOpsUpdating.value = false
            }
        }
    }

    @RequiresApi(28)
    fun clearData(callback: () -> Unit) = ph.safeDpmCall {
        dpm.clearApplicationUserData(dar, packageName, application.mainExecutor) { _, result ->
            callback()
            toastChannel.sendStatus(result)
        }
    }

    fun uninstall(callback: (String?) -> Unit) {
        uninstallPackage(application, ph, packageName, callback)
    }
}
