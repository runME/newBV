package dev.frost819.newbv.data.datastore

import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.CoroutineScope
import java.io.File

/**
 * 创建偏好设置用的 [DataStore]。
 *
 * 带损坏恢复。电视盒子经常被直接断电，写了一半的文件在下次启动时读不出来：没有这个处理器的话，
 * [Prefs.init] 会在 Application.onCreate 里抛异常，之后每次启动都崩，用户只能清掉应用数据。
 * 损坏时按空偏好重新开始——设置和登录态丢失，但应用还能用。
 *
 * @param file 偏好文件
 * @param scope DataStore 读写文件所用的协程作用域
 */
fun createPrefsDataStore(
    file: File,
    scope: CoroutineScope,
): DataStore<Preferences> =
    PreferenceDataStoreFactory.create(
        scope = scope,
        corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
        produceFile = { file },
    )
