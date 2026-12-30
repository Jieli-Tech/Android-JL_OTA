package com.jieli.otasdk.ui.settings.log

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.get
import androidx.lifecycle.ViewModelProvider
import com.chad.library.adapter.base.BaseQuickAdapter
import com.chad.library.adapter.base.viewholder.BaseViewHolder
import com.jieli.jl_bt_ota.util.JL_Log
import com.jieli.otasdk.R
import com.jieli.otasdk.databinding.FragmentFileListBinding
import com.jieli.otasdk.ui.base.BaseFragment
import com.jieli.otasdk.ui.dialog.TipsDialog
import com.jieli.otasdk.util.FileUtil
import com.jieli.otasdk.util.PermissionUtil
import com.mcxtzhang.swipemenulib.SwipeMenuLayout
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException

/**
 * 日志文件列表
 *
 * 与 JL_AI_Glasses 的日志文件管理页保持一致：点击用外部应用打开，
 * 支持单个下载、分享、侧滑删除以及顶部全部清空。
 */
class FileListFragment : BaseFragment() {
    private lateinit var binding: FragmentFileListBinding
    private lateinit var viewModel: FileListViewModel
    private lateinit var adapter: FileListAdapter

    /**
     * 待下载的文件路径
     *
     * Android 9 及以下下载到公共目录要先申请存储权限，授权回调里要接着下载同一个文件。
     */
    private var pendingDownloadFilePath: String? = null

