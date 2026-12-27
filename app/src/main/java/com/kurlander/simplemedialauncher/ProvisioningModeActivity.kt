package com.kurlander.simplemedialauncher

import android.app.Activity
import android.app.admin.DevicePolicyManager
import android.content.Intent
import android.os.Build
import android.os.Bundle

class ProvisioningModeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 31) {
            val allowed = intent.getIntegerArrayListExtra(DevicePolicyManager.EXTRA_PROVISIONING_ALLOWED_PROVISIONING_MODES)
            val mode = DevicePolicyManager.PROVISIONING_MODE_FULLY_MANAGED_DEVICE
            if (allowed?.contains(mode) == true) {
                setResult(RESULT_OK, Intent().putExtra(DevicePolicyManager.EXTRA_PROVISIONING_MODE, mode))
            } else setResult(RESULT_CANCELED)
        } else setResult(RESULT_CANCELED)
        finish()
    }
}
