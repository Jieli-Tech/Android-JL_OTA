package com.jieli.otasdk.tool.bluetooth

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothProfile
import android.os.Build
import com.jieli.jl_bt_ota.constant.BluetoothConstant
import com.jieli.jl_bt_ota.constant.JL_Constant
import com.jieli.jl_bt_ota.util.BluetoothUtil
import com.jieli.jl_bt_ota.util.CHexConver
import com.jieli.jl_bt_ota.util.JL_Log
import com.jieli.jl_bt_ota.util.ParseDataUtil
import com.jieli.otasdk.data.constant.OtaConstant
import com.jieli.otasdk.tool.config.ConfigHelper
import com.jieli.otasdk.tool.ota.ble.BleManager
import com.jieli.otasdk.tool.ota.ble.interfaces.BleEventCallback
import com.jieli.otasdk.tool.ota.ble.model.BleConnectParam
import com.jieli.otasdk.tool.ota.ble.model.BleScanInfo
import com.jieli.otasdk.tool.ota.spp.SppManager
import com.jieli.otasdk.tool.ota.spp.interfaces.SppEventCallback
import com.jieli.otasdk.util.AppUtil
import com.jieli.otasdk.util.HarmonyUtils
import java.util.*

/**
 * @author zqjasonZhong
 * @since 2022/9/14
 * @email zhongzhuocheng@zh-jieli.com
 * @desc 蓝牙操作辅助类
 */
class BluetoothHelper {

    private val configHelper = ConfigHelper.getInstance()
    private val bleManager = BleManager.getInstance()!!
    private val sppManager = SppManager.getInstance()!!
    private val btEventCbHelper = BTEventCbHelper()

    /**
     * 强制升级(loader)设备地址集合
     *
     * loader设备只支持BLE连接，连接时不能按配置的SPP方式处理
     */
    private val mandatoryUpgradeAddresses = mutableSetOf<String>()

    companion object {

        const val TAG: String = "BluetoothHelper"

        @Volatile
        private var instance: BluetoothHelper? = null

        fun getInstance(): BluetoothHelper = instance ?: synchronized(this) {
            instance ?: BluetoothHelper().also { instance = it }
        }
    }

    private val bleEventCallback = object : BleEventCallback() {

        override fun onAdapterChange(bEnabled: Boolean) {
            btEventCbHelper.onAdapterChange(bEnabled)
        }

        override fun onDiscoveryBleChange(bStart: Boolean) {
            btEventCbHelper.onDiscoveryChange(bStart, OtaConstant.PROTOCOL_BLE)
        }

        override fun onDiscoveryBle(device: BluetoothDevice?, bleScanMessage: BleScanInfo?) {
            if (null == device) return
            //非BLE通讯方式下，BLE搜索只用于发现强制升级(loader)设备，其余BLE设备不展示
            if (!configHelper.isBleWay()) {
                if (!isMandatoryUpgradeDevice(bleScanMessage)) return
                mandatoryUpgradeAddresses.add(device.address)
            }
            btEventCbHelper.onDiscovery(device, bleScanMessage)
        }

        override fun onBleConnection(device: BluetoothDevice?, status: Int) {
            btEventCbHelper.onDeviceConnection(device, OtaConstant.PROTOCOL_BLE, status)
        }

        override fun onBleDataNotification(
            device: BluetoothDevice?,
            serviceUuid: UUID?,
            characteristicsUuid: UUID?,
            data: ByteArray?
        ) {
            btEventCbHelper.onReceiveData(
                device,
                OtaConstant.PROTOCOL_BLE,
                characteristicsUuid,
                data
            )
        }

        override fun onBleDataBlockChanged(device: BluetoothDevice?, block: Int, status: Int) {
            btEventCbHelper.onBleMtuChange(device, block, status)
        }
    }

    private val sppEventCallback = object : SppEventCallback() {

        override fun onAdapterChange(bEnabled: Boolean) {
            btEventCbHelper.onAdapterChange(bEnabled)
        }

        override fun onDiscoveryDeviceChange(bStart: Boolean) {
            btEventCbHelper.onDiscoveryChange(bStart, OtaConstant.PROTOCOL_SPP)
        }

        override fun onDiscoveryDevice(device: BluetoothDevice?, rssi: Int) {
            btEventCbHelper.onDiscovery(device, BleScanInfo().setRssi(rssi))
        }

        override fun onSppConnection(device: BluetoothDevice?, uuid: UUID?, status: Int) {
            if (status == BluetoothProfile.STATE_CONNECTED && configHelper.isUseMultiSppChannel()
                && UUID.fromString(configHelper.getCustomSppChannel()) != uuid
            ) {
                JL_Log.i(TAG, "onSppConnection", "skip custom uuid = $uuid")
                return
            }
            JL_Log.d(
                TAG, "onSppConnection",
                "device : ${printDeviceInfo(device)}, uuid = $uuid, status = $status"
            )
            btEventCbHelper.onDeviceConnection(device, OtaConstant.PROTOCOL_SPP, status)
        }

        override fun onReceiveSppData(device: BluetoothDevice?, uuid: UUID?, data: ByteArray?) {
            btEventCbHelper.onReceiveData(device, OtaConstant.PROTOCOL_SPP, uuid, data)
        }
    }

