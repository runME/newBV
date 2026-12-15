package dev.frost819.newbv.app.viewmodel.settings

import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.frost819.newbv.app.data.BlockRepository
import dev.frost819.newbv.app.data.BlockedUser
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

/**
 * 屏蔽管理：用户黑名单的增删。
 *
 * 供两处使用：播放器的交互弹窗（拉黑当前 UP）和设置页「屏蔽管理」。
 * 设置、黑名单和弹幕规则的备份在 [BackupViewModel]。
 *
 * @param blockRepository 黑名单
 */
@HiltViewModel
class BlockViewModel
    @Inject
    constructor(
        private val blockRepository: BlockRepository,
    ) : ViewModel() {
        /** 黑名单，按 mid 升序。 */
        val blockedUsers: StateFlow<List<BlockedUser>> = blockRepository.blockedUsers

        /** 这个 UP 是否在黑名单里。 */
        fun isBlocked(mid: Long?): Boolean = blockRepository.isBlocked(mid)

        /**
         * 拉黑 / 取消拉黑一个 UP。
         *
         * @param mid UP 主 mid
         * @param name UP 主名字，只用于设置页展示
         * @return 操作后是否在黑名单里
         */
        fun toggleBlock(
            mid: Long,
            name: String,
        ): Boolean {
            if (mid <= 0L) return false
            if (blockRepository.isBlocked(mid)) {
                blockRepository.unblock(mid)
                return false
            }
            blockRepository.block(mid = mid, name = name)
            return true
        }

        /**
         * 取消拉黑。
         *
         * @param mid UP 主 mid
         */
        fun unblock(mid: Long) = blockRepository.unblock(mid)
    }
