package com.jieli.otasdk.tool.ota

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.le.ScanSettings
import android.content.Context
import com.jieli.jl_bt_ota.constant.BluetoothConstant
import com.jieli.jl_bt_ota.constant.StateCode
import com.jieli.jl_bt_ota.impl.BluetoothOTAManager
import com.jieli.jl_bt_ota.interfaces.BtEventCallback
import com.jieli.jl_bt_ota.interfaces.IActionCallback
import com.jieli.jl_bt_ota.model.BluetoothOTAConfigure
import com.jieli.jl_bt_ota.model.base.BaseError
import com.jieli.jl_bt_ota.model.ble.BleConnectParam
import com.jieli.jl_bt_ota.model.device.IrkMessage
import com.jieli.jl_bt_ota.util.BluetoothUtil
import com.jieli.jl_bt_ota.util.CHexConver
import com.jieli.jl_bt_ota.util.JL_Log
import com.jieli.jl_bt_ota.util.RpaUtil
import com.jieli.otasdk.data.constant.OtaConstant
import com.jieli.otasdk.tool.bluetooth.BluetoothHelper
import com.jieli.otasdk.tool.bluetooth.OnBTEventCallback
import com.jieli.otasdk.tool.config.ConfigHelper
import com.jieli.otasdk.tool.ota.ble.BleManager
import com.jieli.otasdk.tool.ota.spp.SppManager
import com.jieli.otasdk.util.AppUtil
import java.util.UUID

/**
 * 用于RCSP的第三方SDK接入OTA流程
 */
class OTAManager(context: Context) : BluetoothOTAManager(context) {

    private val configHelper = ConfigHelper.getInstance()
    private val bluetoothHelper = BluetoothHelper.getInstance()

    private val btEventCallback = object : OnBTEventCallback() {

        override fun onDeviceConnection(device: BluetoothDevice?, way: Int, status: Int) {
            super.onDeviceConnection(device, way, status)
            val connectionState = AppUtil.changeConnectStatus(status)
            JL_Log.i(
                TAG, "onDeviceConnection", "device : ${printDeviceInfo(device)}, way = $way, " +
                        "status ：$status, change status : $connectionState"
            )
            onBtDeviceConnection(device, connectionState)
        }

        override fun onReceiveData(
            device: BluetoothDevice?, way: Int, uuid: UUID?, data: ByteArray?
        ) {
            super.onReceiveData(device, way, uuid, data)
            JL_Log.d(
                TAG, "onReceiveData",
                "device : ${printDeviceInfo(device)}, way = $way," +
                        "\nuuid = $uuid, data ：${CHexConver.byte2HexStr(data)}"
            )
            if (way == OtaConstant.PROTOCOL_SPP && SppManager.UUID_SPP != uuid) {
                JL_Log.d(TAG, "onReceiveData", "skip spec")
                return
            }
            onReceiveDeviceData(device, data)
        }

        override fun onBleMtuChange(device: BluetoothDevice?, mtu: Int, status: Int) {
            super.onBleMtuChange(device, mtu, status)
            onMtuChanged(bluetoothHelper.getConnectedGatt(device), mtu, status)
        }

    }

    private val btCallback = object : BtEventCallback() {

        override fun onConnection(device: BluetoothDevice?, status: Int) {
            if (null == device) return
            if (status == StateCode.CONNECTION_OK) { //OTA库初始化成功
                if (isOTA) return //正在升级中，不处理
                tryToSyncIrkMessage(device)
            }
        }

        override fun onIrkMessage(device: BluetoothDevice?, irkMessage: IrkMessage?) {
            if (null == device || null == irkMessage) return
            getDeviceInfo(device)?.let { deviceInfo ->
                //记录设备的IRK信息
                BleManager.getInstance().setIrkMessage(deviceInfo.edrAddr, irkMessage)
            }
        }
    }

