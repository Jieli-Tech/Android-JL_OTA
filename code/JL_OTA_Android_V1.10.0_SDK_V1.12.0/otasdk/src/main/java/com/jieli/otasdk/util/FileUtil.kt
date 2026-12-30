package com.jieli.otasdk.util

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.jieli.jl_bt_ota.constant.ErrorCode
import com.jieli.jl_bt_ota.interfaces.IActionCallback
import com.jieli.jl_bt_ota.model.OTAError
import com.jieli.jl_bt_ota.util.JL_Log
import com.jieli.otasdk.data.constant.OtaConstant
import java.io.File
import java.io.FileInputStream
import java.io.IOException

/**
 * FileUtil
 * @author zqjasonZhong
 * @since 2024/9/20
 * @email zhongzhuocheng@zh-jieli.com
 * @desc 文件工具类
 */
object FileUtil {

    private val TAG = FileUtil::class.simpleName

    /**
     * 杰理OTA文件夹
     */
    const val DIR_JL_OTA = "JieLiOTA"

    /**
     * 升级文件夹
     */
    const val DIR_UPGRADE = "upgrade"

    /**
     * 日志文件夹
     */
    const val DIR_LOGCAT = "logcat"

    /**
     * 内部兜底业务目录名
     *
     * 挂在 `filesDir` 下而不是直接用 `filesDir`：`filesDir/logcat`（日志）、`filesDir/crash`
     * 等既有兜底目录与业务数据分开，互不干扰。
     */
    private const val DIR_INTERNAL_STORAGE = "app_storage"

    /**
     * 外部根真实写探测用的临时目录名
     *
     * 点开头避免被相册/文件扫描当成用户目录；探测即建即删，残留也不影响业务目录。
     */
    private const val DIR_WRITE_PROBE = ".write_probe"

    /**
     * 写探测失败结果的缓存时长
     *
     * 失败要缓存，否则存储异常时界面每次刷新都会做一次磁盘探测；但失败必须能过期，
     * 空间释放/FUSE 恢复后不该让整个进程一直判不可写。成功结果则不过期。
     */
    private const val EXTERNAL_PROBE_FAIL_TTL_MS = 10_000L

    /**
     * 已落定的业务根目录
     *
     * 进程内只落定一次：一旦某次判成内部兜底，后续即使外部存储恢复也继续用内部，
     * 避免同一次运行里数据一半写外部、一半写内部，列表看起来「文件时有时无」。
     */
    @Volatile
    private var businessRoot: File? = null

    /**
     * 外部根写探测结果快照
     *
     * 同一进程里外部根路径固定，探测结果可复用；`path` 变了（换用户/换卷）就重探。
     * 用不可变快照而不是多个独立字段，避免并发读到「新路径 + 旧结果」的半更新状态。
     */
    @Volatile
    private var externalProbeSnapshot: ExternalProbeSnapshot? = null

    private val businessRootLock = Any()
    private val externalProbeLock = Any()

    /**
     * 应用的外部存储根目录
     *
     * `getExternalFilesDir()` 在共享存储卷没挂载好、或系统拒绝为不存在的
     * `Android/data/<pkg>` 建目录时会返回 null（Pixel 7 Pro/Android 16 实测），
     * 此时外部存储上的升级文件、日志全部不可用。
     *
     * 拿到目录后还要做真实写探测：部分 ROM 会出现「根能拿到、exists() 为真，
     * 但子目录 mkdir 失败」，只看 exists 会把不可写的根判成可用。
     *
     * @return 可用时返回已存在且**可写**的根目录；不可用返回 null
     */
    fun getExternalRoot(context: Context?): File? {
        if (context == null) return null
        return try {
            val dir = context.getExternalFilesDir(null) ?: return null
            if (!dir.isDirectory && !dir.mkdirs()) return null
            if (isExternalRootWritable(dir)) dir else null
        } catch (e: Exception) {
            //个别 ROM 在卷异常时 getExternalFilesDir 会抛 SecurityException，不能让它冒到启动流程
            JL_Log.w(TAG, "getExternalRoot", "exception. ${e.message}")
            null
        }
    }

