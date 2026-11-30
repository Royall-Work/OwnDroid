package com.bintianqi.owndroid.feature.applications

import android.content.pm.ApplicationInfo
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bintianqi.owndroid.MyApplication
import com.bintianqi.owndroid.PrivilegeHelper
import com.bintianqi.owndroid.utils.getInstalledAppsFlags
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.update

class AppChooserViewModel(val application: MyApplication, val ph: PrivilegeHelper) : ViewModel() {
    private val packagesState = MutableStateFlow(emptyList<AppChooserEntry>())
    val displayPackagesState = packagesState
        .sample(10)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(1000), emptyList())

    private val progressState = MutableStateFlow(0F)
    val displayedProgressState = progressState
        .sample(10)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(1000), 0F)

    @Volatile private var hasLoadedPackages = false
    private var refreshJob: Job? = null
    private var syncJob: Job? = null

    @OptIn(ExperimentalAtomicApi::class)
    fun refreshPackageList() {
        if (refreshJob?.isActive == true) return
        refreshJob = viewModelScope.launch(Dispatchers.IO) {
            packagesState.value = emptyList()
            progressState.value = 0F
            val apps = try {
                application.packageManager.getInstalledApplications(getInstalledAppsFlags)
            } catch (_: Exception) {
                progressState.value = 1F
                return@launch
            }
            apps.sortBy { it.flags and ApplicationInfo.FLAG_SYSTEM }
            if (apps.isEmpty()) {
                progressState.value = 1F
            } else {
                val loadedCount = AtomicInt(0)
                apps.forEach { app ->
                    launch(Dispatchers.IO) {
                        getAppStatus(application, ph, app.packageName)?.let { entry ->
                            packagesState.update { it + entry }
                        }
                        loadedCount.update { it + 1 }
                        progressState.value = loadedCount.load().toFloat() / apps.size
                    }
                }
            }
            hasLoadedPackages = true
        }
    }

    fun syncPackageList() {
        if (!hasLoadedPackages || refreshJob?.isActive == true || syncJob?.isActive == true) return
        syncJob = viewModelScope.launch(Dispatchers.IO) {
            val apps = try {
                application.packageManager.getInstalledApplications(getInstalledAppsFlags)
            } catch (_: Exception) {
                return@launch
            }
            val installedNames = apps.mapTo(HashSet()) { it.packageName }
            val currentNames = packagesState.value.mapTo(HashSet()) { it.info.name }
            packagesState.update { list -> list.filter { it.info.name in installedNames } }

            apps.filter { it.packageName !in currentNames }.forEach { app ->
                launch(Dispatchers.IO) {
                    getAppStatus(application, ph, app.packageName)?.let { entry ->
                        packagesState.update { list ->
                            if (list.any { it.info.name == entry.info.name }) list else list + entry
                        }
                    }
                }
            }
        }
    }

    fun onPackageRemoved(name: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val entry = getAppStatus(application, ph, name)
            packagesState.update { list ->
                if (entry == null || entry.info.flags and ApplicationInfo.FLAG_INSTALLED == 0) {
                    list.filterNot { it.info.name == name }
                } else {
                    list.map { if (it.info.name == name) entry else it }
                }
            }
        }
    }

    fun updateAppState(name: String) {
        if (name.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val entry = getAppStatus(application, ph, name)
            packagesState.update { list ->
                if (entry == null) list.filterNot { it.info.name == name }
                else list.map { if (it.info.name == name) entry else it }
            }
        }
    }
}
