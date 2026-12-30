package com.jieli.otasdk.ui.home

import android.content.Context
import android.content.Intent
import com.jieli.jlFileTransfer.TransferFolder
import com.jieli.jlFileTransfer.TransferFolderCallback
import com.jieli.jlFileTransfer.WebService
import com.jieli.jl_bt_ota.util.JL_Log
import com.jieli.otasdk.MainApplication
import com.jieli.otasdk.R
import com.jieli.otasdk.ui.base.BluetoothViewModel
import java.io.File

/**
 * @author zqjasonZhong
 * @since 2022/9/8
 * @email zhongzhuocheng@zh-jieli.com
 * @desc 主界面逻辑处理
 */
class MainViewModel : BluetoothViewModel() {

    private val TAG = MainViewModel::class.simpleName

    override fun destroy() {
        super.destroy()
        bluetoothHelper.destroy()
    }

    fun startWebService(context: Context) {
        //存储完全不可用时目录是空串，File("") 是进程工作目录，WebService 会读到无关文件
        val otaDir = MainApplication.instance.oTAFileDir
        val logDir = MainApplication.instance.logFileDir
        if (otaDir.isEmpty()) {
            JL_Log.e(TAG, "startWebService", "ota folder is unavailable, skip web service.")
            return
        }
        try {
            //开启传文件服务
            val folderList = ArrayList<TransferFolder>()
            folderList.add(TransferFolder().run {
                this.id = 0
                this.folder = File(otaDir)
                this.describe = context.getString(R.string.update_file)
                this.fileType = ".ufw"
                this.callback = object : TransferFolderCallback {
                    override fun onCreateFile(file: File?): Boolean {
                        return true
                    }

                    override fun onDeleteFile(file: File?): Boolean {
                        return file?.delete() == true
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
                            return true
                        }

                        override fun onDeleteFile(file: File?): Boolean {
                            return file?.delete() == true
                        }
                    }
                    this
                })
            }
            WebService.setTransferFolderList(folderList)
            WebService.start(context)
        } catch (e: Exception) {

        }
    }

    fun stopWebService(context: Context) {
        context.stopService(Intent(context, WebService::class.java))
    }
}