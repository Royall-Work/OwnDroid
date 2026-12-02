package com.bintianqi.owndroid.royall.activity

import android.os.Bundle
import androidx.activity.ComponentActivity
import com.bintianqi.owndroid.royall.R
import com.bintianqi.owndroid.royall.utils.popToast

class ProvisioningPolicyComplianceActivity: ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(RESULT_OK)
        popToast(R.string.app_name)
        finish()
    }
}
