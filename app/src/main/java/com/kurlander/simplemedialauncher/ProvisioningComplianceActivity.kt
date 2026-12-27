package com.kurlander.simplemedialauncher

import android.app.Activity
import android.app.AlertDialog
import android.app.admin.DevicePolicyManager
import android.os.Bundle

class ProvisioningComplianceActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val owner = getSystemService(DevicePolicyManager::class.java).isDeviceOwnerApp(packageName)
        // A development enrollment must never imply that user-facing protection is ready.
        if (!BuildConfig.DEBUG || !owner) {
            setResult(RESULT_CANCELED)
            finish()
            return
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.setup_title)
            .setMessage(R.string.setup_notice)
            .setCancelable(false)
            .setPositiveButton(R.string.finish_setup) { _, _ ->
                setResult(RESULT_OK)
                finish()
            }.show()
    }
}
