package com.jieli.broadcastbox.viewmodel

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import com.jieli.jlFileTransfer.TransferFolder
import com.jieli.jlFileTransfer.TransferFolderCallback
import com.jieli.jlFileTransfer.WebService
import com.jieli.jl_bt_ota.util.JL_Log
import com.jieli.otasdk.MainApplication
import com.jieli.otasdk.R
import com.jieli.otasdk.tool.file.FileManager
import java.io.File

/**
 * @author zqjasonZhong
 * @since 2022/12/6
 * @email zhongzhuocheng@zh-jieli.com
 * @desc 文件操作逻辑实现
 */
class FileOpViewModel : ViewModel() {
    val TAG: String = javaClass.simpleName

    val fileListMLD = MutableLiveData<MutableList<File>>()
    var upgradeFiles: HashSet<File> = HashSet()
    private val handler = Handler(Looper.getMainLooper())

    private val readRunnable = Runnable {
        readFileList()
    }

    fun readFileList() {
        val files = FileManager.readUpgradeFile()
        upgradeFiles.clear()
        upgradeFiles.addAll(files)
        fileListMLD.postValue(files)
    }

    fun checkIfGranted(context: Context, permission: String?): Boolean {
        // 适配android M，检查权限
        return if (Build.VERSION.SDK_INT >= 23) {
            ContextCompat.checkSelfPermission(
                context,
                permission!!
            ) == PackageManager.PERMISSION_GRANTED
        } else true
    }

    fun startWebService(context: Context) {
        //存储完全不可用时目录是空串，File("") 是进程工作目录，WebService 会读到无关文件
        val otaDir = MainApplication.instance.oTAFileDir
        val logDir = MainApplication.instance.logFileDir
        if (otaDir.isEmpty()) {
            JL_Log.e(TAG, "startWebService", "ota folder is unavailable, skip web service.")
            return
        }
        //开启传文件服务
        val folderList = ArrayList<TransferFolder>()
        folderList.add(TransferFolder().run {
            this.id = 0
            this.folder = File(otaDir)
            this.describe = context.getString(R.string.update_file)
            this.fileType = ".ufw"
            this.callback = object : TransferFolderCallback {
                override fun onCreateFile(file: File?): Boolean {
                    return true;
                }

                override fun onDeleteFile(file: File?): Boolean {
                    return file?.delete() == true;
                }
            }
            this
        })
        if (logDir.isNotEmpty()) {
            folderList.add(TransferFolder().run {
                this.id = 1
                this.folder = File(logDir)
                this.describe = context.getString(R.string.log_file)
                this.fileType = ".txt"
                this.callback = object : TransferFolderCallback {
                    override fun onCreateFile(file: File?): Boolean {
                        return true;
                    }

                    override fun onDeleteFile(file: File?): Boolean {
                        return file?.delete() == true;
                    }
                }
                this
            })
        }
        WebService.setTransferFolderList(folderList)
        WebService.start(context)
    }

    fun stopWebService(context: Context) {
        WebService.stop(context)
    }

    override fun onCleared() {
        handler.removeCallbacksAndMessages(null)
        upgradeFiles.clear()
    }
}