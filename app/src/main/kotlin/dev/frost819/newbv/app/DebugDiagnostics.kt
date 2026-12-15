package dev.frost819.newbv.app

import android.os.StrictMode

/**
 * debug 包专用的 StrictMode 配置。
 *
 * 只在 [BuildConfig.DEBUG] 下由 [BVApplication.onCreate] 调用，preview / release 不受影响。
 * 只开 penaltyLog：违规写进 Logcat（系统用 StrictMode 自己的标签直接写，不经 Loggers——它是系统设施，
 * 且只在 debug 包里存在），不弹窗、不杀进程。盒子上的 debug 包要能一直用下去，
 * 违规是给人看 Logcat 的线索，不是测试断言。
 *
 * 只用 API 21 就有的检测项（lint 的 NewApi 会盯着）：线程侧 [StrictMode.ThreadPolicy.Builder.detectAll]
 * 加 penaltyLog；VM 侧 Activity 泄漏、Closable / SQLite 对象泄漏、`file://` URI 暴露。
 * `detectLeakedRegistrationObjects` / `detectUnsafeIntentLaunch` 是 API 31 的，minSdk 21 下不碰。
 */
internal fun installStrictMode() {
    StrictMode.setThreadPolicy(
        StrictMode.ThreadPolicy
            .Builder()
            .detectAll()
            .penaltyLog()
            .build(),
    )
    StrictMode.setVmPolicy(
        StrictMode.VmPolicy
            .Builder()
            .detectActivityLeaks()
            .detectLeakedClosableObjects()
            .detectLeakedSqlLiteObjects()
            .detectFileUriExposure()
            .penaltyLog()
            .build(),
    )
}