    init {
//        if (configHelper.isBleWay()) {
        bleManager.registerBleEventCallback(bleEventCallback)
//        } else {
        sppManager.registerSppEventCallback(sppEventCallback)
//        }
    }

    fun destroy() {
        bleManager.unregisterBleEventCallback(bleEventCallback)
        bleManager.destroy()
        sppManager.unregisterSppEventCallback(sppEventCallback)
        sppManager.release()
        btEventCbHelper.release()
        mandatoryUpgradeAddresses.clear()
        instance = null
    }

    fun registerCallback(callback: OnBTEventCallback) {
        btEventCbHelper.registerCallback(callback)
    }

    fun unregisterCallback(callback: OnBTEventCallback) {
        btEventCbHelper.unregisterCallback(callback)
    }

    fun isConnected(): Boolean {
        return getConnectedDevice() != null
    }

    /**
     * 实际使用的连接方式是否为SPP
     *
     * GATT Over BR/EDR 在不支持该连接方式的系统（纯血鸿蒙、Android 9以下）会回退为SPP
     */
    fun isSppConnection(): Boolean = when (configHelper.getConnectWay()) {
        BluetoothConstant.PROTOCOL_TYPE_SPP -> true
        BluetoothConstant.PROTOCOL_TYPE_GATT_OVER_BR_EDR -> isGattOverBrEdrSppFallback()
        else -> false
    }

    fun isDeviceConnected(device: BluetoothDevice?): Boolean {
        return BluetoothUtil.deviceEquals(getConnectedDevice(), device)
    }

    fun isScanning(): Boolean = sppManager.isScanning || bleManager.isBleScanning

    fun isConnecting(): Boolean = sppManager.isSppConnecting || bleManager.isConnecting

    fun getConnectedDevice(): BluetoothDevice? {
        //配置对应的连接方式优先，另一种方式兜底（兼容配置与实际连接方式不一致的情况）
        return if (isSppConnection()) {
            sppManager.connectedSppDevice ?: bleManager.connectedBtDevice
        } else {
            bleManager.connectedBtDevice ?: sppManager.connectedSppDevice
        }
    }

    fun getConnectingDevice(): BluetoothDevice? {
        return if (isSppConnection()) {
            sppManager.connectingSppDevice ?: bleManager.connectingDevice
        } else {
            bleManager.connectingDevice ?: sppManager.connectingSppDevice
        }
    }

    fun getConnectedGatt(device: BluetoothDevice? = getConnectedDevice()): BluetoothGatt? {
        return bleManager.getConnectedBtGatt(device)
    }

    fun getBleMtu(device: BluetoothDevice? = getConnectedDevice()): Int {
        //非BLE连接（如SPP）使用协议最大MTU
        return if (bleManager.isConnectedDevice(device)) {
            bleManager.getBleMtu(device)
        } else {
            BluetoothConstant.BLE_MTU_MAX
        }
    }

    fun startScan(timeout: Long): Boolean {
        if (configHelper.isBleWay()) {
            return bleManager.startLeScan(timeout)
        }
        //SPP方式下设备进入loader后只广播BLE，需要同时搜索经典蓝牙与BLE设备，
        //BLE搜索结果在onDiscoveryBle中过滤，只保留强制升级设备
        mandatoryUpgradeAddresses.clear()
        val bleRet = bleManager.startLeScan(timeout)
        val sppRet = sppManager.startDeviceScan(timeout)
        JL_Log.i(TAG, "startScan", "scan classic : $sppRet, scan ble : $bleRet, timeout : $timeout")
        return bleRet || sppRet
    }

    fun stopScan() {
        if(bleManager.isBleScanning){
            bleManager.stopLeScan()
        }
        if(sppManager.isScanning){
            sppManager.stopDeviceScan()
        }
    }

