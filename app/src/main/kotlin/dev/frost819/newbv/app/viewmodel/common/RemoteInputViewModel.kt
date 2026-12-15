package dev.frost819.newbv.app.viewmodel.common

import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.frost819.newbv.app.network.RemoteInputService
import javax.inject.Inject

/**
 * 把 [RemoteInputService] 交给界面用的 ViewModel：Composable 里拿不到单例，只能经它转手。
 *
 * 服务本身是进程级的，这个 ViewModel 只是它的一个把手——放在哪个页面、活多久都不影响别的页面。
 */
@HiltViewModel
class RemoteInputViewModel
    @Inject
    constructor(
        val service: RemoteInputService,
    ) : ViewModel()
