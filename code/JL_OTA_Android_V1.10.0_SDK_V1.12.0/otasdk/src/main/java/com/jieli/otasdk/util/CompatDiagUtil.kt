package com.jieli.otasdk.util

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.StrictMode
import com.jieli.jl_bt_ota.util.JL_Log
import com.jieli.otasdk.BuildConfig
import java.lang.reflect.InvocationTargetException

/**
 * CompatDiagUtil
 *
 * @author zqjasonZhong
 * @since 2026/11/9
 * @email zhongzhuocheng@zh-jieli.com
 * @desc 新系统版本兼容性诊断工具（仅 debug 生效）
 *
 * 面向 Android 17 (API 37) 的两类「静默」问题提供定位手段 —— 它们都不抛业务异常、
 * 不主动埋点就只能靠用户反馈才发现：
 * <ul>
 *     <li>应用内存限制：超限被杀时 [ApplicationExitInfo] 的描述里含 "MemoryLimiter"，
 *         退出原因却是通用的 REASON_OTHER，不读描述无从分辨；</li>
 *     <li>隐式 URI 授权：Android 18 起系统不再为 ACTION_SEND / ACTION_IMAGE_CAPTURE
 *         自动授予 URI 权限，Android 17 开始给告警。</li>
 * </ul>
 */
object CompatDiagUtil {

    private const val TAG = "CompatDiagUtil"

    /**
     * 历史退出记录最多读取条数（够覆盖最近几次被杀即可）
     */
    private const val MAX_EXIT_INFO_COUNT = 5

    /**
     * Android 17 的 API 级别
     *
     * 用字面量而不是 `Build.VERSION_CODES.CINNAMON_BUN`：本类要能在低版本设备上安全加载。
     */
    private const val SDK_INT_ANDROID_17 = 37

    /**
     * 内存限制器杀掉进程时，退出描述里包含的标记串
     */
    private const val MEMORY_LIMITER_TAG = "MemoryLimiter"

    /**
     * 打印最近几次进程退出原因
     *
     * Android 17 引入按设备总 RAM 的应用内存限制，超限被杀时 reason 为 REASON_OTHER、
     * 描述里含 "MemoryLimiter:AnonSwap"。不读描述的话，这种退出看起来和普通系统回收没区别。
     *
     * @param context 上下文
     */
    fun logRecentExitReasons(context: Context) {
        if (!BuildConfig.DEBUG) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return
            val list = am.getHistoricalProcessExitReasons(
                context.packageName, 0, MAX_EXIT_INFO_COUNT
            )
            if (list.isEmpty()) {
                JL_Log.d(TAG, "logRecentExitReasons", "no historical exit info.")
                return
            }
            for (info in list) {
                val description = info.description ?: ""
                //内存限制器杀掉的会话，退出原因是笼统的 REASON_OTHER，只能靠描述区分
                val byMemoryLimiter = description.contains(MEMORY_LIMITER_TAG)
                JL_Log.d(
                    TAG, "logRecentExitReasons",
                    "reason=${reasonName(info.reason)}, status=${info.status}, " +
                            "importance=${info.importance}, rss=${info.rss / 1024}KB, " +
                            "pss=${info.pss / 1024}KB, memoryLimiter=$byMemoryLimiter, " +
                            "desc=$description"
                )
            }
        } catch (e: Exception) {
            JL_Log.w(TAG, "logRecentExitReasons", "exception. ${e.message}")
        }
    }

    /**
     * 开启「隐式 URI 授权」检测
     *
     * detectImplicitUriPermissionGrant 是 Android 17 新增 API，低版本上直接调用会
     * NoSuchMethodError；走反射并吞掉 NoSuchMethodException，低版本静默跳过。
     */
    fun enableImplicitUriPermissionGrantCheck() {
        if (!BuildConfig.DEBUG) return
        if (Build.VERSION.SDK_INT < SDK_INT_ANDROID_17) return
        try {
            val policy = StrictMode.VmPolicy.Builder()
            StrictMode.VmPolicy.Builder::class.java
                .getMethod("detectImplicitUriPermissionGrant")
                .invoke(policy)
            StrictMode.setVmPolicy(policy.penaltyLog().build())
            JL_Log.d(
                TAG, "enableImplicitUriPermissionGrantCheck",
                "enabled. 命中时 logcat 过滤 \"Please set the grant explicitly in the app\""
            )
        } catch (ignore: NoSuchMethodException) {
            //预期：运行在 API 37 以下的设备
        } catch (e: InvocationTargetException) {
            JL_Log.w(TAG, "enableImplicitUriPermissionGrantCheck", "invoke failed. ${e.cause}")
        } catch (e: Exception) {
            JL_Log.w(TAG, "enableImplicitUriPermissionGrantCheck", "exception. ${e.message}")
        }
    }

    /**
     * 退出原因常量转可读字符串
     */
    private fun reasonName(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_ANR -> "ANR"
        ApplicationExitInfo.REASON_CRASH -> "CRASH"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "DEPENDENCY_DIED"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE_USAGE"
        ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "INITIALIZATION_FAILURE"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
        ApplicationExitInfo.REASON_OTHER -> "OTHER"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "PERMISSION_CHANGE"
        ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED"
        else -> "UNKNOWN($reason)"
    }
}
