package dev.frost819.newbv.app.viewmodel.settings

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.viewModelScope
import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.app.data.BlockRepository
import dev.frost819.newbv.app.data.BlockedUser
import dev.frost819.newbv.data.datastore.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.io.File

/**
 * 屏蔽管理 ViewModel 的单元测试：拉黑开关。导出 / 导入在 [BackupViewModelTest]。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class BlockViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    companion object {
        @JvmStatic
        @BeforeAll
        fun initPrefs() {
            Prefs.resetForTesting()
            val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
            val file = File.createTempFile("test_block_vm", ".preferences_pb")
            file.deleteOnExit()
            Prefs.init(PreferenceDataStoreFactory.create(scope = scope, produceFile = { file }))
        }

        @JvmStatic
        @AfterAll
        fun cleanup() {
            // Leave Prefs initialized to avoid async write exceptions
        }
    }

    private lateinit var viewModel: BlockViewModel

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        runBlocking { Prefs.clear() }
        viewModel = BlockViewModel(BlockRepository())
    }

    @AfterEach
    fun tearDown() {
        viewModel.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    @Test
    fun `toggleBlock blocks then unblocks and ignores invalid mids`() {
        assertThat(viewModel.isBlocked(42L)).isFalse()

        assertThat(viewModel.toggleBlock(mid = 42L, name = "UP 甲")).isTrue()
        assertThat(viewModel.isBlocked(42L)).isTrue()
        assertThat(viewModel.blockedUsers.value).containsExactly(BlockedUser(42L, "UP 甲"))

        assertThat(viewModel.toggleBlock(mid = 42L, name = "UP 甲")).isFalse()
        assertThat(viewModel.isBlocked(42L)).isFalse()
        assertThat(viewModel.toggleBlock(mid = 0L, name = "无效")).isFalse()
    }

    @Test
    fun `unblock removes the user`() {
        viewModel.toggleBlock(mid = 42L, name = "UP 甲")

        viewModel.unblock(42L)

        assertThat(viewModel.blockedUsers.value).isEmpty()
    }
}