    /**
     * 业务数据根目录：外部优先，外部不可用时退回内部 `filesDir/app_storage`
     *
     * 这是「外部存储不可用时不崩溃」的唯一入口：升级文件、日志兜底、局域网快传的落点
     * 都必须从这里取，不要各写各的 `getExternalFilesDir(null)`。
     *
     * @return 可用的根目录；外部、内部都建不出来时返回 null（调用方须判空）
     */
    fun getBusinessRoot(context: Context?): File? {
        val ctx = context?.applicationContext ?: return null
        businessRoot?.takeIf { it.isDirectory }?.let { return it }
        synchronized(businessRootLock) {
            businessRoot?.takeIf { it.isDirectory }?.let { return it }
            val external = getExternalRoot(ctx)
            val root = external ?: ensureInternalRoot(ctx, DIR_INTERNAL_STORAGE)
            if (root == null) {
                JL_Log.e(
                    TAG, "getBusinessRoot",
                    "external and internal storage are both unavailable"
                )
                return null
            }
            businessRoot = root
            JL_Log.i(
                TAG, "getBusinessRoot",
                "business root = ${root.absolutePath}, external = ${external != null}"
            )
            return root
        }
    }

    /**
     * 业务存储是否可用
     *
     * 界面判断用这个，不要再用 `getExternalFilesDir`：内部兜底成功后功能是正常的，
     * 再按「外部存储不可用」拦一刀只会让用户以为功能坏了。
     */
    fun isBusinessStorageAvailable(context: Context?): Boolean = getBusinessRoot(context) != null

    /**
     * 创建业务文件夹路径（外部优先，内部兜底）
     *
     * @param context  上下文
     * @param dirNames 文件夹名称
     * @return 文件夹路径；存储完全不可用时返回空串，调用方须判空
     */
    fun createFilePath(context: Context?, vararg dirNames: String?): String {
        if (context == null || dirNames.isEmpty()) return ""
        val root = getBusinessRoot(context) ?: run {
            JL_Log.e(
                TAG, "createFilePath",
                "business root unavailable, refuse to create ${dirNames.toList()}"
            )
            return ""
        }
        return createPathOnRoot(root, *dirNames)
    }

    /**
     * 格式化文件大小
     * @param fileSize long 文件大小
     * @return String 格式化内容
     */
    fun formatFileSize(fileSize: Long): String {
        if (fileSize < 1024) {
            return "$fileSize Bytes"
        }
        var value = fileSize / 1024f
        if (value < 1024) {
            return OtaConstant.formatString("%.1f KB", value)
        }
        value /= 1024f
        if (value < 1024) {
            return OtaConstant.formatString("%.1f MB", value)
        }
        value /= 1024f
        return OtaConstant.formatString("%.1f GB", value)
    }

    /**
     * 是否分区存储
     */
    fun isScopedStorage(): Boolean =
        Environment.getExternalStorageDirectory().equals(Environment.getRootDirectory())

    /**
     * 是否打印文件
     *
     * @param filePath String 文件路径
     * @return Boolean 结果
     */
    fun isLogFile(filePath: String): Boolean {
        getFileNameByPath(filePath).let { name ->
            val index = name.lastIndexOf(".")
            if (index != -1 && index + 1 < name.length) {
                val suffix = name.substring(index + 1)
                if (suffix.equals("txt", true)) {
                    return true
                }
            }
        }
        return false
    }

    /**
     * 从文件路径读取文件名
     *
     * @param filePath String 文件路径
     * @return String 文件名
     */
    fun getFileNameByPath(filePath: String): String {
        val index = filePath.lastIndexOf(File.separator)
        if (index == -1) return filePath
        if (index + 1 == filePath.length) return ""
        return filePath.substring(index + 1)
    }

