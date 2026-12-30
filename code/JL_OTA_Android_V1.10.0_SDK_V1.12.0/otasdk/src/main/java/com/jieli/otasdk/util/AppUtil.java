package com.jieli.otasdk.util;

import android.Manifest;
import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Environment;
import android.os.ParcelUuid;
import android.text.TextUtils;

import androidx.core.app.ActivityCompat;

import com.jieli.jl_bt_ota.constant.StateCode;
import com.jieli.jl_bt_ota.util.BluetoothUtil;
import com.jieli.jl_bt_ota.util.CHexConver;
import com.jieli.jl_bt_ota.util.JL_Log;
import com.jieli.jl_bt_ota.util.UuidUtil;
import com.jieli.otasdk.MainApplication;

import java.io.File;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * @author zqjasonZhong
 * @since 2020/7/16
 */
public class AppUtil {

    // 日志分隔符
    private static final String SEPARATOR = repeatString("═", 50);
    private static final String SUB_SEPARATOR = repeatString("─", 40);
    private static final String ITEM_PREFIX = "├── ";
    private static final String LAST_ITEM_PREFIX = "└── ";
    private static final String NESTED_ITEM_PREFIX = "│   ├── ";
    private static final String NESTED_LAST_ITEM_PREFIX = "│   └── ";
    private static final String DEEP_NESTED_PREFIX = "│   │   ├── ";
    private static final String DEEP_NESTED_LAST_PREFIX = "│   │   └── ";


