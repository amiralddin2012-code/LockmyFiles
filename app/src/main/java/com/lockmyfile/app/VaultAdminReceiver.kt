package com.lockmyfile.app

import android.app.admin.DeviceAdminReceiver

/**
 * Required only when LockMyFile is provisioned as the device owner by an administrator.
 * Ordinary user-installed apps cannot prevent their own uninstall.
 */
class VaultAdminReceiver : DeviceAdminReceiver()