    private val storagePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val filePath = pendingDownloadFilePath
        pendingDownloadFilePath = null
        if (!isFragmentValid) return@registerForActivityResult
        dismissPermissionTipsDialog()
        if (result.values.all { it }) {
            filePath?.let { copyFileToDownloadFolder(it) }
        } else {
            showTips(getString(R.string.download_file_permission_tips))
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        FragmentFileListBinding.inflate(inflater, container, false).also {
            binding = it
            return it.root
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        viewModel = ViewModelProvider(this)[FileListViewModel::class.java]
        initUI()
        addObserver()
        viewModel.readLogFiles()
    }

    private fun initUI() {
        binding.viewMainTopBar.tvTopLeft.setCompoundDrawablesRelativeWithIntrinsicBounds(
            0,
            0,
            R.drawable.ic_return,
            0
        )
        binding.viewMainTopBar.tvTopTitle.setText(R.string.log_files)
        binding.viewMainTopBar.tvTopRight.setCompoundDrawablesRelativeWithIntrinsicBounds(
            0,
            0,
            R.drawable.ic_cleaning_black,
            0
        )
        binding.viewMainTopBar.tvTopLeft.setOnClickListener { requireActivity().finish() }
        binding.viewMainTopBar.tvTopRight.setOnClickListener { showClearLogTips() }

        adapter = FileListAdapter()
        adapter.addChildClickViewIds(R.id.btn_download, R.id.btn_share, R.id.btn_remove)
        adapter.setOnItemChildClickListener { adapter, view, position ->
            val file = (adapter as FileListAdapter).getItem(position)
                ?: return@setOnItemChildClickListener
            when (view.id) {
                R.id.btn_download -> {
                    //已下载过的文件不再重复复制，图标已提示当前状态
                    if (!FileUtil.isFileInDownload(requireContext(), file.name)) {
                        tryToDownloadFile(file.path)
                    }
                }

                R.id.btn_share -> tryToShareFile(file.path)
                R.id.btn_remove -> {
                    //先收起侧滑再删：删除会触发列表刷新，刷新后再取 position 可能已越界
                    binding.rvFileList[position].findViewById<SwipeMenuLayout?>(R.id.main)
                        ?.quickClose()
                    viewModel.deleteFile(file.path)
                }
            }
        }
        binding.rvFileList.adapter = adapter
    }

    private fun showClearLogTips() {
        TipsDialog.Builder()
            .content(getString(R.string.delete_all_log_files))
            .cancelBtn { dialog, _ ->
                dialog.dismiss()
            }
            .confirmBtn { dialog, _ ->
                dialog.dismiss()
                viewModel.clearLog()
            }.build().show(childFragmentManager, TipsDialog::class.simpleName)
    }

    private fun addObserver() {
        viewModel.logFilesMLD.observe(viewLifecycleOwner) { files ->
            if (!isFragmentValid) return@observe
            adapter.setList(files)
            //没有文件时清空按钮没有意义，隐藏掉；列表非空再显示
            binding.viewMainTopBar.tvTopRight.visibility =
                if (files.isEmpty()) View.GONE else View.VISIBLE
        }
        viewModel.opResultMLD.observe(viewLifecycleOwner) { (op, filePath) ->
            if (!isFragmentValid) return@observe
            val opName = when (op) {
                FileListViewModel.OP_DELETE_FILE -> getString(R.string.op_delete_file)
                FileListViewModel.OP_DELETE_FOLDER -> getString(R.string.op_delete_folder)
                else -> op.toString()
            }
            showTips(getString(R.string.op_failed_with_path, opName, filePath))
        }
    }

    private fun tryToOpenFile(filePath: String) {
        val file = File(filePath)
        if (!file.exists()) {
            showTips(getString(R.string.file_not_found))
            return
        }
        try {
            val uri = FileUtil.getUriByFile(requireContext(), file)
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "text/plain")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }.also { requireActivity().startActivity(it) }
        } catch (e: ActivityNotFoundException) {
            JL_Log.e(TAG, "tryToOpenFile", "no activity to open file. ${e.message}")
            showTips(getString(R.string.open_file_failed_by_other_app))
        } catch (e: Exception) {
            JL_Log.e(TAG, "tryToOpenFile", "exception : " + e.message)
            showTips(getString(R.string.open_file_exception))
        }
    }

    private fun tryToDownloadFile(filePath: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            //Android 10 起写公共 Download 目录走 MediaStore，不再需要存储权限；
            //9 及以下必须带权限，否则 FileOutputStream 直接抛异常
            val hasPermission = PermissionUtil.hasReadStoragePermission(requireContext()) &&
                    PermissionUtil.hasWriteStoragePermission(requireContext())
            JL_Log.d(TAG, "tryToDownloadFile", "hasStoragePermission : $hasPermission")
            if (!hasPermission) {
                showPermissionTipsDialog(getString(R.string.download_file_permission_tips))
                pendingDownloadFilePath = filePath
                storagePermissionLauncher.launch(
                    arrayOf(
                        Manifest.permission.READ_EXTERNAL_STORAGE,
                        Manifest.permission.WRITE_EXTERNAL_STORAGE
                    )
                )
                return
            }
        }
        copyFileToDownloadFolder(filePath)
    }

    private fun copyFileToDownloadFolder(filePath: String) {
        val file = File(filePath)
        if (!file.exists()) {
            showTips(getString(R.string.file_not_found))
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, file.name)
                put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                //RELATIVE_PATH 必须是相对公共 Download 目录的路径，传绝对路径会导致 insert 失败
                put(
                    MediaStore.Downloads.RELATIVE_PATH,
                    Environment.DIRECTORY_DOWNLOADS + File.separator + FileUtil.DIR_JL_OTA +
                            File.separator + FileUtil.DIR_LOGCAT
                )
            }
            val uri = requireContext().contentResolver.insert(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                values
            )
            if (uri == null) {
                JL_Log.e(TAG, "copyFileToDownloadFolder", "insert download uri failed.")
                showTips(getString(R.string.download_file_exception))
                return
            }
            copyFile(uri, filePath)
        } else {
            copyFileToDownloadFolderLegacy(file)
        }
    }

    /**
     * Android 9 及以下的下载：自己建目录、直接写文件
     *
     * 低版本不能拿 FileProvider 的 content uri 去 openOutputStream：FileProvider 只管授权读，
     * 目标文件不存在时直接抛 ENOENT，不会替调用方创建文件（Android 9 实测下载必失败）。
     * 有 WRITE_EXTERNAL_STORAGE 时直接按公共 Download 路径写最简单可靠。
     */
    private fun copyFileToDownloadFolderLegacy(file: File) {
        val outputFile = File(FileUtil.getDownloadFilePath(file.name))
        try {
            outputFile.parentFile?.mkdirs()
            FileInputStream(file).use { input ->
                FileOutputStream(outputFile).use { output -> input.copyTo(output) }
            }
            showDownloadResultDialog(outputFile.path)
            adapter.updateItemByFilePath(file.path)
        } catch (e: IOException) {
            JL_Log.e(TAG, "copyFileToDownloadFolderLegacy", "exception : " + e.message)
            showTips(getString(R.string.download_file_exception))
        }
    }

    private fun copyFile(folderUri: Uri, filePath: String) {
        val file = File(filePath)
        if (!file.exists()) {
            showTips(getString(R.string.file_not_found))
            return
        }
        try {
            val outputStream = requireContext().contentResolver.openOutputStream(folderUri)
            if (outputStream == null) {
                //insert 出来的记录打不开时删掉，否则下载里留下一条空记录还谎报成功
                requireContext().contentResolver.delete(folderUri, null, null)
                JL_Log.e(TAG, "copyFile", "open output stream failed, uri : $folderUri")
                showTips(getString(R.string.download_file_exception))
                return
            }
            outputStream.use { output ->
                FileInputStream(file).use { input -> input.copyTo(output) }
            }
            showDownloadResultDialog(FileUtil.getDownloadFilePath(file.name))
            adapter.updateItemByFilePath(filePath)
        } catch (e: IOException) {
            requireContext().contentResolver.delete(folderUri, null, null)
            JL_Log.e(TAG, "copyFile", "exception : " + e.message)
            showTips(getString(R.string.download_file_exception))
        }
    }

    private fun tryToShareFile(filePath: String) {
        val file = File(filePath)
        if (!file.exists()) {
            showTips(getString(R.string.file_not_found))
            return
        }
        try {
            val uri = FileUtil.getUriByFile(requireContext(), file)
            Intent(Intent.ACTION_SEND).apply {
                setType("text/plain")
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }.also { intent ->
                requireActivity().startActivity(
                    Intent.createChooser(intent, getString(R.string.share_log_file))
                )
            }
        } catch (e: ActivityNotFoundException) {
            JL_Log.e(TAG, "tryToShareFile", "no activity to share file. ${e.message}")
            showTips(getString(R.string.open_file_failed_by_other_app))
        } catch (e: Exception) {
            JL_Log.e(TAG, "tryToShareFile", "exception : " + e.message)
            showTips(getString(R.string.share_file_exception))
        }
    }

    private fun showDownloadResultDialog(filePath: String) {
        if (!isFragmentValid) return
        TipsDialog.Builder()
            .title(getString(R.string.download_file_successful))
            .content(filePath)
            .confirmBtn(getString(R.string.confirm)) { dialog, _ ->
                dialog.dismiss()
            }.build()
            .show(childFragmentManager, "Download_Result")
    }

    private inner class FileListAdapter :
        BaseQuickAdapter<File, BaseViewHolder>(R.layout.item_log_file) {

        fun updateItemByFilePath(filePath: String) {
            //3.0.4 的列表数据字段是 data（getData()），不是新版本的 items
            val index = data.indexOfFirst { it.path == filePath }
            if (index != -1) {
                notifyItemChanged(index)
            }
        }

        override fun convert(holder: BaseViewHolder, item: File) {
            holder.setText(R.id.tv_file_name, item.name)
            holder.setText(R.id.tv_file_size, FileUtil.formatFileSize(item.length()))
            holder.setImageResource(
                R.id.btn_download,
                if (FileUtil.isFileInDownload(requireContext(), item.name)) {
                    R.drawable.ic_downloaded_green
                } else {
                    R.drawable.ic_download_blue
                }
            )
            //点击绑在内容区而不是 SwipeMenuLayout 根布局：根布局要处理侧滑手势，
            //itemView 上的点击会被滑动手势吞掉
            holder.getView<View>(R.id.cl_content).setOnClickListener {
                tryToOpenFile(item.path)
            }
        }
    }

    companion object {
        fun newInstance(): FileListFragment {
            return FileListFragment()
        }
    }
}
