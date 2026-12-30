package com.jieli.otasdk.ui.settings.log

import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import com.jieli.jl_bt_ota.util.JL_Log
import com.jieli.otasdk.MainApplication
import com.jieli.otasdk.util.FileUtil
import java.io.File

/**
 * 日志文件列表逻辑实现
 *
 * 文件的读取、删除、清空都放在这里，界面只负责渲染和发起 Intent。
 */
class FileListViewModel : ViewModel() {

    companion object {

        const val OP_DELETE_FILE = 1

        const val OP_DELETE_FOLDER = 2

        /**
         * 日志文件的最小展示体积
         *
         * 太小的文件多半是创建后没写进内容的空壳，列出来只会干扰现场排查。
         */
        private const val MIN_LOG_FILE_SIZE = 1024L
    }

    private val tag = FileListViewModel::class.java.simpleName

    /**
     * 日志文件列表
     */
    val logFilesMLD = MutableLiveData<MutableList<File>>()

    /**
     * 文件操作失败事件：操作码 to 失败文件路径
     */
    val opResultMLD = MutableLiveData<Pair<Int, String>>()

    /**
     * 读取日志文件列表
     */
    fun readLogFiles() {
        val dirPath = MainApplication.instance.logFileDir
        if (dirPath.isEmpty()) {
            //空串时 File("") 是进程工作目录，不能拿去 listFiles
            JL_Log.w(tag, "readLogFiles", "log folder is empty, skip scan.")
            logFilesMLD.postValue(mutableListOf())
            return
        }
        val dir = File(dirPath)
        val files = if (dir.isDirectory) {
            dir.listFiles()?.toList().orEmpty()
        } else {
            emptyList()
        }
        val result = files
            .filter {
                it.isFile && it.length() >= MIN_LOG_FILE_SIZE &&
                        it.name.endsWith(".txt", true)
            }
            .sortedByDescending { it.lastModified() }
            .toMutableList()
        JL_Log.i(tag, "readLogFiles", "dir=$dirPath, files=${result.size}")
        logFilesMLD.postValue(result)
    }

    /**
     * 删除单个日志文件
     *
     * @param filePath 文件路径
     */
    fun deleteFile(filePath: String) {
        if (FileUtil.deleteFile(File(filePath))) {
            readLogFiles()
            return
        }
        JL_Log.e(tag, "deleteFile", "failed. filePath : $filePath")
        opResultMLD.postValue(OP_DELETE_FILE to filePath)
    }

    /**
     * 清空所有日志文件
     */
    fun clearLog() {
        val dirPath = MainApplication.instance.logFileDir
        if (dirPath.isEmpty()) {
            logFilesMLD.postValue(mutableListOf())
            return
        }
        var failedPath: String? = null
        File(dirPath).listFiles()?.forEach { file ->
            //只删 .txt：日志目录里不该有别的文件，保留目录本身，避免误删业务文件
            if (file.isFile && file.name.endsWith(".txt", true) && !file.delete()) {
                failedPath = file.path
            }
        }
        JL_Log.i(tag, "clearLog", "dir=$dirPath, failed=$failedPath")
        val failed = failedPath
        if (failed == null) {
            logFilesMLD.postValue(mutableListOf())
            return
        }
        opResultMLD.postValue(OP_DELETE_FOLDER to failed)
    }
}
