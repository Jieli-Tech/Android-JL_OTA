package com.jieli.otasdk.util

import android.Manifest
import android.content.Context
import android.location.LocationManager
import android.os.Build
import permissions.dispatcher.PermissionUtils

/**
 * PermissionUtil
 * @author zqjasonZhong
 * @since 2024/8/12
 * @email zhongzhuocheng@zh-jieli.com
 * @desc 权限工具类
 */
object PermissionUtil {

    /**
     * 局域网权限（Android 17/API 37 新增）
     *
     * 用字符串而不是 `Manifest.permission.ACCESS_LOCAL_NETWORK`：低版本 compileSdk
     * 或旧 IDE 缓存下也能编译，运行时再由 [hasLocalNetworkPermission] 按版本短路。
     */
    const val PERMISSION_ACCESS_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"

    /**
     * Android 17 的 API 级别
     */
    private const val SDK_INT_ANDROID_17 = 37

    /**
     * 应用是否具有位置权限
     *
     * Android 12 (API 31) 起 `BLUETOOTH_SCAN` 已在库清单中声明 `neverForLocation`，
     * BLE 扫描不再依赖位置权限；位置权限只在 Android 11 及以下必需（清单里也配了
     * `maxSdkVersion=30`）。这里按版本直接放行，调用方不必再逐个判断。
     *
     * @param context Context 上下文
     * @return Boolean 结果
     */
    fun hasLocationPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) return true
        return PermissionUtils.hasSelfPermissions(context, Manifest.permission.ACCESS_FINE_LOCATION)
    }

    /**
     * 是否授予蓝牙连接权限
     *
     * @param context Context 上下文
     * @return Boolean 结果
     */
    fun hasBluetoothConnectPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PermissionUtils.hasSelfPermissions(context, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            return true
        }
    }

    /**
     * 是否授予蓝牙扫描权限
     *
     * @param context Context 上下文
     * @return Boolean 结果
     */
    fun hasBluetoothScanPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PermissionUtils.hasSelfPermissions(context, Manifest.permission.BLUETOOTH_SCAN)
        } else {
            return true
        }
    }

    /**
     * 是否授予蓝牙权限
     *
     * @param context Context 上下文
     * @return Boolean 结果
     */
    fun hasBluetoothPermission(context: Context): Boolean {
        return hasBluetoothScanPermission(context) && hasBluetoothConnectPermission(context)
    }

    /**
     * 是否授予局域网权限
     *
     * Android 17 (API 37) 起，「接受局域网入站连接」也需要该权限；低版本没有这个概念，
     * 直接视为已授权，调用方不必再按版本分支。
     *
     * @param context Context 上下文
     * @return Boolean 结果
     */
    fun hasLocalNetworkPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < SDK_INT_ANDROID_17) return true
        return PermissionUtils.hasSelfPermissions(context, PERMISSION_ACCESS_LOCAL_NETWORK)
    }

    /**
     * 手机系统是否开启位置服务
     *
     * 同 [hasLocationPermission]：Android 12 (API 31) 起 BLE 扫描（`neverForLocation`）
     * 不依赖定位服务，31+ 直接返回 true；该判断只对 Android 11 及以下有意义。
     *
     * @param context Context 上下文
     * @return Boolean 结果
     */
    fun isLocationServiceEnabled(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) return true
        val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        return locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)
                || locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
    }

    /**
     * 应用是否具有读取外部存储器权限
     *
     * @param context Context 上下文
     * @return Boolean 结果
     */
    fun hasReadStoragePermission(context: Context): Boolean {
        return PermissionUtils.hasSelfPermissions(
            context,
            Manifest.permission.READ_EXTERNAL_STORAGE
        )
    }

    /**
     * 应用是否具有写入外部存储器权限
     *
     * @param context Context 上下文
     * @return Boolean 结果
     */
    fun hasWriteStoragePermission(context: Context): Boolean {
        return PermissionUtils.hasSelfPermissions(
            context,
            Manifest.permission.WRITE_EXTERNAL_STORAGE
        )
    }
}