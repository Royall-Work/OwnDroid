package com.bintianqi.owndroid.royall.feature.privilege

import androidx.annotation.RequiresApi
import androidx.lifecycle.ViewModel
import com.bintianqi.owndroid.royall.MyApplication
import com.bintianqi.owndroid.royall.PrivilegeHelper
import com.bintianqi.owndroid.royall.utils.getAppInfo
import com.bintianqi.owndroid.royall.utils.getPrivilegeStatus
import kotlinx.coroutines.flow.MutableStateFlow

class DelegatedAdminsViewModel(
    val application: MyApplication, val ph: PrivilegeHelper
) : ViewModel() {
    val delegatedAdminsState = MutableStateFlow(emptyList<DelegatedAdmin>())
    val availableDelegatedScopesState = MutableStateFlow(emptyList<DelegatedScope>())

    @RequiresApi(26)
    fun getDelegatedAdmins() = ph.safeDpmCall {
        val pm = application.packageManager
        val availableScopes = getAvailableDelegatedScopes(
            getPrivilegeStatus(dpm, dar, ph.dhizuku)
        )
        availableDelegatedScopesState.value = availableScopes
        val list = mutableListOf<DelegatedAdmin>()
        availableScopes.forEach { scope ->
            dpm.getDelegatePackages(dar, scope.id)?.forEach { pkg ->
                val index = list.indexOfFirst { it.app.name == pkg }
                if (index == -1) {
                    list += DelegatedAdmin(getAppInfo(pm, pkg), listOf(scope.id))
                } else {
                    list[index] = DelegatedAdmin(list[index].app, list[index].scopes + scope.id)
                }
            }
        }
        delegatedAdminsState.value = list
    }

    var selectedDelegatedAdminIndex = -1

    @RequiresApi(26)
    fun setDelegatedAdmin(name: String, scopes: List<String>) = ph.safeDpmCall {
        val allowedScopes = getAvailableDelegatedScopes(
            getPrivilegeStatus(dpm, dar, ph.dhizuku)
        ).map { it.id }.toSet()
        dpm.setDelegatedScopes(dar, name, scopes.filter { it in allowedScopes })
        getDelegatedAdmins()
    }
}