    /**
     * 是否具有读取位置权限
     *
     * Android 12 (API 31) 起 `BLUETOOTH_SCAN` 已声明 neverForLocation，BLE 扫描不再依赖
     * 位置权限（清单里的位置权限也配了 maxSdkVersion=30）；这里直接放行，否则新装的
     * Android 12+ 设备上拿不到位置权限，BLE 搜索会被这里直接拦掉。
     *
     * @param context 上下文
     * @return 结果
     */
    public static boolean isHasLocationPermission(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) return true;
        return isHasPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION)
                || isHasPermission(context, Manifest.permission.ACCESS_FINE_LOCATION);
    }

    /**
     * 是否具有读写存储器权限
     *
     * @param context 上下文
     * @return 结果
     */
    public static boolean isHasStoragePermission(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return isHasPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE);
        }
        return isHasPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                && isHasPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE);
    }

    /**
     * 检测是否具有蓝牙连接权限
     *
     * @param context 上下文
     * @return 结果
     */
    public static boolean checkHasConnectPermission(Context context) {
        if (Build.VERSION.SDK_INT >= 31) {
            return isHasPermission(context, "android.permission.BLUETOOTH_CONNECT");
        }
        return true;
    }

    /**
     * 检测是否具有蓝牙连接权限
     *
     * @param context 上下文
     * @return 结果
     */
    public static boolean checkHasScanPermission(Context context) {
        if (Build.VERSION.SDK_INT >= 31) {
            return isHasPermission(context, "android.permission.BLUETOOTH_SCAN");
        }
        return true;
    }

    /**
     * 是否具有指定权限
     *
     * @param context    上下文
     * @param permission 权限
     *                   <p>参考{@link Manifest.permission}</p>
     * @return 结果
     */
    public static boolean isHasPermission(Context context, String permission) {
        return context != null && ActivityCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED;
    }

    private static long lastClickTime = 0;
    private final static long DOUBLE_CLICK_INTERVAL = 2000; //2 s

    public static boolean isFastDoubleClick() {
        return isFastDoubleClick(DOUBLE_CLICK_INTERVAL);
    }

    public static boolean isFastDoubleClick(long interval) {
        boolean isDoubleClick = false;
        long currentTime = new Date().getTime();
        if (currentTime - lastClickTime <= interval) {
            isDoubleClick = true;
        }
        lastClickTime = currentTime;
        return isDoubleClick;
    }

    private static int clickCount = 0;

    public static int isFastContinuousClick() {
        return isFastContinuousClick(DOUBLE_CLICK_INTERVAL);
    }

    public static int isFastContinuousClick(long interval) {
        long currentTime = new Date().getTime();
        if (currentTime - lastClickTime <= interval) {
            clickCount++;
        } else {//点击时长与上一次不连贯
            clickCount = 1;
        }
        lastClickTime = currentTime;
        return clickCount;
    }

    private static long theLastClickTime = 0;
    private static int theClickCount = 0;

    public static boolean isFastContinuousClick(long interval, int times) {
        long currentTime = new Date().getTime();
        if (currentTime - theLastClickTime <= interval) {
            theClickCount++;
        } else {//点击时长与上一次不连贯
            theClickCount = 1;
        }
        theLastClickTime = currentTime;
        boolean state = theClickCount == times;
        if (state) {
            theLastClickTime = 0;
            theClickCount = 0;
        }
        return state;
    }

    @SuppressLint("MissingPermission")
    public static boolean enableBluetooth(Context context) {
        if (!checkHasConnectPermission(context)) return false;
        BluetoothAdapter bluetoothAdapter = BluetoothAdapter.getDefaultAdapter();
        if (null == bluetoothAdapter) return false;
        boolean ret = bluetoothAdapter.isEnabled();
        if (!ret) {
            ret = bluetoothAdapter.enable();
        }
        return ret;
    }

    /**
     * 清除BLE设备的缓存数据
     *
     * <p>注意：使用时机：设备断开之后回收资源之前</p>
     *
     * @param bluetoothGatt 蓝牙Gatt控制对象
     * @return 结果
     */
    @SuppressLint("MissingPermission")
    public static boolean refreshBleDeviceCache(Context context, BluetoothGatt bluetoothGatt) {
        if (bluetoothGatt == null || !checkHasConnectPermission(context)) return false;
        try {
            Class<?> bluetoothGattClazz = bluetoothGatt.getClass();
            Method refreshMethod = bluetoothGattClazz.getMethod("refresh");
            return refreshMethod.invoke(bluetoothGatt) == Boolean.TRUE;
        } catch (Exception e) {
            e.printStackTrace();
        }
        return false;
    }

    @SuppressLint("MissingPermission")
    public static boolean deviceHasProfile(Context context, BluetoothDevice device, UUID uuid) {
        if (!BluetoothUtil.isBluetoothEnable() || null == device || null == uuid || TextUtils.isEmpty(uuid.toString())
                || !checkHasConnectPermission(context)) {
            return false;
        }
        ParcelUuid[] uuids = device.getUuids();
        if (uuids == null) return false;
        for (ParcelUuid uid : uuids) {
            if (uuid.toString().toLowerCase(Locale.getDefault()).equalsIgnoreCase(uid.toString())) {
                return true;
            }
        }
        return false;
    }

    /**
     * 获取设备名称
     *
     * @param context 上下文
     * @param device  设备
     * @return 设备名称
     */
    @SuppressLint("MissingPermission")
    public static String getDeviceName(Context context, BluetoothDevice device) {
        if (null == device || !checkHasConnectPermission(context)) return "N/A";
        String name = device.getName();
        if (TextUtils.isEmpty(name)) name = "N/A";
        return name;
    }

    /**
     * 获取设备类型
     *
     * @param context 上下文
     * @param device  设备
     * @return 设备类型
     */
    @SuppressLint("MissingPermission")
    public static int getDeviceType(Context context, BluetoothDevice device) {
        if (null == device || !checkHasConnectPermission(context))
            return BluetoothDevice.DEVICE_TYPE_UNKNOWN;
        return device.getType();
    }

    public static String printBtDeviceInfo(BluetoothDevice device) {
        return BluetoothUtil.printBtDeviceInfo(MainApplication.getInstance(), device);
    }

    /**
     * 打印BLE的GATT服务信息
     *
     * @param device BLE设备
     * @param gatt   GATT管理对象
     * @param status 状态
     */
    @SuppressLint("MissingPermission")
    public static void printBleGattServices(Context context, BluetoothDevice device, BluetoothGatt gatt, int status) {
        if (device == null || gatt == null || !checkHasConnectPermission(context) || !JL_Log.isIsLog()) {
            return;
        }
        String TAG = "ble";
        StringBuilder sb = new StringBuilder("\n");

        String deviceName = device.getName();
        String deviceAddress = device.getAddress();
        final List<BluetoothGattService> services = gatt.getServices();

        // 设备信息头部
        sb.append(SEPARATOR).append("\n");
        sb.append("  BLE Device Information").append("\n");
        sb.append(SEPARATOR).append("\n");
        sb.append("  Name:    ").append(deviceName != null ? deviceName : "Unknown").append("\n");
        sb.append("  Address: ").append(deviceAddress != null ? deviceAddress : "Unknown").append("\n");
        sb.append("  Services Count: ").append(services != null ? services.size() : 0).append("\n");
        sb.append("  Status:  ").append(status).append("\n");
        sb.append(SEPARATOR).append("\n");

        if (null != services) {
            // 遍历所有服务
            for (int serviceIndex = 0; serviceIndex < services.size(); serviceIndex++) {
                BluetoothGattService service = services.get(serviceIndex);
                if (null == service) continue;
                boolean isLastService = serviceIndex == services.size() - 1;
                String prefix = isLastService ? LAST_ITEM_PREFIX : ITEM_PREFIX;

//                sb.append("\n");
                sb.append(prefix).append("Service [").append(UuidUtil.read16BitUUID(service.getUuid())).append("]").append("\n");

                String continuation = isLastService ? "    " : "│   ";
                sb.append(continuation).append(SUB_SEPARATOR).append("\n");

                // 打印特征值
                List<BluetoothGattCharacteristic> characteristics = service.getCharacteristics();
                sb.append(continuation).append("  Characteristics Count: ").append(null == characteristics ? 0 : characteristics.size()).append("\n");
//                sb.append(continuation).append("\n");
                if (null == characteristics || characteristics.isEmpty()) continue;

                for (int charIndex = 0; charIndex < characteristics.size(); charIndex++) {
                    BluetoothGattCharacteristic characteristic = characteristics.get(charIndex);
                    if (null == characteristic) continue;
                    boolean isLastChar = charIndex == characteristics.size() - 1;
                    String charPrefix = isLastChar ? (continuation + NESTED_LAST_ITEM_PREFIX) : (continuation + NESTED_ITEM_PREFIX);
                    String charContinuation = continuation + "│   " + "│   ";

                    String properties = formatProperties(characteristic.getProperties());
                    sb.append(charPrefix).append("Characteristic [").append(UuidUtil.read16BitUUID(characteristic.getUuid())).append("]").append("\n");
                    sb.append(charContinuation).append("   Properties: ").append(properties).append("\n");

                    // 打印描述符
                    List<BluetoothGattDescriptor> descriptors = characteristic.getDescriptors();
                    sb.append(charContinuation).append("   Descriptors Count: ").append(null == descriptors ? 0 : descriptors.size()).append("\n");
                    if (null == descriptors || descriptors.isEmpty()) continue;
                    for (int descIndex = 0; descIndex < descriptors.size(); descIndex++) {
                        BluetoothGattDescriptor descriptor = descriptors.get(descIndex);
                        if (null == descriptor) continue;
                        boolean isLastDesc = descIndex == descriptors.size() - 1;
                        String descPrefix = isLastDesc ? (continuation + DEEP_NESTED_LAST_PREFIX) : (continuation + DEEP_NESTED_PREFIX);
                        String descContinuation = charContinuation + "│   ";
                        String valueStr = formatDescriptorValue(descriptor.getValue());
                        sb.append(descPrefix).append("Descriptor [").append(UuidUtil.read16BitUUID(descriptor.getUuid())).append("]").append("\n");
                        sb.append(descContinuation).append("   Value: ").append(valueStr).append("\n");
                    }

                    if (!isLastChar) {
                        sb.append(continuation).append("\n");
                    }
                }
            }
        }

        sb.append("\n");
        sb.append(SEPARATOR).append("\n");
        sb.append("End of BLE Services").append("\n");
        sb.append(SEPARATOR).append("\n");
        JL_Log.d(TAG, "printBleGattServices", sb.toString());
    }

    /**
     * 转换成OTA库的连接状态
     *
     * @param status 连接状态
     * @return 库的连接状态
     */
    public static int changeConnectStatus(int status) {
        int changeStatus = StateCode.CONNECTION_DISCONNECT;
        switch (status) {
            case BluetoothProfile.STATE_CONNECTED: {
                changeStatus = StateCode.CONNECTION_OK;
                break;
            }
            case BluetoothProfile.STATE_CONNECTING: {
                changeStatus = StateCode.CONNECTION_CONNECTING;
                break;
            }
        }
        return changeStatus;
    }

    /**
     * 创建文件路径
     *
     * @param context  上下文
     * @param dirNames 文件夹名
     * @return 路径
     */
    public static String createFilePath(Context context, String... dirNames) {
        //统一走 FileUtil：外部存储不可用时退回内部，避免这里再各写一份 getExternalFilesDir
        return FileUtil.INSTANCE.createFilePath(context, dirNames);
    }

    /**
     * 在根目录的Download文件夹创建文件
     */
    public static String createDownloadFolderFilePath(Context context, String... dirNames) {
        String TAG = "TEST";

        File downloadFile = Environment.getExternalStorageDirectory();
        String filePath = downloadFile.getAbsolutePath() + File.separator + Environment.DIRECTORY_DOWNLOADS + File.separator + "JieLiOTA" + File.separator + "upgrade";
        File file = new File(filePath);
        if (!file.exists()) {
            if (!file.mkdirs()) {
                JL_Log.w("jieli", "create dir failed. filePath = " + filePath);
            }
        }
//        Log.d(TAG, "createDownloadFolderFilePath: file: " + file+" exists: "+file.exists());
//        if (file == null || !file.exists()) return null;
//        StringBuilder filePath = new StringBuilder(file.getPath());
//        if (filePath.toString().endsWith("/")) {
//            filePath = new StringBuilder(filePath.substring(0, filePath.lastIndexOf("/")));
//        }
//        for (String dirName : dirNames) {
//            filePath.append("/").append(dirName);
//            file = new File(filePath.toString());
//            Log.d(TAG, "createDownloadFolderFilePath: file:文件存在? exists : "+file.exists()+" isFile:"+file.isFile());
//            if (!file.exists() || file.isFile()) {//文件不存在
//                Log.d(TAG, "createDownloadFolderFilePath: file:文件不存在 ");
//                if (!file.mkdirs()) {
//                    JL_Log.w("jieli", "create dir failed. filePath = " + filePath);
//                    break;
//                }else {
//                    file.setReadable(true,false);
//                    file.setWritable(true,false);
//                    file.setExecutable(true,false);
//                }
//            }
//        }
        return filePath.toString();
    }

    /**
     * 从文件路径中获取文件名
     *
     * @param filePath 文件路径
     * @return 文件名
     */
    public static String getFileNameByPath(String filePath) {
        if (TextUtils.isEmpty(filePath)) return filePath;
        if (!filePath.contains("/")) return filePath;
        return filePath.substring(filePath.lastIndexOf("/") + 1);
    }

    private static boolean checkExistProperty(int properties, int property) {
        return (properties & property) == property;
    }

    private static String formatProperties(int properties) {
        List<String> list = new ArrayList<>();
        if (checkExistProperty(properties, BluetoothGattCharacteristic.PROPERTY_BROADCAST)) {
            list.add("BROADCAST");
        }
        if (checkExistProperty(properties, BluetoothGattCharacteristic.PROPERTY_READ)) {
            list.add("READ");
        }
        if (checkExistProperty(properties, BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE)) {
            list.add("WRITE NO RESPONSE");
        }
        if (checkExistProperty(properties, BluetoothGattCharacteristic.PROPERTY_WRITE)) {
            list.add("WRITE");
        }
        if (checkExistProperty(properties, BluetoothGattCharacteristic.PROPERTY_NOTIFY)) {
            list.add("NOTIFY");
        }
        if (checkExistProperty(properties, BluetoothGattCharacteristic.PROPERTY_INDICATE)) {
            list.add("INDICATE");
        }
        if (checkExistProperty(properties, BluetoothGattCharacteristic.PROPERTY_SIGNED_WRITE)) {
            list.add("SIGNED WRITE");
        }
        if (checkExistProperty(properties, BluetoothGattCharacteristic.PROPERTY_EXTENDED_PROPS)) {
            list.add("EXTENDED PROPS");
        }
        return list.isEmpty() ? "NONE" : String.join(", ", list);
    }

    /**
     * 格式化描述符值
     */
    private static String formatDescriptorValue(byte[] value) {
        if (value == null || value.length == 0) {
            return "<empty>";
        }
        return String.format(Locale.getDefault(), "0x%s", CHexConver.byte2HexStr(value));
    }

    /**
     * 重复字符串
     */
    private static String repeatString(String str, int count) {
        if (str == null || count <= 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder(str.length() * count);
        for (int i = 0; i < count; i++) {
            sb.append(str);
        }
        return sb.toString();
    }
}
