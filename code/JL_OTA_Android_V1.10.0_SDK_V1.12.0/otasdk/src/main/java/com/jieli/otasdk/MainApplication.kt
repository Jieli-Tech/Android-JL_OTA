package com.jieli.otasdk

import android.app.Application
import com.jieli.component.ActivityManager
import com.jieli.component.utils.ToastUtil
import com.jieli.jlFileTransfer.FileUtils
import com.jieli.jl_bt_ota.util.CommonUtil
import com.jieli.jl_bt_ota.util.JL_Log
import com.jieli.jl_bt_ota.util.PreferencesHelper
import com.jieli.otasdk.data.constant.OtaConstant
import com.jieli.otasdk.util.AppUtil
import com.jieli.otasdk.util.CompatDiagUtil
import com.jieli.otasdk.util.CrashHandler
import com.jieli.otasdk.util.FileUtil
import com.king.wechat.qrcode.WeChatQRCodeDetector
import org.opencv.OpenCV
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream

/**
 * MainApplication
 * @author zqjasonZhong
 * @since 2025/2/11
 * @email zhongzhuocheng@zh-jieli.com
 * @desc 应用主入口
 */
class MainApplication : Application() {
    /**
     * 是否调试模式
     */
    private val isDebug = true

    /**
     * 是否初始化Open CV
     */
    private var isInitOpenCV = false

    /**
     * OTA文件夹路径
     *
     * 默认空串而不是 lateinit：存储完全不可用时它会保持空串，调用方必须判空；
     * 用 lateinit 在这里赋 null（平台类型 String!）会直接抛 NPE，这是外部存储不可用时的首崩点。
     */
    var oTAFileDir: String = ""
        private set

    /**
     * 日志文件夹路径
     *
     * 与 [oTAFileDir] 同理，**不能声明成 lateinit String**：SDK 的 `JL_Log.getSaveLogPath()`
     * 在外部存储不可用时返回 null，赋给非空 String 会立即崩溃。
     */
    var logFileDir: String = ""
        private set

    @Throws(Throwable::class)
    protected fun finalize() {
        isInitOpenCV = false
        handleLog(false)
    }


    override fun onCreate() {
        super.onCreate()
        instance = this

        ActivityManager.init(this)
        ToastUtil.init(this)
        CommonUtil.setMainContext(this)
    }

    fun init(){
        //外部存储不可用时 FileUtil 会退回内部 filesDir/app_storage；两者都不可用才返回空串
        oTAFileDir = try {
            FileUtil.createFilePath(this, FileUtil.DIR_UPGRADE)
        } catch (e: Exception) {
            //存储异常不能把启动流程带崩，后续调用方都会按空串处理
            JL_Log.e(TAG, "init", "create ota folder exception. ${e.message}")
            ""
        }

        handleLog(isDebug)
        setupLogFileDir()

        //仅 debug：打印上次退出原因（含 Android 17 内存限制器的 MemoryLimiter 标记）+
        //开启隐式 URI 授权检测。必须在日志目录就绪之后，否则日志打不出来。
        CompatDiagUtil.logRecentExitReasons(this)
        CompatDiagUtil.enableImplicitUriPermissionGrantCheck()
        //第一次使用新的OTA文件夹地址
//        checkOldOTAFileDir();
    }

    fun initOpenCV(){
        if(isInitOpenCV) return
        //初始化OpenCV
        OpenCV.initOpenCV()
        //WeChatQRCodeDetector 的模型目录优先外部存储，外部不可用时退回 filesDir/models；
        //但库只拼路径、不创建目录，模型复制失败会让检测器保持 null，扫码时每帧 NPE。
        //这里先把内部兜底目录建好（外部可用时不影响原路径）。
        File(filesDir, QR_MODEL_DIR).mkdirs()
        //初始化WeChatQRCodeDetector
        WeChatQRCodeDetector.init(this)
        isInitOpenCV = true
    }

    private fun handleLog(isDebug: Boolean) {
        if (isDebug) {
            CrashHandler.getInstance().init(this)
        }
        JL_Log.setLog(isDebug)
        JL_Log.setIsSaveLogFile(this, isDebug)
    }

    /**
     * 确定日志目录
     *
     * 外部存储不可用时的内部兜底由 SDK 的 `JL_Log.createFilePath` 内部完成
     * （外部不可用 → `filesDir/logcat`），App 侧只负责取结果，不再接管日志输出。
     * 取不到时保持空串，日志页/局域网快传等调用方会按空路径跳过。
     */
    private fun setupLogFileDir() {
        logFileDir = try {
            JL_Log.getSaveLogPath(this).orEmpty()
        } catch (e: Exception) {
            JL_Log.e(TAG, "setupLogFileDir", "exception. ${e.message}")
            ""
        }
        if (logFileDir.isEmpty()) {
            JL_Log.e(TAG, "setupLogFileDir", "no writable log directory")
        }
    }

    private fun checkOldOTAFileDir() { //删除新升级文件夹的所有文件，拷贝旧文件夹的文件进去
        val sharedPreferences = PreferencesHelper.getSharedPreferences(
            this
        )
        //是不是第一次使用新的OTA文件路径
        val isFirstUseNewOTAFileDir = sharedPreferences.getBoolean("isFirstUseNewOTAFileDir", true)
        if (!isFirstUseNewOTAFileDir) return
        val newPath = oTAFileDir
        if (newPath.isEmpty()) {
            //空串时 File("") 是进程工作目录，下面会把它里面的文件全删掉
            JL_Log.w(TAG, "checkOldOTAFileDir", "new ota folder is empty, skip migration.")
            return
        }
        val newFolder = File(newPath)
        val newFiles = newFolder.listFiles()
        JL_Log.d(TAG, "checkOldOTAFileDir", "New file size : ${newFiles?.size ?: 0}")
        if (newFiles?.isNotEmpty() == true) {
            for (tempFile in newFiles) {
                tempFile.delete()
            }
        }
        val oldPath = AppUtil.createFilePath(instance, OtaConstant.DIR_UPGRADE)
        val oldFolder = File(oldPath)
        val oldFiles = oldFolder.listFiles()
        if (oldFiles?.isNotEmpty() == true) { //原升级文件夹存在文件
            for (tempFile in oldFiles) {
                val resultPath = newPath + File.separator + tempFile.name
                val resultFile = File(resultPath)
                if (!resultFile.exists()) {
                    var inputStream: InputStream?
                    try {
                        inputStream = FileInputStream(tempFile)
                        FileUtils.copyFile(inputStream, resultPath)
                    } catch (e: IOException) {
                        e.printStackTrace()
                    }
                }
            }
        }
        PreferencesHelper.putBooleanValue(this, "isFirstUseNewOTAFileDir", false)
    }

    companion object {
        private const val TAG = "MainApplication"

        /**
         * WeChatQRCode 模型缓存目录名（与库内 `MODEL_DIR` 一致）
         */
        private const val QR_MODEL_DIR = "models"

        @JvmStatic
        lateinit var instance: MainApplication
            private set
    }

}