    fun connectDevice(device: BluetoothDevice?): Boolean {
        if (null == device) return false
        //强制升级(loader)设备只支持BLE连接
        if (mandatoryUpgradeAddresses.contains(device.address)) {
            JL_Log.i(TAG, "connectDevice", "loader device, connect by BLE. device : ${printDeviceInfo(device)}")
            return bleManager.connectBleDevice(device)
        }
        return when (configHelper.getConnectWay()) {
            BluetoothConstant.PROTOCOL_TYPE_SPP -> sppManager.connectSpp(device)
            BluetoothConstant.PROTOCOL_TYPE_GATT_OVER_BR_EDR -> {
                val isHarmonyOSNext: Boolean = HarmonyUtils.isHarmonyOSNext() //是否纯血鸿蒙系统，可能不准确
                val isAndroid9System =
                    Build.VERSION.SDK_INT <= Build.VERSION_CODES.P //是否Android 9以下系统
                JL_Log.d(
                    TAG,
                    "connectDevice",
                    "device : ${printDeviceInfo(device)}, isHarmonyOSNext : $isHarmonyOSNext, isAndroid9System : $isAndroid9System"
                )
                if (isGattOverBrEdrSppFallback()) { //不支持Gatt Over BR/EDR，回退为SPP
                    sppManager.connectSpp(device)
                } else {
                    bleManager.connectBleDevice(
                        device, BleConnectParam()
                            .setRequestMtu(BluetoothConstant.BLE_MTU_MAX)
                            .setTransport(BleConnectParam.TRANSPORT_BREDR)
                    )
                }
            }

            else -> bleManager.connectBleDevice(device)
        }
    }

    fun disconnectDevice(device: BluetoothDevice?) {
        if(bleManager.isConnectedDevice(device)){
            bleManager.disconnectBleDevice(device)
        }
        if(sppManager.isSppConnected(device)){
            sppManager.disconnectSpp(device, null)
        }
    }

    fun connectBleDevice(device: BluetoothDevice?): Boolean =
        bleManager.connectBleDevice(device)

    fun reconnectDevice(address: String?, isUseNewAdv: Boolean) {
        // 目前回连loader只支持BLE方式，SPP方式暂不处理
        bleManager.reconnectDevice(address, isUseNewAdv)
    }

    fun writeDataToDevice(bluetoothDevice: BluetoothDevice?, byteArray: ByteArray?): Boolean {
        if (null == bluetoothDevice || null == byteArray || byteArray.isEmpty()) return false
        if (bleManager.isConnectedDevice(bluetoothDevice)) {//目前连接的设备是ble
            bleManager.writeDataByBleAsync(
                bluetoothDevice,
                BleManager.BLE_UUID_SERVICE,
                BleManager.BLE_UUID_WRITE,
                byteArray
            ) { device, _, _, result, data ->
                JL_Log.d(
                    TAG, "writeDataByBleAsync",
                    "device : ${printDeviceInfo(device)}, result : $result,\n" +
                            "data : [${CHexConver.byte2HexStr(data)}]"
                )
            }
            return true
        }
        if (sppManager.isSppConnected(bluetoothDevice)) {//目前连接的设备是Spp
            sppManager.writeDataToSppAsync(
                bluetoothDevice,
                SppManager.UUID_SPP,
                byteArray
            ) { device, sppUUID, result, data ->
                JL_Log.d(
                    TAG,
                    "writeDataToSppAsync",
                    "device : ${printDeviceInfo(device)}, uuid : $sppUUID, result : $result," +
                            "\ndata : ${CHexConver.byte2HexStr(data)}"
                )
            }
            return true
        }
        return false
    }

    /**
     * GATT Over BR/EDR 连接方式是否需要回退为SPP
     *
     * 纯血鸿蒙、Android 9以下系统不支持Gatt Over BR/EDR
     */
    private fun isGattOverBrEdrSppFallback(): Boolean {
        val isHarmonyOSNext: Boolean = HarmonyUtils.isHarmonyOSNext() //是否纯血鸿蒙系统，可能不准确
        val isAndroid9System = Build.VERSION.SDK_INT <= Build.VERSION_CODES.P //是否Android 9以下系统
        return isHarmonyOSNext || isAndroid9System
    }

    /**
     * 是否为强制升级设备
     *
     * 设备进入loader后只广播BLE且只支持BLE连接，需要通过OTA广播标识([JL_Constant.OTA_IDENTIFY])解析
     */
    private fun isMandatoryUpgradeDevice(bleScanMessage: BleScanInfo?): Boolean {
        val advData = bleScanMessage?.rawData ?: return false
        if (advData.isEmpty()) return false
        return try {
            ParseDataUtil.parseOTAFlagFilterWithBroad(advData, JL_Constant.OTA_IDENTIFY)?.isOTA == true
        } catch (e: Exception) {
            JL_Log.w(TAG, "isMandatoryUpgradeDevice", "parse adv data failed. ${e.message}")
            false
        }
    }

    private fun printDeviceInfo(device: BluetoothDevice?): String? {
        return AppUtil.printBtDeviceInfo(device)
    }

}