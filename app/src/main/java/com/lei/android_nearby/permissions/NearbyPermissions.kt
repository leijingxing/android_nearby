package com.lei.android_nearby.permissions

import android.Manifest
import android.os.Build

object NearbyPermissions {
    // 返回当前系统版本所需的运行时权限列表
    fun runtimePermissions(): List<String> {
        return buildList {
            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> {
                    add(Manifest.permission.BLUETOOTH_SCAN)
                    add(Manifest.permission.BLUETOOTH_ADVERTISE)
                    add(Manifest.permission.BLUETOOTH_CONNECT)
                    add(Manifest.permission.NEARBY_WIFI_DEVICES)
                    add(Manifest.permission.POST_NOTIFICATIONS)
                }
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
                    add(Manifest.permission.BLUETOOTH_SCAN)
                    add(Manifest.permission.BLUETOOTH_ADVERTISE)
                    add(Manifest.permission.BLUETOOTH_CONNECT)
                }
                else -> {
                    add(Manifest.permission.ACCESS_FINE_LOCATION)
                }
            }
        }
    }

    // Android 11 及以下需要用户打开系统定位开关
    fun needsLocationToggle(): Boolean {
        return Build.VERSION.SDK_INT <= Build.VERSION_CODES.R
    }

    // Android 13 及以上需要通知权限
    fun needsNotificationPermission(): Boolean {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    }
}
