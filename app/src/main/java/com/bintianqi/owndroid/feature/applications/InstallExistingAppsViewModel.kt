package com.bintianqi.owndroid.feature.applications

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.Settings
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bintianqi.owndroid.CrossProfileAppsRelay
import com.bintianqi.owndroid.MyApplication
import com.bintianqi.owndroid.PrivilegeHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.lang.reflect.InvocationTargetException
import java.util.UUID

class InstallExistingAppsViewModel(
    private val application: MyApplication,
    private val ph: PrivilegeHelper
) : ViewModel() {
    private val _uiState = MutableStateFlow(ExistingAppsUiState())
    val uiState = _uiState.asStateFlow()
    private var pendingRequestId: String? = null

    init {
        viewModelScope.launch {
            application.container.existingAppsRelayResult.collect { result ->
                if (result != null && result.requestId == pendingRequestId) {
                    pendingRequestId = null
                    acceptRelayResult(result)
                }
            }
        }
    }

    fun scan() {
        val currentUserId = Process.myUid() / USER_ID_RANGE
        val sourceUserId = when (currentUserId) {
            0 -> 10
            10, 999 -> 0
            else -> {
                _uiState.update { it.copy(scanning = false, error = "This feature supports users 0, 10 and 999.") }
                return
            }
        }
        if (Build.VERSION.SDK_INT < 28) return
        viewModelScope.launch(Dispatchers.IO) {
            val canInstallSilently = hasInstallPackagesPermission() || canUseDpmInstall()
            _uiState.update {
                it.copy(
                    scanning = true,
                    canInstallSilently = canInstallSilently,
                    sourceUserId = sourceUserId,
                    error = null,
                    result = null,
                    apps = emptyList(),
                    selected = emptySet()
                )
            }
            val requestId = UUID.randomUUID().toString()
            pendingRequestId = requestId
            try {
                if (currentUserId == 10 || currentUserId == 999) {
                    if (!ph.myDpm.isProfileOwnerApp(application.packageName)) {
                        throw SecurityException("A Profile Owner is required in this profile.")
                    }
                    CrossProfileAppsRelay.ensureIntentFilters(application, ph.myDpm, ph.myDar)
                }
                application.startActivity(CrossProfileAppsRelay.createRequestIntent(application, currentUserId, requestId))
                delay(15000)
                if (pendingRequestId == requestId) {
                    pendingRequestId = null
                    _uiState.update {
                        it.copy(
                            scanning = false,
                            error = "No response from user " + sourceUserId + ". Open OwnDroid in the parent user and this profile, then verify the profile is active."
                        )
                    }
                }
            } catch (e: Exception) {
                pendingRequestId = null
                _uiState.update {
                    it.copy(
                        scanning = false,
                        error = if (e is SecurityException) e.message ?: "Profile-owner permission is required."
                        else "Unable to contact user " + sourceUserId + ". Open OwnDroid in the parent user and this profile, then retry.\n" + (e.message ?: e.javaClass.simpleName)
                    )
                }
            }
        }
    }

    private fun acceptRelayResult(result: ExistingAppsRelayResult) {
        if (result.error != null) {
            _uiState.update { it.copy(scanning = false, error = result.error) }
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val pm = application.packageManager
                val installedHere = pm.getInstalledApplications(0).mapTo(hashSetOf()) { it.packageName }
                val entries = result.apps.asSequence().filter { it.packageName !in installedHere }.mapNotNull { source ->
                    val info = try {
                        pm.getApplicationInfo(source.packageName, PackageManager.MATCH_UNINSTALLED_PACKAGES)
                    } catch (_: PackageManager.NameNotFoundException) {
                        null
                    } catch (_: Exception) {
                        null
                    }
                    if (info != null && info.flags and ApplicationInfo.FLAG_SYSTEM != 0) return@mapNotNull null
                    val icon = try { info?.loadIcon(pm) } catch (_: Exception) { null }
                    ExistingUserApp(source.packageName, source.label, icon, ExistingAppSource(result.sourceUserId), !source.installedInSource)
                }.sortedBy { it.label.lowercase() }.toList()
                _uiState.update {
                    it.copy(
                        scanning = false,
                        canInstallSilently = hasInstallPackagesPermission() || canUseDpmInstall(),
                        apps = entries,
                        selected = emptySet(),
                        sourceUserId = result.sourceUserId,
                        error = null
                    )
                }
            } catch (e: Exception) {
                _uiState.update { it.copy(scanning = false, error = e.message ?: e.javaClass.simpleName) }
            }
        }
    }

    private fun hasInstallPackagesPermission(): Boolean =
        application.checkSelfPermission(INSTALL_PACKAGES_PERMISSION) == PackageManager.PERMISSION_GRANTED

    private fun canUseDpmInstall(): Boolean = try {
        val dpm = ph.dpm
        dpm.isDeviceOwnerApp(application.packageName) ||
            (dpm.isProfileOwnerApp(application.packageName) && dpm.isAffiliatedUser)
    } catch (_: Exception) {
        false
    }

    private fun installUsingPackageManager(packageName: String) {
        val method = PackageManager::class.java.getDeclaredMethod("installExistingPackage", String::class.java)
        method.isAccessible = true
        val result = try {
            method.invoke(application.packageManager, packageName) as Int
        } catch (e: InvocationTargetException) {
            throw (e.targetException ?: e)
        }
        if (result != INSTALL_SUCCEEDED) {
            throw IllegalStateException("Package Manager returned install result $result.")
        }
    }

    private fun installUsingDpm(packageName: String): Boolean {
        var installed = false
        ph.safeDpmCall { installed = dpm.installExistingPackage(dar, packageName) }
        return installed
    }

    @Suppress("DEPRECATION")
    private suspend fun openPackageInstaller(packageName: String): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                !application.packageManager.canRequestPackageInstalls()
            ) {
                withContext(Dispatchers.Main) {
                    application.startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:" + application.packageName)
                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
                _uiState.update {
                    it.copy(error = application.getString(com.bintianqi.owndroid.R.string.allow_install_unknown_sources))
                }
                return false
            }
            withContext(Dispatchers.Main) {
                application.startActivity(
                    Intent(
                        Intent.ACTION_INSTALL_PACKAGE,
                        Uri.fromParts("package", packageName, null)
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
            _uiState.update {
                it.copy(result = application.getString(com.bintianqi.owndroid.R.string.package_installer_opened, packageName))
            }
            true
        } catch (e: Exception) {
            _uiState.update {
                it.copy(error = e.message ?: "Unable to open Android Package Installer.")
            }
            false
        }
    }

    fun toggleSelection(name: String) {
        if (!_uiState.value.canInstallSilently) return
        _uiState.update { it.copy(selected = if (name in it.selected) it.selected - name else it.selected + name) }
    }

    fun selectAll() {
        if (_uiState.value.canInstallSilently) {
            _uiState.update { it.copy(selected = it.apps.map { app -> app.packageName }.toSet()) }
        }
    }

    fun clearSelection() { _uiState.update { it.copy(selected = emptySet()) } }
    fun clearResult() { _uiState.update { it.copy(result = null) } }
    fun installSelected() { installPackages(_uiState.value.selected.toList()) }

    fun installPackages(packageNames: List<String>) {
        val targets = packageNames.distinct().filter { it !in _uiState.value.installing }
        if (targets.isEmpty()) return

        val hasPermission = hasInstallPackagesPermission()
        val hasDpmAccess = canUseDpmInstall()
        if (!hasPermission && !hasDpmAccess) {
            if (targets.size > 1) {
                _uiState.update { it.copy(error = application.getString(com.bintianqi.owndroid.R.string.install_one_at_a_time)) }
                return
            }
            viewModelScope.launch { openPackageInstaller(targets.first()) }
            return
        }

        viewModelScope.launch(Dispatchers.IO) {
            _uiState.update { it.copy(installing = it.installing + targets, error = null, result = null) }
            var succeeded = 0
            var failed = 0
            targets.forEach { name ->
                var installed = false
                try {
                    if (hasPermission) {
                        try {
                            installUsingPackageManager(name)
                            installed = true
                        } catch (e: Exception) {
                            if (hasDpmAccess) installed = installUsingDpm(name) else throw e
                        }
                    } else {
                        installed = installUsingDpm(name)
                    }
                } catch (e: Exception) {
                    android.util.Log.w("InstallExistingApps", "Unable to install " + name, e)
                }
                if (installed) succeeded++ else failed++
                _uiState.update {
                    it.copy(
                        apps = if (installed) it.apps.filterNot { app -> app.packageName == name } else it.apps,
                        selected = it.selected - name,
                        installing = it.installing - name
                    )
                }
            }
            _uiState.update {
                it.copy(result = application.getString(com.bintianqi.owndroid.R.string.install_existing_apps_result, succeeded, failed))
            }
        }
    }

    private companion object {
        const val USER_ID_RANGE = 100000
        const val INSTALL_PACKAGES_PERMISSION = "android.permission.INSTALL_PACKAGES"
        const val INSTALL_SUCCEEDED = 1
    }
}