    /**
     * 获取Download文件夹对应文件的文件夹路径
     *
     * @param isLogFile Boolean 是否打印文件
     * @return String 文件路径
     */
    fun getDownloadFolderPath(isLogFile: Boolean = false): String =
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).path + File.separator + DIR_JL_OTA + File.separator + if (isLogFile) DIR_LOGCAT else DIR_UPGRADE

    /**
     * 获取文件的Download文件夹路径
     *
     * @param fileName String 文件名
     * @return String 对应的Download文件夹路径
     */
    fun getDownloadFilePath(fileName: String): String {
        return getDownloadFolderPath(isLogFile(fileName)) + File.separator + fileName
    }


    /**
     * 判断文件是否Download文件夹
     *
     * @param context Context 上下文
     * @param fileName String 文件名
     * @return Boolean 结果
     */
    fun isFileInDownload(context: Context, fileName: String): Boolean {
        //Android 10 起查询/写入 MediaStore.Downloads 不再依赖 READ_EXTERNAL_STORAGE，
        //仍按旧逻辑先判权限会让「已下载」图标永远显示成未下载
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            !PermissionUtil.hasReadStoragePermission(context)
        ) {
            return false
        }
        val selection = MediaStore.Downloads.DISPLAY_NAME + " = ?"
        val args = arrayOf(fileName)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                context.contentResolver.query(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    null,
                    selection,
                    args,
                    null
                )?.use { cursor ->
                    //selection 已是精确匹配，看首行即可。别写成 while (cursor.moveToFirst())——
                    //个别 ROM 的 provider 会忽略 selection，首行不匹配时它永远返回 true，直接卡死主线程
                    if (cursor.moveToFirst()) {
                        val name =
                            cursor.getString(cursor.getColumnIndexOrThrow(MediaStore.Downloads.DISPLAY_NAME))
                        if (name == fileName) return true
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
        try {
            return File(getDownloadFilePath(fileName)).exists()
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return false
    }

    fun getDownloadDirectoryUri(): Uri =
        Uri.parse("content://com.android.externalstorage.documents/tree/primary%3ADownload")

    fun getUriByPath(context: Context, path: String): Uri? =
        if (path.isBlank()) null else getUriByFile(context, File(path))

    fun getUriByFile(context: Context, file: File): Uri? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            FileProvider.getUriForFile(
                context, context.packageName + ".provider",
                file
            )
        } else {
            Uri.fromFile(file)
        }
    }

    /**
     * 删除文件/文件夹
     *
     * @param file File 文件/文件夹
     * @return Boolean 结果
     */
    fun deleteFile(file: File): Boolean {
        if (!file.exists()) return false
        if (file.isFile) {
            return file.delete()
        }
        val childFiles = file.listFiles()
        if (null == childFiles || childFiles.isEmpty()) {
            //空文件夹，直接删除
            return file.delete()
        }
        for (child in childFiles) {
            if (!deleteFile(child)) {
                //删除文件失败
                return false
            }
        }
        //已删除子文件，空文件夹，删除
        return file.delete()
    }

    /**
     * 分享文件
     *
     * @param context Context 上下文
     * @param filePath String 文件路径
     * @param shareTitle String 分享标题
     * @param callback IActionCallback<String> 结果回调
     */
    fun shareFile(
        context: Context, filePath: String, shareTitle: String,
        callback: IActionCallback<String>
    ) {
        if (!PermissionUtil.hasReadStoragePermission(context)) {
            callback.onError(OTAError.buildError(ErrorCode.SUB_ERR_OP_FAILED))
            return
        }
        val file = File(filePath)
        if (!file.exists()) {
            callback.onError(OTAError.buildError(ErrorCode.SUB_ERR_FILE_NOT_FOUND))
            return
        }
        try {
            val uri = getUriByFile(context, file)
            Intent(Intent.ACTION_SEND).apply {
                setType("text/plain")
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }.also { intent ->
                context.startActivity(
                    Intent.createChooser(
                        intent,
                        shareTitle
                    )
                )
            }
            callback.onSuccess(filePath)
        } catch (e: Exception) {
            JL_Log.e(TAG, "shareFile", "exception : " + e.message)
            callback.onError(OTAError.buildError(ErrorCode.SUB_ERR_IO_EXCEPTION))
        }
    }

    /**
     * 下载文件
     *
     * @param context Context 上下文
     * @param filePath String 文件路径
     * @param callback IActionCallback<String> 结果回调
     */
    fun downloadFile(
        context: Context,
        filePath: String,
        callback: IActionCallback<String>
    ) {
        if (!PermissionUtil.hasWriteStoragePermission(context)) {
            callback.onError(OTAError.buildError(ErrorCode.SUB_ERR_OP_FAILED))
            return
        }
        val file = File(filePath)
        if (!file.exists()) {
            callback.onError(OTAError.buildError(ErrorCode.SUB_ERR_FILE_NOT_FOUND))
            return
        }
        val isLogFile = isLogFile(filePath)
        val value = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, file.name)
            put(MediaStore.Downloads.MIME_TYPE, "text/plain")
            put(
                MediaStore.Downloads.RELATIVE_PATH,
                getDownloadFolderPath(isLogFile)
            )
        }
        val uri =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                context.contentResolver.insert(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    value
                )
            } else {
                getUriByPath(context, getDownloadFilePath(file.name))
            }
        uri?.let {
            copyFile(context, it, filePath, callback)
            return
        }
        callback.onError(OTAError.buildError(ErrorCode.SUB_ERR_DATA_NOT_FOUND))
    }

    private fun copyFile(
        context: Context,
        folderUri: Uri,
        filePath: String,
        callback: IActionCallback<String>
    ) {
        val file = File(filePath)
        if (!file.exists()) {
            callback.onError(OTAError.buildError(ErrorCode.SUB_ERR_FILE_NOT_FOUND))
            return
        }
        try {
            context.contentResolver.openOutputStream(folderUri)?.let { outputStream ->
                val input = FileInputStream(file)
                val buffer = ByteArray(1024)
                var readSize: Int
                while (input.read(buffer).also { readSize = it } != -1) {
                    outputStream.write(buffer, 0, readSize)
                }
                outputStream.close()
                input.close()
            }
            callback.onSuccess(filePath)
        } catch (e: IOException) {
            JL_Log.e(TAG, "copyFile", "exception : " + e.message)
            callback.onError(OTAError.buildError(ErrorCode.SUB_ERR_IO_EXCEPTION))
        }
    }

    /**
     * 在指定根目录下逐级创建文件夹
     *
     * 只做「一层一层往下建」，不直接 mkdirs：某层建失败时能准确报出是哪一层，
     * 且不会把上层已有目录误判成刚刚创建。
     */
    private fun createPathOnRoot(root: File, vararg dirNames: String?): String {
        var file = root
        var filePath = StringBuilder(file.path)
        if (filePath.toString().endsWith("/")) {
            filePath = StringBuilder(filePath.substring(0, filePath.lastIndexOf("/")))
        }
        try {
            for (dirName in dirNames) {
                if (dirName.isNullOrEmpty()) continue
                filePath.append("/").append(dirName)
                file = File(filePath.toString())
                if (!file.exists() || file.isFile) { //文件不存在
                    if (!file.mkdir()) {
                        JL_Log.w(TAG, "createPathOnRoot", "create dir failed. filePath = $filePath")
                        break
                    }
                }
            }
        } catch (ignore: Exception) {
        }
        return filePath.toString()
    }

    /**
     * 外部根是否可写（带进程内缓存）
     *
     * `canWrite()` 在只读挂载/空间满时都可能给出误导结果，必须实际建一次目录。
     */
    private fun isExternalRootWritable(dir: File): Boolean {
        val path = dir.absolutePath
        val cached = externalProbeSnapshot
        if (isExternalProbeFresh(cached, path)) return cached?.writable == true
        synchronized(externalProbeLock) {
            //先到的线程已经探测完，直接复用，避免并发下两个线程同时 mkdir 同一个探针目录
            val latest = externalProbeSnapshot
            if (isExternalProbeFresh(latest, path)) return latest?.writable == true
            val writable = probeExternalRootWritable(dir)
            externalProbeSnapshot =
                ExternalProbeSnapshot(path, writable, SystemClock.elapsedRealtime())
            if (!writable) {
                JL_Log.w(TAG, "isExternalRootWritable", "app dir exists but is not writable: $path")
            }
            return writable
        }
    }

    private fun isExternalProbeFresh(snapshot: ExternalProbeSnapshot?, path: String): Boolean {
        if (snapshot == null || snapshot.path != path) return false
        //成功结果永不过期；失败结果只缓存一小段，免得空间释放/FUSE 恢复后整进程一直判不可写
        return snapshot.writable ||
                SystemClock.elapsedRealtime() - snapshot.at < EXTERNAL_PROBE_FAIL_TTL_MS
    }

    private fun probeExternalRootWritable(dir: File): Boolean {
        val probe = File(dir, DIR_WRITE_PROBE)
        return try {
            //上次异常退出可能留下探针目录；删不掉说明文件系统确实写不动
            if (probe.exists() && !probe.delete()) return false
            val created = probe.mkdir()
            probe.delete()
            created
        } catch (ignore: Exception) {
            false
        }
    }

    private fun ensureInternalRoot(context: Context, dirName: String): File? {
        return try {
            val dir = File(context.filesDir, dirName)
            if (dir.isDirectory) return dir
            if (dir.mkdirs()) return dir
            JL_Log.e(
                TAG, "ensureInternalRoot",
                "cannot create internal business root: ${dir.absolutePath}"
            )
            null
        } catch (e: Exception) {
            JL_Log.e(TAG, "ensureInternalRoot", "exception. ${e.message}")
            null
        }
    }

    /**
     * 外部根写探测结果快照
     *
     * @param path 探测时的根路径（路径不同则视为缓存失效）
     * @param writable 是否可写
     * @param at 探测时刻（`elapsedRealtime`），仅用于让失败结果过期
     */
    private class ExternalProbeSnapshot(
        val path: String,
        val writable: Boolean,
        val at: Long,
    )
}