    init {
        val bluetoothOption = BluetoothOTAConfigure()
        //选择通讯方式（以实际连接方式为准：GATT Over BR/EDR 在纯血鸿蒙等系统会回退为SPP）
        bluetoothOption.priority = if (bluetoothHelper.isSppConnection()) {
            BluetoothOTAConfigure.PREFER_SPP
        } else {
            BluetoothOTAConfigure.PREFER_BLE
        }
        //是否需要自定义回连方式(默认不需要，如需要自定义回连方式，需要客户自行实现)
        bluetoothOption.isUseReconnect =
            (configHelper.isUseCustomReConnectWay() && configHelper.isHidDevice())
        //是否启用设备认证流程(与固件工程师确认)
        bluetoothOption.isUseAuthDevice = configHelper.isUseDeviceAuth()
        //设置BLE的MTU
        bluetoothOption.mtu = BluetoothConstant.BLE_MTU_MIN
        //是否需要改变BLE的MTU
        bluetoothOption.isNeedChangeMtu = false
        //是否启用杰理服务器(暂时不支持)
        bluetoothOption.isUseJLServer = false
        //设置回连搜索设备模式 -- 设置为高性能模式，只能在应用前台使用
        bluetoothOption.bleScanMode = ScanSettings.SCAN_MODE_LOW_LATENCY
        //设置开启库内自动回连设备
        bluetoothOption.bleConnectParam = BleConnectParam()

        //配置OTA参数
        configure(bluetoothOption)
        registerBluetoothCallback(btCallback)
        bluetoothHelper.registerCallback(btEventCallback)
        if (bluetoothHelper.isConnected()) {
            bluetoothHelper.getConnectedDevice()?.let { connectedDevice ->
                onBtDeviceConnection(connectedDevice, StateCode.CONNECTION_OK)
                if (configHelper.isBleWay()) {
                    onMtuChanged(
                        bluetoothHelper.getConnectedGatt(connectedDevice),
                        bluetoothHelper.getBleMtu() + 3,
                        BluetoothGatt.GATT_SUCCESS
                    )
                }
            }

        }
    }


    override fun getConnectedDevice(): BluetoothDevice? = bluetoothHelper.getConnectedDevice()

    override fun getConnectedBluetoothGatt(): BluetoothGatt? =
        bluetoothHelper.getConnectedGatt(getConnectedDevice())

    override fun connectBluetoothDevice(bluetoothDevice: BluetoothDevice?) {
        //仅仅作为回连设备，回连设备现在仅支持BLE
        //因为使用库内自动回连机制，所以连接设备接口可以不实现
        /*val result: Boolean = bluetoothHelper.connectBleDevice(bluetoothDevice)
        if (!result) {
            onBtDeviceConnection(bluetoothDevice, StateCode.CONNECTION_FAILED)
        }*/
    }

    override fun disconnectBluetoothDevice(bluetoothDevice: BluetoothDevice?) {
        bluetoothHelper.disconnectDevice(bluetoothDevice)
    }

    override fun sendDataToDevice(bluetoothDevice: BluetoothDevice?, bytes: ByteArray?): Boolean {
        JL_Log.d(
            TAG, "sendDataToDevice", "device : ${printDeviceInfo(bluetoothDevice)}\n"
                    + "data = [${CHexConver.byte2HexStr(bytes)}]"
        )
        return bluetoothHelper.writeDataToDevice(bluetoothDevice, bytes)
    }

    override fun release() {
        super.release()
        unregisterBluetoothCallback(btCallback)
        bluetoothHelper.unregisterCallback(btEventCallback)
    }

    fun setReconnectAddr(addr: String?) {
//        setReconnectAddress(addr)
    }

    private fun printDeviceInfo(device: BluetoothDevice?): String? {
        return BluetoothUtil.printBtDeviceInfo(context, device)
    }

    private fun tryToSyncIrkMessage(device: BluetoothDevice?) {
        val deviceInfo = getDeviceInfo(device) ?: return //没有设备信息不处理
        if (deviceInfo.isMandatoryUpgrade) return //强制升级的设备不处理
        val bleAddress = deviceInfo.bleAddr
        val classicAddress = deviceInfo.edrAddr
        BleManager.getInstance().setAddressMapping(bleAddress, classicAddress)
        if (!RpaUtil.isResolvablePrivateAddress(bleAddress)) return //非可解析地址不处理
        val irkMessage = BleManager.getInstance().getIrkMessageByBle(bleAddress)
        if (null == irkMessage || irkMessage.irkValue == null || irkMessage.irkValue.isEmpty()) {
            syncIrkMessage(object : IActionCallback<IrkMessage> {
                override fun onSuccess(message: IrkMessage?) {
                    JL_Log.d(TAG, "syncIrkMessage", "$message")
                }

                override fun onError(error: BaseError?) {

                }
            })
        }
    }

}
