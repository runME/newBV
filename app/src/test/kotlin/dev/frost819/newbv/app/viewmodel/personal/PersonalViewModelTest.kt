package dev.frost819.newbv.app.viewmodel.personal

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import app.cash.turbine.test
import com.google.common.truth.Truth.assertThat
import dev.frost819.newbv.app.data.AccountRepositoryImpl
import dev.frost819.newbv.app.data.AccountUiState
import dev.frost819.newbv.app.data.VideoInfoRepository
import dev.frost819.newbv.app.entity.player.PlayQueueOrder
import dev.frost819.newbv.app.util.FakeAndroidMainDispatcher
import dev.frost819.newbv.biliapi.entity.FavoriteFolderData
import dev.frost819.newbv.biliapi.entity.FavoriteFolderMetadata
import dev.frost819.newbv.biliapi.entity.FavoriteItem
import dev.frost819.newbv.biliapi.entity.FavoriteItemType
import dev.frost819.newbv.biliapi.entity.Upper
import dev.frost819.newbv.biliapi.entity.season.FollowingSeason
import dev.frost819.newbv.biliapi.entity.season.FollowingSeasonData
import dev.frost819.newbv.biliapi.entity.season.FollowingSeasonStatus
import dev.frost819.newbv.biliapi.entity.season.FollowingSeasonType
import dev.frost819.newbv.biliapi.entity.user.HistoryData
import dev.frost819.newbv.biliapi.entity.user.HistoryItem
import dev.frost819.newbv.biliapi.entity.user.HistoryItemType
import dev.frost819.newbv.biliapi.entity.user.HistorySearchPage
import dev.frost819.newbv.biliapi.entity.user.ToViewData
import dev.frost819.newbv.biliapi.entity.user.ToViewItem
import dev.frost819.newbv.biliapi.entity.user.ToViewItemType
import dev.frost819.newbv.biliapi.repositories.FavoriteRepository
import dev.frost819.newbv.biliapi.repositories.HistoryRepository
import dev.frost819.newbv.biliapi.repositories.SeasonRepository
import dev.frost819.newbv.biliapi.repositories.ToViewRepository
import dev.frost819.newbv.data.datastore.Prefs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.io.File

/**
 * [PersonalViewModel] 的单元测试。
 *
 * 验证稍后再看、历史、收藏、追番四个 Tab 的数据加载、分页、刷新、筛选逻辑。
 * 使用 MockK mock 四个 Repository。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PersonalViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    private lateinit var toViewRepo: ToViewRepository
    private lateinit var historyRepo: HistoryRepository
    private lateinit var favoriteRepo: FavoriteRepository
    private lateinit var seasonRepo: SeasonRepository
    private lateinit var accountRepo: AccountRepositoryImpl
    private lateinit var accountState: MutableStateFlow<AccountUiState>
    private lateinit var videoInfoRepository: VideoInfoRepository
    private lateinit var viewModel: PersonalViewModel

    companion object {
        private lateinit var testDataStore: DataStore<Preferences>

        @JvmStatic
        @BeforeAll
        fun initPrefs() {
            Prefs.resetForTesting()
            val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
            val file = File.createTempFile("test_personal_vm", ".preferences_pb")
            file.deleteOnExit()
            testDataStore =
                PreferenceDataStoreFactory.create(
                    scope = scope,
                    produceFile = { file },
                )
            Prefs.init(testDataStore)
            Prefs.isLogin = true
        }

        @JvmStatic
        @AfterAll
        fun cleanup() {
        }
    }

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        Prefs.isLogin = true
        toViewRepo = mockk()
        historyRepo = mockk()
        favoriteRepo = mockk()
        seasonRepo = mockk()
        accountState = MutableStateFlow(AccountUiState(isLogin = true, uid = 7L))
        accountRepo = mockk()
        every { accountRepo.uiState } returns accountState
        // 用真实的仓库：「播放全部」的队列写进它，用例直接看播放列表
        videoInfoRepository = VideoInfoRepository(mockk())
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createViewModel(): PersonalViewModel {
        viewModel =
            PersonalViewModel(
                toViewRepository = toViewRepo,
                historyRepository = historyRepo,
                favoriteRepository = favoriteRepo,
                seasonRepository = seasonRepo,
                accountRepository = accountRepo,
                videoInfoRepository = videoInfoRepository,
            )
        return viewModel
    }

    private fun fakeToViewItem(
        aid: Long,
        progress: Int = 100,
        duration: Int = 300,
    ) = ToViewItem(
        oid = aid,
        bvid = "BV$aid",
        cid = aid * 10,
        kid = 0,
        epid = null,
        seasonId = null,
        title = "视频 $aid",
        cover = "http://example.com/cover.jpg",
        author = "UP主",
        mid = 100L,
        duration = duration,
        progress = progress,
        type = ToViewItemType.Archive,
    )

    private fun fakeToViewData(items: List<ToViewItem>) =
        ToViewData(
            cursor = 0,
            data = items,
        )

    private fun fakeHistoryItem(
        aid: Long,
        progress: Int = 100,
        duration: Int = 300,
    ) = HistoryItem(
        oid = aid,
        bvid = "BV$aid",
        cid = aid * 10,
        kid = 0,
        epid = null,
        seasonId = null,
        title = "历史 $aid",
        cover = "http://example.com/cover.jpg",
        author = "UP主",
        mid = 100L,
        duration = duration,
        progress = progress,
        type = HistoryItemType.Archive,
    )

    private fun fakeHistoryData(
        items: List<HistoryItem>,
        cursor: Long,
    ) = HistoryData(
        cursor = cursor,
        data = items,
    )

    private fun fakeFolder(
        id: Long,
        title: String = "收藏夹$id",
    ) = FavoriteFolderMetadata(
        id = id,
        fid = id,
        mid = 1L,
        title = title,
        cover = null,
        videoInThisFav = false,
        mediaCount = 10,
    )

    private fun fakeFavoriteItem(id: Long) =
        FavoriteItem(
            id = id,
            type = FavoriteItemType.Video,
            title = "收藏 $id",
            cover = "http://example.com/cover.jpg",
            intro = "",
            page = 1,
            duration = 300,
            upper = Upper(mid = 100L, name = "UP主", face = ""),
            link = "",
            pubtime = 0L,
            bvid = "BV$id",
        )

    private fun fakeFavoriteFolderData(
        items: List<FavoriteItem>,
        hasMore: Boolean,
    ) = FavoriteFolderData(
        info = fakeFolder(1),
        medias = items,
        hasMore = hasMore,
    )

    private fun fakeFollowingSeason(id: Int) =
        FollowingSeason(
            seasonId = id,
            title = "番剧 $id",
            cover = "http://example.com/cover.jpg",
        )

    private fun fakeFollowingSeasonData(
        items: List<FollowingSeason>,
        total: Int,
    ) = FollowingSeasonData(
        list = items,
        total = total,
    )

    // region ToView

    @Test
    fun `loadToView loads items successfully`() =
        runTest(testDispatcher) {
            val items = listOf(fakeToViewItem(1), fakeToViewItem(2))
            coEvery { toViewRepo.getToView(any(), any()) } returns fakeToViewData(items)

            val vm = createViewModel()
            advanceUntilIdle()

            assertThat(vm.toViewItems).hasSize(2)
            assertThat(vm.uiState.value.toViewLoading).isFalse()
            assertThat(vm.uiState.value.toViewError).isFalse()
        }

    @Test
    fun `loadToView sets error on failure`() =
        runTest(testDispatcher) {
            coEvery { toViewRepo.getToView(any(), any()) } throws RuntimeException("network error")

            val vm = createViewModel()
            advanceUntilIdle()

            assertThat(vm.toViewItems).isEmpty()
            assertThat(vm.uiState.value.toViewError).isTrue()
            assertThat(vm.uiState.value.toViewLoading).isFalse()
        }

    @Test
    fun `delToView removes item from list`() =
        runTest(testDispatcher) {
            val items = listOf(fakeToViewItem(1), fakeToViewItem(2))
            coEvery { toViewRepo.getToView(any(), any()) } returns fakeToViewData(items)
            coEvery { toViewRepo.delToView(any(), any(), any()) } returns Unit

            val vm = createViewModel()
            advanceUntilIdle()

            vm.delToView(aid = 1)
            advanceUntilIdle()

            assertThat(vm.toViewItems).hasSize(1)
            assertThat(vm.toViewItems[0].oid).isEqualTo(2)
        }

    @Test
    fun `refreshToView clears and reloads`() =
        runTest(testDispatcher) {
            val items1 = listOf(fakeToViewItem(1))
            coEvery { toViewRepo.getToView(any(), any()) } returns fakeToViewData(items1)

            val vm = createViewModel()
            advanceUntilIdle()

            assertThat(vm.toViewItems).hasSize(1)

            val items2 = listOf(fakeToViewItem(3), fakeToViewItem(4))
            coEvery { toViewRepo.getToView(any(), any()) } returns fakeToViewData(items2)

            vm.refreshToView()
            advanceUntilIdle()

            assertThat(vm.toViewItems).hasSize(2)
            assertThat(vm.toViewItems[0].oid).isEqualTo(3)
        }

    // endregion

    // region History

    @Test
    fun `loadHistory loads items with cursor pagination`() =
        runTest(testDispatcher) {
            val items1 = listOf(fakeHistoryItem(1), fakeHistoryItem(2))
            coEvery { historyRepo.getHistories(0, any()) } returns fakeHistoryData(items1, cursor = 100)

            val vm = createViewModel()
            advanceUntilIdle()

            assertThat(vm.uiState.value.historyItems).hasSize(2)
            assertThat(vm.uiState.value.historyHasMore).isTrue()
        }

    @Test
    fun `loadHistory stops when cursor is 0`() =
        runTest(testDispatcher) {
            val items = listOf(fakeHistoryItem(1))
            coEvery { historyRepo.getHistories(any(), any()) } returns fakeHistoryData(items, cursor = 0)

            val vm = createViewModel()
            advanceUntilIdle()

            assertThat(vm.uiState.value.historyItems).hasSize(1)
            assertThat(vm.uiState.value.historyHasMore).isFalse()
        }

    @Test
    fun `loadHistory sets error on failure`() =
        runTest(testDispatcher) {
            coEvery { historyRepo.getHistories(any(), any()) } throws RuntimeException("error")

            val vm = createViewModel()
            advanceUntilIdle()

            assertThat(vm.uiState.value.historyItems).isEmpty()
            assertThat(vm.uiState.value.historyError).isTrue()
        }

    @Test
    fun `refreshHistory resets cursor and reloads`() =
        runTest(testDispatcher) {
            val items1 = listOf(fakeHistoryItem(1))
            coEvery { historyRepo.getHistories(0, any()) } returns fakeHistoryData(items1, cursor = 100)

            val vm = createViewModel()
            advanceUntilIdle()

            val items2 = listOf(fakeHistoryItem(2))
            coEvery { historyRepo.getHistories(0, any()) } returns fakeHistoryData(items2, cursor = 0)

            vm.refreshHistory()
            advanceUntilIdle()

            assertThat(vm.uiState.value.historyItems).hasSize(1)
            assertThat(
                vm.uiState.value.historyItems[0]
                    .oid,
            ).isEqualTo(2)
            assertThat(vm.uiState.value.historyHasMore).isFalse()
        }

    @Test
    fun `mergeHistory prepends new items and updates existing ones in place`() {
        val watched = fakeHistoryItem(1, progress = 10)
        val second = fakeHistoryItem(2)
        val third = fakeHistoryItem(3)
        val current = listOf(watched, second, third)
        // 服务端第一页：新看的 9 排最前，1 的进度已更新
        val firstPage = listOf(fakeHistoryItem(9), watched.copy(progress = 200), second)

        val merged = mergeHistory(current, firstPage)

        // 已有记录保持原位置，新记录只插在最前面
        assertThat(merged.map { it.oid }).containsExactly(9L, 1L, 2L, 3L).inOrder()
        assertThat(merged[1].progress).isEqualTo(200)
        assertThat(merged[2]).isSameInstanceAs(second)
        assertThat(merged[3]).isSameInstanceAs(third)
    }

    @Test
    fun `mergeHistory returns the same list when nothing changed`() {
        val current = listOf(fakeHistoryItem(1), fakeHistoryItem(2))
        val firstPage = listOf(fakeHistoryItem(1), fakeHistoryItem(2))

        assertThat(mergeHistory(current, firstPage)).isSameInstanceAs(current)
    }

    @Test
    fun `syncHistory prepends newly watched items and keeps the pagination cursor`() =
        runTest(testDispatcher) {
            var firstPage = fakeHistoryData(listOf(fakeHistoryItem(1), fakeHistoryItem(2)), cursor = 100)
            coEvery { historyRepo.getHistories(0, any()) } coAnswers { firstPage }
            coEvery { historyRepo.getHistories(100, any()) } returns
                fakeHistoryData(listOf(fakeHistoryItem(3)), cursor = 0)

            val vm = createViewModel()
            advanceUntilIdle()
            assertThat(
                vm.uiState.value.historyItems
                    .map { it.oid },
            ).containsExactly(1L, 2L).inOrder()

            // When: 看过视频 9 后回到历史页，第一页多了一条新记录
            firstPage = fakeHistoryData(listOf(fakeHistoryItem(9), fakeHistoryItem(1)), cursor = 100)
            vm.syncHistory()
            advanceUntilIdle()

            // Then: 列表没有被清空，新记录插在最前面
            assertThat(
                vm.uiState.value.historyItems
                    .map { it.oid },
            ).containsExactly(9L, 1L, 2L).inOrder()

            // 翻页仍从原来的游标继续
            vm.loadHistory()
            advanceUntilIdle()
            coVerify(exactly = 1) { historyRepo.getHistories(100, any()) }
            assertThat(
                vm.uiState.value.historyItems
                    .map { it.oid },
            ).containsExactly(9L, 1L, 2L, 3L).inOrder()
        }

    @Test
    fun `syncHistory does not touch the list when the first page is unchanged`() =
        runTest(testDispatcher) {
            val firstPage = fakeHistoryData(listOf(fakeHistoryItem(1), fakeHistoryItem(2)), cursor = 100)
            coEvery { historyRepo.getHistories(0, any()) } returns firstPage

            val vm = createViewModel()
            advanceUntilIdle()
            val loaded = vm.uiState.value.historyItems

            vm.syncHistory()
            advanceUntilIdle()

            assertThat(vm.uiState.value.historyItems).isSameInstanceAs(loaded)
        }

    @Test
    fun `syncHistory bootstraps the list when the initial load failed`() =
        runTest(testDispatcher) {
            coEvery { historyRepo.getHistories(any(), any()) } throws RuntimeException("error")

            val vm = createViewModel()
            advanceUntilIdle()
            assertThat(vm.uiState.value.historyItems).isEmpty()
            assertThat(vm.uiState.value.historyError).isTrue()

            coEvery { historyRepo.getHistories(0, any()) } returns
                fakeHistoryData(listOf(fakeHistoryItem(1), fakeHistoryItem(2)), cursor = 100)
            coEvery { historyRepo.getHistories(100, any()) } returns
                fakeHistoryData(listOf(fakeHistoryItem(3)), cursor = 0)

            vm.syncHistory()
            advanceUntilIdle()

            assertThat(
                vm.uiState.value.historyItems
                    .map { it.oid },
            ).containsExactly(1L, 2L).inOrder()
            assertThat(vm.uiState.value.historyHasMore).isTrue()

            // 以第一页为准建立分页游标，后续翻页从第一页之后继续
            vm.loadHistory()
            advanceUntilIdle()
            assertThat(
                vm.uiState.value.historyItems
                    .map { it.oid },
            ).containsExactly(1L, 2L, 3L).inOrder()
            assertThat(vm.uiState.value.historyHasMore).isFalse()
        }

    // endregion

    // region Favorite

    @Test
    fun `loadFavoriteFolders loads folders and first folder items`() =
        runTest(testDispatcher) {
            val folders = listOf(fakeFolder(1), fakeFolder(2))
            val items = listOf(fakeFavoriteItem(10), fakeFavoriteItem(11))
            coEvery { favoriteRepo.getAllFavoriteFolderMetadataList(any(), any(), any(), any()) } returns folders
            coEvery { favoriteRepo.getFavoriteFolderData(any(), any(), any(), any()) } returns
                fakeFavoriteFolderData(items, hasMore = false)

            val vm = createViewModel()
            advanceUntilIdle()

            assertThat(vm.uiState.value.favoriteFolders).hasSize(2)
            assertThat(vm.uiState.value.currentFolderId).isEqualTo(1)
            assertThat(vm.uiState.value.favoriteItems).hasSize(2)
        }

    @Test
    fun `loadFavoriteItems switches folder and loads new items`() =
        runTest(testDispatcher) {
            val folders = listOf(fakeFolder(1), fakeFolder(2))
            val items1 = listOf(fakeFavoriteItem(10))
            coEvery { favoriteRepo.getAllFavoriteFolderMetadataList(any(), any(), any(), any()) } returns folders
            coEvery { favoriteRepo.getFavoriteFolderData(any(), any(), any(), any()) } returns
                fakeFavoriteFolderData(items1, hasMore = false)

            val vm = createViewModel()
            advanceUntilIdle()

            assertThat(vm.uiState.value.currentFolderId).isEqualTo(1)
            assertThat(vm.uiState.value.favoriteItems).hasSize(1)

            val items2 = listOf(fakeFavoriteItem(20), fakeFavoriteItem(21))
            coEvery { favoriteRepo.getFavoriteFolderData(2, any(), any(), any()) } returns
                fakeFavoriteFolderData(items2, hasMore = false)

            vm.loadFavoriteItems(2, forceRefresh = true)
            advanceUntilIdle()

            assertThat(vm.uiState.value.currentFolderId).isEqualTo(2)
            assertThat(vm.uiState.value.favoriteItems).hasSize(2)
            assertThat(
                vm.uiState.value.favoriteItems[0]
                    .id,
            ).isEqualTo(20)
        }

    @Test
    fun `loadFavoriteFolders sets error on failure`() =
        runTest(testDispatcher) {
            coEvery { favoriteRepo.getAllFavoriteFolderMetadataList(any(), any(), any(), any()) } throws
                RuntimeException("error")

            val vm = createViewModel()
            advanceUntilIdle()

            assertThat(vm.uiState.value.favoriteFolders).isEmpty()
            assertThat(vm.uiState.value.favoriteError).isTrue()
        }

    @Test
    fun `loadFavoriteFolders loads first folder items when nested launch runs inline`() {
        // 生产环境 viewModelScope 基于 Dispatchers.Main.immediate：收藏夹请求返回后协程经主线程消息队列恢复，
        // 这一步里 launch 出的列表加载会内联执行。StandardTestDispatcher 下嵌套 launch 总是排队，
        // 测不出「列表加载被尚未清除的 loading 标志拦掉」，因此用模拟主线程语义的调度器
        val mainDispatcher = FakeAndroidMainDispatcher()
        Dispatchers.setMain(mainDispatcher)
        val folders = listOf(fakeFolder(1), fakeFolder(2))
        val items = listOf(fakeFavoriteItem(10), fakeFavoriteItem(11))
        val pendingFolders = CompletableDeferred<List<FavoriteFolderMetadata>>()
        coEvery { favoriteRepo.getAllFavoriteFolderMetadataList(any(), any(), any(), any()) } coAnswers {
            pendingFolders.await()
        }
        coEvery { favoriteRepo.getFavoriteFolderData(1, any(), any(), any()) } returns
            fakeFavoriteFolderData(items, hasMore = false)

        // Given: 收藏夹请求挂起中
        val vm = createViewModel()
        mainDispatcher.runUntilIdle()
        assertThat(vm.uiState.value.favoriteLoading).isTrue()

        // When: 收藏夹请求返回，协程经消息队列恢复
        pendingFolders.complete(folders)
        mainDispatcher.runUntilIdle()

        // Then: 第一个收藏夹的视频被加载出来
        assertThat(vm.uiState.value.favoriteFolders).containsExactlyElementsIn(folders).inOrder()
        assertThat(vm.uiState.value.currentFolderId).isEqualTo(1)
        assertThat(vm.uiState.value.favoriteItems).containsExactlyElementsIn(items)
        assertThat(vm.uiState.value.favoriteLoading).isFalse()
    }

    @Test
    fun `loadFavoriteItems cancels in-flight load when switching to another folder`() =
        runTest(testDispatcher) {
            val folders = listOf(fakeFolder(1), fakeFolder(2))
            coEvery { favoriteRepo.getAllFavoriteFolderMetadataList(any(), any(), any(), any()) } returns folders
            val pendingFirstFolder = CompletableDeferred<FavoriteFolderData>()
            coEvery { favoriteRepo.getFavoriteFolderData(1, any(), any(), any()) } coAnswers {
                pendingFirstFolder.await()
            }
            val items2 = listOf(fakeFavoriteItem(20))
            coEvery { favoriteRepo.getFavoriteFolderData(2, any(), any(), any()) } returns
                fakeFavoriteFolderData(items2, hasMore = false)

            val vm = createViewModel()
            runCurrent()

            // Given: 文件夹 1 的请求仍挂起
            assertThat(vm.uiState.value.favoriteItems).isEmpty()
            assertThat(vm.uiState.value.favoriteLoading).isTrue()

            // When: 切换到文件夹 2
            vm.loadFavoriteItems(2, forceRefresh = true)
            runCurrent()

            // Then: 文件夹 2 的内容直接显示
            assertThat(vm.uiState.value.currentFolderId).isEqualTo(2)
            assertThat(vm.uiState.value.favoriteItems).containsExactlyElementsIn(items2)
            assertThat(vm.uiState.value.favoriteLoading).isFalse()

            // 旧请求此时才返回：已被取消，不会覆盖文件夹 2 的内容
            pendingFirstFolder.complete(
                fakeFavoriteFolderData(listOf(fakeFavoriteItem(10)), hasMore = false),
            )
            runCurrent()

            assertThat(vm.uiState.value.favoriteItems).containsExactlyElementsIn(items2)
        }

    @Test
    fun `refreshFavorite cancels in-flight folder load and reloads`() =
        runTest(testDispatcher) {
            val pendingFolders = CompletableDeferred<List<FavoriteFolderMetadata>>()
            coEvery { favoriteRepo.getAllFavoriteFolderMetadataList(any(), any(), any(), any()) } coAnswers {
                pendingFolders.await()
            }

            val vm = createViewModel()
            runCurrent()

            // Given: 收藏夹列表请求挂起中
            assertThat(vm.uiState.value.favoriteLoading).isTrue()

            val folders = listOf(fakeFolder(7))
            val items = listOf(fakeFavoriteItem(70))
            coEvery { favoriteRepo.getAllFavoriteFolderMetadataList(any(), any(), any(), any()) } returns folders
            coEvery { favoriteRepo.getFavoriteFolderData(7, any(), any(), any()) } returns
                fakeFavoriteFolderData(items, hasMore = false)

            // When
            vm.refreshFavorite()
            runCurrent()

            // Then
            assertThat(vm.uiState.value.favoriteFolders).containsExactlyElementsIn(folders)
            assertThat(vm.uiState.value.favoriteItems).containsExactlyElementsIn(items)
            assertThat(vm.uiState.value.favoriteLoading).isFalse()
        }

    // endregion

    // region FollowingSeason

    @Test
    fun `loadFollowingSeasons loads items with pagination`() =
        runTest(testDispatcher) {
            val seasons = listOf(fakeFollowingSeason(1), fakeFollowingSeason(2))
            coEvery { seasonRepo.getFollowingSeasons(any(), any(), any(), any(), any()) } returns
                fakeFollowingSeasonData(seasons, total = 5)

            val vm = createViewModel()
            advanceUntilIdle()

            assertThat(vm.uiState.value.followingSeasons).hasSize(2)
            assertThat(vm.uiState.value.followingHasMore).isTrue()
        }

    @Test
    fun `loadFollowingSeasons stops when all loaded`() =
        runTest(testDispatcher) {
            val seasons = listOf(fakeFollowingSeason(1), fakeFollowingSeason(2))
            coEvery { seasonRepo.getFollowingSeasons(any(), any(), any(), any(), any()) } returns
                fakeFollowingSeasonData(seasons, total = 2)

            val vm = createViewModel()
            advanceUntilIdle()

            assertThat(vm.uiState.value.followingSeasons).hasSize(2)
            assertThat(vm.uiState.value.followingHasMore).isFalse()
        }

    @Test
    fun `loadFollowingSeasons sets error on failure`() =
        runTest(testDispatcher) {
            coEvery { seasonRepo.getFollowingSeasons(any(), any(), any(), any(), any()) } throws
                RuntimeException("error")

            val vm = createViewModel()
            advanceUntilIdle()

            assertThat(vm.uiState.value.followingSeasons).isEmpty()
            assertThat(vm.uiState.value.followingError).isTrue()
        }

    @Test
    fun `setFollowingFilter resets and reloads with new filter`() =
        runTest(testDispatcher) {
            val seasons1 = listOf(fakeFollowingSeason(1))
            coEvery { seasonRepo.getFollowingSeasons(any(), any(), any(), any(), any()) } returns
                fakeFollowingSeasonData(seasons1, total = 1)

            val vm = createViewModel()
            advanceUntilIdle()

            assertThat(vm.uiState.value.followingSeasons).hasSize(1)

            val seasons2 = listOf(fakeFollowingSeason(10), fakeFollowingSeason(11))
            coEvery { seasonRepo.getFollowingSeasons(any(), any(), any(), any(), any()) } returns
                fakeFollowingSeasonData(seasons2, total = 2)

            vm.setFollowingFilter(FollowingSeasonType.Cinema, FollowingSeasonStatus.Watching)
            advanceUntilIdle()

            assertThat(vm.uiState.value.followingType).isEqualTo(FollowingSeasonType.Cinema)
            assertThat(vm.uiState.value.followingStatus).isEqualTo(FollowingSeasonStatus.Watching)
            assertThat(vm.uiState.value.followingSeasons).hasSize(2)
        }

    // endregion

    // region refresh(tab)

    @Test
    fun `refresh dispatches to correct tab method`() =
        runTest(testDispatcher) {
            val items = listOf(fakeToViewItem(1))
            coEvery { toViewRepo.getToView(any(), any()) } returns fakeToViewData(items)

            val vm = createViewModel()
            advanceUntilIdle()

            val newItems = listOf(fakeToViewItem(99))
            coEvery { toViewRepo.getToView(any(), any()) } returns fakeToViewData(newItems)

            vm.refresh(dev.frost819.newbv.data.datastore.PersonalTopNavItem.ToView)
            advanceUntilIdle()

            assertThat(vm.toViewItems[0].oid).isEqualTo(99)
        }

    // endregion

    @Test
    fun `delToView with viewed true removes item from list`() =
        runTest(testDispatcher) {
            val items = listOf(fakeToViewItem(1), fakeToViewItem(2))
            coEvery { toViewRepo.getToView(any(), any()) } returns fakeToViewData(items)
            coEvery { toViewRepo.delToView(any(), any(), any()) } returns Unit

            val vm = createViewModel()
            advanceUntilIdle()

            vm.delToView(aid = 1, viewed = true)
            advanceUntilIdle()

            coVerify { toViewRepo.delToView(aid = 1, viewed = true, preferApiType = any()) }
            assertThat(vm.toViewItems).hasSize(1)
            assertThat(vm.toViewItems[0].oid).isEqualTo(2)
        }

    @Test
    fun `loadHistory is no-op when already loading`() =
        runTest(testDispatcher) {
            coEvery { historyRepo.getHistories(any(), any()) } returns
                fakeHistoryData(
                    listOf(fakeHistoryItem(1)),
                    cursor = 100,
                )
            val vm = createViewModel()
            advanceUntilIdle()

            vm.loadHistory()
            advanceUntilIdle()

            coVerify(exactly = 2) { historyRepo.getHistories(any(), any()) }
        }

    @Test
    fun `loadHistory is no-op when hasMore is false`() =
        runTest(testDispatcher) {
            coEvery { historyRepo.getHistories(any(), any()) } returns
                fakeHistoryData(
                    listOf(fakeHistoryItem(1)),
                    cursor = 0,
                )
            val vm = createViewModel()
            advanceUntilIdle()

            assertThat(vm.uiState.value.historyHasMore).isFalse()

            vm.loadHistory()
            advanceUntilIdle()

            coVerify(exactly = 1) { historyRepo.getHistories(any(), any()) }
        }

    @Test
    fun `loadFavoriteItems pagination loads multiple pages`() =
        runTest(testDispatcher) {
            val folders = listOf(fakeFolder(1))
            coEvery { favoriteRepo.getAllFavoriteFolderMetadataList(any(), any(), any(), any()) } returns folders
            coEvery { favoriteRepo.getFavoriteFolderData(any(), any(), any(), any()) } returns
                fakeFavoriteFolderData(listOf(fakeFavoriteItem(10)), hasMore = true)

            val vm = createViewModel()
            advanceUntilIdle()

            assertThat(vm.uiState.value.favoriteItems).hasSize(1)

            vm.loadFavoriteItems(1)
            advanceUntilIdle()

            assertThat(vm.uiState.value.favoriteItems).hasSize(2)
        }

    @Test
    fun `loadFavoriteItems filters non-video items`() =
        runTest(testDispatcher) {
            val folders = listOf(fakeFolder(1))
            val videoItem = fakeFavoriteItem(10)
            val nonVideoItem = fakeFavoriteItem(11).copy(type = FavoriteItemType.Audio)
            coEvery { favoriteRepo.getAllFavoriteFolderMetadataList(any(), any(), any(), any()) } returns folders
            coEvery { favoriteRepo.getFavoriteFolderData(any(), any(), any(), any()) } returns
                FavoriteFolderData(info = fakeFolder(1), medias = listOf(videoItem, nonVideoItem), hasMore = false)

            val vm = createViewModel()
            advanceUntilIdle()

            assertThat(vm.uiState.value.favoriteItems).hasSize(1)
            assertThat(
                vm.uiState.value.favoriteItems[0]
                    .id,
            ).isEqualTo(10)
        }

    @Test
    fun `loadFavoriteItems failure sets error`() =
        runTest(testDispatcher) {
            val folders = listOf(fakeFolder(1))
            coEvery { favoriteRepo.getAllFavoriteFolderMetadataList(any(), any(), any(), any()) } returns folders
            coEvery { favoriteRepo.getFavoriteFolderData(any(), any(), any(), any()) } throws RuntimeException("error")

            val vm = createViewModel()
            advanceUntilIdle()

            assertThat(vm.uiState.value.favoriteError).isTrue()
            assertThat(vm.uiState.value.favoriteLoading).isFalse()
        }

    @Test
    fun `refreshFavorite clears and reloads`() =
        runTest(testDispatcher) {
            val folders1 = listOf(fakeFolder(1))
            coEvery { favoriteRepo.getAllFavoriteFolderMetadataList(any(), any(), any(), any()) } returns folders1
            coEvery { favoriteRepo.getFavoriteFolderData(any(), any(), any(), any()) } returns
                fakeFavoriteFolderData(listOf(fakeFavoriteItem(10)), hasMore = false)

            val vm = createViewModel()
            advanceUntilIdle()

            assertThat(vm.uiState.value.favoriteFolders).hasSize(1)

            val folders2 = listOf(fakeFolder(2, "新收藏夹"))
            coEvery { favoriteRepo.getAllFavoriteFolderMetadataList(any(), any(), any(), any()) } returns folders2
            coEvery { favoriteRepo.getFavoriteFolderData(any(), any(), any(), any()) } returns
                fakeFavoriteFolderData(listOf(fakeFavoriteItem(20)), hasMore = false)

            vm.refreshFavorite()
            advanceUntilIdle()

            assertThat(
                vm.uiState.value.favoriteFolders[0]
                    .id,
            ).isEqualTo(2)
            assertThat(
                vm.uiState.value.favoriteItems[0]
                    .id,
            ).isEqualTo(20)
        }

    @Test
    fun `refreshFollowingSeasons clears and reloads`() =
        runTest(testDispatcher) {
            val seasons1 = listOf(fakeFollowingSeason(1))
            coEvery { seasonRepo.getFollowingSeasons(any(), any(), any(), any(), any()) } returns
                fakeFollowingSeasonData(seasons1, total = 1)

            val vm = createViewModel()
            advanceUntilIdle()

            assertThat(vm.uiState.value.followingSeasons).hasSize(1)

            val seasons2 = listOf(fakeFollowingSeason(10), fakeFollowingSeason(11))
            coEvery { seasonRepo.getFollowingSeasons(any(), any(), any(), any(), any()) } returns
                fakeFollowingSeasonData(seasons2, total = 2)

            vm.refreshFollowingSeasons()
            advanceUntilIdle()

            assertThat(vm.uiState.value.followingSeasons).hasSize(2)
            assertThat(
                vm.uiState.value.followingSeasons[0]
                    .seasonId,
            ).isEqualTo(10)
        }

    @Test
    fun `loadFollowingSeasons is no-op when already loading`() =
        runTest(testDispatcher) {
            coEvery { seasonRepo.getFollowingSeasons(any(), any(), any(), any(), any()) } returns
                fakeFollowingSeasonData(listOf(fakeFollowingSeason(1)), total = 1)

            val vm = createViewModel()
            advanceUntilIdle()

            vm.loadFollowingSeasons()
            advanceUntilIdle()

            coVerify(exactly = 1) { seasonRepo.getFollowingSeasons(any(), any(), any(), any(), any()) }
        }

    @Test
    fun `refresh History tab resets cursor and reloads`() =
        runTest(testDispatcher) {
            coEvery { historyRepo.getHistories(any(), any()) } returns
                fakeHistoryData(
                    listOf(fakeHistoryItem(1)),
                    cursor = 100,
                )
            val vm = createViewModel()
            advanceUntilIdle()

            coEvery { historyRepo.getHistories(any(), any()) } returns
                fakeHistoryData(
                    listOf(fakeHistoryItem(99)),
                    cursor = 0,
                )

            vm.refresh(dev.frost819.newbv.data.datastore.PersonalTopNavItem.History)
            advanceUntilIdle()

            assertThat(
                vm.uiState.value.historyItems[0]
                    .oid,
            ).isEqualTo(99)
            assertThat(vm.uiState.value.historyHasMore).isFalse()
        }

    @Test
    fun `refresh Favorite tab clears and reloads`() =
        runTest(testDispatcher) {
            val folders1 = listOf(fakeFolder(1))
            coEvery { favoriteRepo.getAllFavoriteFolderMetadataList(any(), any(), any(), any()) } returns folders1
            coEvery { favoriteRepo.getFavoriteFolderData(any(), any(), any(), any()) } returns
                fakeFavoriteFolderData(listOf(fakeFavoriteItem(10)), hasMore = false)

            val vm = createViewModel()
            advanceUntilIdle()

            val folders2 = listOf(fakeFolder(2))
            coEvery { favoriteRepo.getAllFavoriteFolderMetadataList(any(), any(), any(), any()) } returns folders2
            coEvery { favoriteRepo.getFavoriteFolderData(any(), any(), any(), any()) } returns
                fakeFavoriteFolderData(listOf(fakeFavoriteItem(20)), hasMore = false)

            vm.refresh(dev.frost819.newbv.data.datastore.PersonalTopNavItem.Favorite)
            advanceUntilIdle()

            assertThat(
                vm.uiState.value.favoriteFolders[0]
                    .id,
            ).isEqualTo(2)
        }

    @Test
    fun `refresh FollowingSeason tab clears and reloads`() =
        runTest(testDispatcher) {
            coEvery { seasonRepo.getFollowingSeasons(any(), any(), any(), any(), any()) } returns
                fakeFollowingSeasonData(listOf(fakeFollowingSeason(1)), total = 1)

            val vm = createViewModel()
            advanceUntilIdle()

            coEvery { seasonRepo.getFollowingSeasons(any(), any(), any(), any(), any()) } returns
                fakeFollowingSeasonData(listOf(fakeFollowingSeason(99)), total = 1)

            vm.refresh(dev.frost819.newbv.data.datastore.PersonalTopNavItem.FollowingSeason)
            advanceUntilIdle()

            assertThat(
                vm.uiState.value.followingSeasons[0]
                    .seasonId,
            ).isEqualTo(99)
        }

    @Test
    fun `init does not load data when not logged in`() =
        runTest(testDispatcher) {
            Prefs.isLogin = false
            val vm = createViewModel()
            advanceUntilIdle()

            coVerify(exactly = 0) { toViewRepo.getToView(any(), any()) }
            coVerify(exactly = 0) { historyRepo.getHistories(any(), any()) }
            coVerify(exactly = 0) { favoriteRepo.getAllFavoriteFolderMetadataList(any(), any(), any(), any()) }
            coVerify(exactly = 0) { seasonRepo.getFollowingSeasons(any(), any(), any(), any(), any()) }
        }

    @Test
    fun `loadToView is no-op when already loading`() =
        runTest(testDispatcher) {
            coEvery { toViewRepo.getToView(any(), any()) } returns
                fakeToViewData(
                    listOf(fakeToViewItem(1)),
                )
            val vm = createViewModel()
            advanceUntilIdle()

            vm.loadToView()
            advanceUntilIdle()

            coVerify(exactly = 2) { toViewRepo.getToView(any(), any()) }
        }

    // region 刷新作废进行中的加载；退出登录与换号

    @Test
    fun `refreshHistory supersedes a load more that is still in flight`() =
        runTest(testDispatcher) {
            // Given: 第一页已到（游标 100），翻页请求挂在这个游标上
            coEvery { historyRepo.getHistories(0, any()) } returns
                fakeHistoryData(listOf(fakeHistoryItem(1)), cursor = 100)
            val stalePage = CompletableDeferred<Unit>()
            coEvery { historyRepo.getHistories(100, any()) } coAnswers {
                stalePage.await()
                fakeHistoryData(listOf(fakeHistoryItem(50)), cursor = 200)
            }
            val vm = createViewModel()
            advanceUntilIdle()
            vm.loadHistory()
            runCurrent()

            // When: 翻页还在路上时按了刷新
            coEvery { historyRepo.getHistories(0, any()) } returns
                fakeHistoryData(listOf(fakeHistoryItem(9)), cursor = 300)
            vm.refreshHistory()
            runCurrent()
            stalePage.complete(Unit)
            advanceUntilIdle()

            // Then: 列表只有刷新后的第一页，游标也以它为准——下一页从 300 接着翻，不会跳页
            assertThat(
                vm.uiState.value.historyItems
                    .map { it.oid },
            ).containsExactly(9L)
            coVerify(exactly = 0) { historyRepo.getHistories(200, any()) }

            coEvery { historyRepo.getHistories(300, any()) } returns
                fakeHistoryData(listOf(fakeHistoryItem(10)), cursor = 0)
            vm.loadHistory()
            advanceUntilIdle()
            assertThat(
                vm.uiState.value.historyItems
                    .map { it.oid },
            ).containsExactly(9L, 10L).inOrder()
        }

    @Test
    fun `changing the following filter supersedes a load still in flight for the previous filter`() =
        runTest(testDispatcher) {
            val staleLoad = CompletableDeferred<Unit>()
            var calls = 0
            coEvery { seasonRepo.getFollowingSeasons(any(), any(), any(), any(), any()) } coAnswers {
                // 上一个筛选（全部）的请求挂着；新筛选（在看）的请求立即返回
                if (++calls == 1) {
                    staleLoad.await()
                    fakeFollowingSeasonData(listOf(fakeFollowingSeason(1)), total = 1)
                } else {
                    fakeFollowingSeasonData(listOf(fakeFollowingSeason(10)), total = 1)
                }
            }
            val vm = createViewModel()
            runCurrent()

            // When: 上一个筛选的请求还在路上就换了筛选
            vm.setFollowingFilter(FollowingSeasonType.Cinema, FollowingSeasonStatus.Watching)
            advanceUntilIdle()

            assertThat(
                vm.uiState.value.followingSeasons
                    .map { it.seasonId },
            ).containsExactly(10)

            staleLoad.complete(Unit)
            advanceUntilIdle()

            // Then: 上一个筛选的结果没有落进新筛选的列表
            assertThat(
                vm.uiState.value.followingSeasons
                    .map { it.seasonId },
            ).containsExactly(10)
            assertThat(vm.uiState.value.followingLoading).isFalse()
        }

    @Test
    fun `logging out clears the account's lists and drops loads still in flight`() =
        runTest(testDispatcher) {
            coEvery { historyRepo.getHistories(0, any()) } returns
                fakeHistoryData(listOf(fakeHistoryItem(1)), cursor = 0)
            coEvery { toViewRepo.getToView(any(), any()) } returns fakeToViewData(listOf(fakeToViewItem(1)))
            val vm = createViewModel()
            advanceUntilIdle()
            assertThat(vm.uiState.value.historyItems).isNotEmpty()
            assertThat(vm.toViewItems).isNotEmpty()

            val stalePage = CompletableDeferred<Unit>()
            coEvery { historyRepo.getHistories(0, any()) } coAnswers {
                stalePage.await()
                fakeHistoryData(listOf(fakeHistoryItem(50)), cursor = 0)
            }
            vm.refreshHistory()
            runCurrent()

            // When: 退出了登录
            accountState.value = AccountUiState()
            runCurrent()

            // Then: 上一个账号的数据立刻清掉
            assertThat(vm.uiState.value.isLogin).isFalse()
            assertThat(vm.uiState.value.historyItems).isEmpty()
            assertThat(vm.toViewItems).isEmpty()

            // 还挂着的请求回来之后，也不会把它们带回来
            stalePage.complete(Unit)
            advanceUntilIdle()
            assertThat(vm.uiState.value.historyItems).isEmpty()
            assertThat(vm.uiState.value.historyLoading).isFalse()
        }

    @Test
    fun `switching accounts reloads every list for the new account`() =
        runTest(testDispatcher) {
            coEvery { historyRepo.getHistories(any(), any()) } returns
                fakeHistoryData(listOf(fakeHistoryItem(1)), cursor = 0)
            coEvery { toViewRepo.getToView(any(), any()) } returns fakeToViewData(listOf(fakeToViewItem(1)))
            val vm = createViewModel()
            advanceUntilIdle()
            coVerify(exactly = 1) { historyRepo.getHistories(any(), any()) }
            coVerify(exactly = 1) { toViewRepo.getToView(any(), any()) }

            // When: 换了账号
            accountState.value = AccountUiState(isLogin = true, uid = 8L)
            advanceUntilIdle()

            // Then: 四个列表都按新账号重新加载
            coVerify(exactly = 2) { historyRepo.getHistories(any(), any()) }
            coVerify(exactly = 2) { toViewRepo.getToView(any(), any()) }
            coVerify(exactly = 2) { seasonRepo.getFollowingSeasons(any(), any(), any(), any(), any()) }
        }

    @Test
    fun `the account present when the page opens is not treated as a switch`() =
        runTest(testDispatcher) {
            // 首个值只是起点：把它当成换号的话，进页面时四个列表会被清空重载一遍
            coEvery { historyRepo.getHistories(any(), any()) } returns
                fakeHistoryData(listOf(fakeHistoryItem(1)), cursor = 0)
            val vm = createViewModel()
            advanceUntilIdle()

            coVerify(exactly = 1) { historyRepo.getHistories(any(), any()) }
        }

    @Test
    fun `switching favorite folders drops the previous folder response that still arrives after cancellation`() =
        runTest(testDispatcher) {
            // Given: 文件夹 1 的首屏请求在不可取消的调用段里挂着
            coEvery { favoriteRepo.getAllFavoriteFolderMetadataList(any(), any(), any(), any()) } returns
                listOf(fakeFolder(1), fakeFolder(2))
            val staleFirstFolder = CompletableDeferred<FavoriteFolderData>()
            coEvery { favoriteRepo.getFavoriteFolderData(1L, any(), any(), any()) } coAnswers {
                withContext(NonCancellable) { staleFirstFolder.await() }
            }
            val items2 = listOf(fakeFavoriteItem(20), fakeFavoriteItem(21))
            coEvery { favoriteRepo.getFavoriteFolderData(2L, any(), any(), any()) } returns
                fakeFavoriteFolderData(items2, hasMore = true)
            val vm = createViewModel()
            runCurrent()

            // When: 切到文件夹 2，首屏加载完
            vm.loadFavoriteItems(2, forceRefresh = true)
            runCurrent()
            assertThat(vm.uiState.value.favoriteItems).containsExactlyElementsIn(items2)

            // 旧请求此时才返回：取消没能拦住它
            staleFirstFolder.complete(
                fakeFavoriteFolderData(listOf(fakeFavoriteItem(10)), hasMore = true),
            )
            runCurrent()

            // Then: 文件夹 1 的视频没有混进文件夹 2
            assertThat(vm.uiState.value.currentFolderId).isEqualTo(2)
            assertThat(vm.uiState.value.favoriteItems).containsExactlyElementsIn(items2)

            // 翻页也从文件夹 2 的第 2 页接着走，没有被旧响应把页码顶到第 3 页
            coEvery {
                favoriteRepo.getFavoriteFolderData(
                    mediaId = 2L,
                    pageSize = any(),
                    pageNumber = 2,
                    preferApiType = any(),
                )
            } returns
                fakeFavoriteFolderData(listOf(fakeFavoriteItem(22)), hasMore = false)
            vm.loadFavoriteItems(2)
            runCurrent()
            coVerify(exactly = 1) {
                favoriteRepo.getFavoriteFolderData(
                    mediaId = 2L,
                    pageSize = any(),
                    pageNumber = 2,
                    preferApiType = any(),
                )
            }
            coVerify(exactly = 0) {
                favoriteRepo.getFavoriteFolderData(
                    mediaId = 2L,
                    pageSize = any(),
                    pageNumber = 3,
                    preferApiType = any(),
                )
            }
        }

    @Test
    fun `refreshFavorite drops the previous folder list response that still arrives after cancellation`() =
        runTest(testDispatcher) {
            // Given: 收藏夹列表请求在不可取消的调用段里挂着
            val staleFolders = CompletableDeferred<List<FavoriteFolderMetadata>>()
            coEvery { favoriteRepo.getAllFavoriteFolderMetadataList(any(), any(), any(), any()) } coAnswers {
                withContext(NonCancellable) { staleFolders.await() }
            }
            val vm = createViewModel()
            runCurrent()
            assertThat(vm.uiState.value.favoriteLoading).isTrue()

            // When: 刷新，新一轮立刻返回
            val folders = listOf(fakeFolder(7))
            val items = listOf(fakeFavoriteItem(70))
            coEvery { favoriteRepo.getAllFavoriteFolderMetadataList(any(), any(), any(), any()) } returns folders
            coEvery { favoriteRepo.getFavoriteFolderData(7L, any(), any(), any()) } returns
                fakeFavoriteFolderData(items, hasMore = false)
            vm.refreshFavorite()
            runCurrent()
            assertThat(vm.uiState.value.favoriteFolders).containsExactlyElementsIn(folders)

            // 上一轮的收藏夹列表此时才到（换号时它属于上一个账号）
            staleFolders.complete(listOf(fakeFolder(1)))
            runCurrent()

            // Then: 旧列表没有覆盖新一轮的结果，也没有再去加载旧收藏夹的视频
            assertThat(vm.uiState.value.favoriteFolders).containsExactlyElementsIn(folders)
            assertThat(vm.uiState.value.favoriteItems).containsExactlyElementsIn(items)
            assertThat(vm.uiState.value.currentFolderId).isEqualTo(7)
            coVerify(exactly = 0) { favoriteRepo.getFavoriteFolderData(1L, any(), any(), any()) }
        }

    @Test
    fun `refreshHistory drops a history sync that still arrives after being superseded`() =
        runTest(testDispatcher) {
            // Given: 历史第一页已到，增量同步挂在第一页请求上
            coEvery { historyRepo.getHistories(0L, any()) } returns
                fakeHistoryData(listOf(fakeHistoryItem(1)), cursor = 100)
            val vm = createViewModel()
            advanceUntilIdle()
            val staleSync = CompletableDeferred<HistoryData>()
            coEvery { historyRepo.getHistories(0L, any()) } coAnswers {
                withContext(NonCancellable) { staleSync.await() }
            }
            vm.syncHistory()
            runCurrent()

            // When: 刷新清空列表并重新拉第一页
            coEvery { historyRepo.getHistories(0L, any()) } returns
                fakeHistoryData(listOf(fakeHistoryItem(9)), cursor = 300)
            vm.refreshHistory()
            runCurrent()
            assertThat(
                vm.uiState.value.historyItems
                    .map { it.oid },
            ).containsExactly(9L)

            // 旧的同步此时才返回，带的是刷新前的第一页
            staleSync.complete(fakeHistoryData(listOf(fakeHistoryItem(1)), cursor = 100))
            runCurrent()

            // Then: 旧第一页没有合并进刷新后的列表
            assertThat(
                vm.uiState.value.historyItems
                    .map { it.oid },
            ).containsExactly(9L)
        }

    @Test
    fun `loadFavoriteItems loads the first page of another folder even if the previous folder was exhausted`() =
        runTest(testDispatcher) {
            coEvery { favoriteRepo.getAllFavoriteFolderMetadataList(any(), any(), any(), any()) } returns
                listOf(fakeFolder(1), fakeFolder(2))
            coEvery { favoriteRepo.getFavoriteFolderData(1L, any(), any(), any()) } returns
                fakeFavoriteFolderData(listOf(fakeFavoriteItem(10)), hasMore = false)
            val vm = createViewModel()
            advanceUntilIdle()
            assertThat(vm.uiState.value.favoriteHasMore).isFalse()

            val items2 = listOf(fakeFavoriteItem(20))
            coEvery { favoriteRepo.getFavoriteFolderData(2L, any(), any(), any()) } returns
                fakeFavoriteFolderData(items2, hasMore = false)

            // When: 不带 forceRefresh 切到文件夹 2
            vm.loadFavoriteItems(2)
            advanceUntilIdle()

            // Then: 文件夹 2 的首屏照常加载，不会被文件夹 1 的「没有更多」拦掉
            assertThat(vm.uiState.value.currentFolderId).isEqualTo(2)
            assertThat(vm.uiState.value.favoriteItems).containsExactlyElementsIn(items2)
        }

    // endregion

    // ── 默认收藏夹排序 ─────────────────────────────────────────────────

    @Test
    fun `loadFavoriteFolders moves the default folder to second place and opens the first user folder`() =
        runTest(testDispatcher) {
            val folders = listOf(fakeFolder(1, "默认收藏夹"), fakeFolder(2, "儿童 英语"), fakeFolder(3, "纪录片"))
            coEvery { favoriteRepo.getAllFavoriteFolderMetadataList(any(), any(), any(), any()) } returns folders
            coEvery { favoriteRepo.getFavoriteFolderData(any(), any(), any(), any()) } returns
                fakeFavoriteFolderData(listOf(fakeFavoriteItem(20)), hasMore = false)

            val vm = createViewModel()
            advanceUntilIdle()

            assertThat(
                vm.uiState.value.favoriteFolders
                    .map { it.id },
            ).containsExactly(2L, 1L, 3L).inOrder()
            assertThat(vm.uiState.value.currentFolderId).isEqualTo(2)
            coVerify(exactly = 1) { favoriteRepo.getFavoriteFolderData(2L, any(), any(), any()) }
            coVerify(exactly = 0) { favoriteRepo.getFavoriteFolderData(1L, any(), any(), any()) }
        }

    // ── 播放全部 ─────────────────────────────────────────────────────

    /** 加载一个收藏夹（第 1 页两条，还有下一页），返回建好的 ViewModel。 */
    private suspend fun TestScope.openFolderWithTwoVideos(): PersonalViewModel {
        coEvery { favoriteRepo.getAllFavoriteFolderMetadataList(any(), any(), any(), any()) } returns
            listOf(fakeFolder(1, "电影"))
        coEvery { favoriteRepo.getFavoriteFolderData(1, any(), any(), any()) } returns
            fakeFavoriteFolderData(listOf(fakeFavoriteItem(10), fakeFavoriteItem(11)), hasMore = true)
        return createViewModel().also { advanceUntilIdle() }
    }

    @Test
    fun `play all of watch later queues every video in order and opens the player at the first one`() =
        runTest(testDispatcher) {
            coEvery { toViewRepo.getToView(any(), any()) } returns
                fakeToViewData(listOf(fakeToViewItem(10), fakeToViewItem(11), fakeToViewItem(12)))
            val vm = createViewModel()
            advanceUntilIdle()

            vm.effect.test {
                vm.playAllToView(PlayQueueOrder.Sequential)

                val effect = awaitItem() as PersonalUiEffect.OpenPlayer
                assertThat(effect.aid).isEqualTo(10L)
                assertThat(effect.cid).isEqualTo(100L)
                assertThat(effect.bvid).isEqualTo("BV10")
                assertThat(effect.title).isEqualTo("视频 10")
            }

            assertThat(videoInfoRepository.videoList.value.map { it.aid }).containsExactly(10L, 11L, 12L).inOrder()
            assertThat(videoInfoRepository.playQueue.value?.title).isEqualTo("稍后再看")
            assertThat(videoInfoRepository.playQueue.value?.canLoadMore).isFalse()
        }

    @Test
    fun `play all of watch later in reverse starts from the last video`() =
        runTest(testDispatcher) {
            coEvery { toViewRepo.getToView(any(), any()) } returns
                fakeToViewData(listOf(fakeToViewItem(10), fakeToViewItem(11), fakeToViewItem(12)))
            val vm = createViewModel()
            advanceUntilIdle()

            vm.effect.test {
                vm.playAllToView(PlayQueueOrder.Reverse)
                assertThat((awaitItem() as PersonalUiEffect.OpenPlayer).aid).isEqualTo(12L)
            }

            assertThat(videoInfoRepository.videoList.value.map { it.aid }).containsExactly(12L, 11L, 10L).inOrder()
        }

    @Test
    fun `play all of watch later shuffled keeps every video exactly once`() =
        runTest(testDispatcher) {
            coEvery { toViewRepo.getToView(any(), any()) } returns
                fakeToViewData(listOf(fakeToViewItem(10), fakeToViewItem(11), fakeToViewItem(12)))
            val vm = createViewModel()
            advanceUntilIdle()

            var firstAid = 0L
            vm.effect.test {
                vm.playAllToView(PlayQueueOrder.Shuffle)
                firstAid = (awaitItem() as PersonalUiEffect.OpenPlayer).aid
            }

            val queued = videoInfoRepository.videoList.value.map { it.aid }
            assertThat(queued).containsExactly(10L, 11L, 12L)
            assertThat(queued.first()).isEqualTo(firstAid)
            assertThat(videoInfoRepository.playQueue.value?.order).isEqualTo(PlayQueueOrder.Shuffle)
        }

    @Test
    fun `play all of an empty watch later list only shows a toast`() =
        runTest(testDispatcher) {
            coEvery { toViewRepo.getToView(any(), any()) } returns fakeToViewData(emptyList())
            val vm = createViewModel()
            advanceUntilIdle()

            vm.effect.test {
                vm.playAllToView(PlayQueueOrder.Sequential)
                assertThat(awaitItem()).isInstanceOf(PersonalUiEffect.ShowToast::class.java)
            }

            assertThat(videoInfoRepository.playQueue.value).isNull()
        }

    @Test
    fun `play all of a folder queues the loaded videos and fetches the pages the screen has not loaded`() =
        runTest(testDispatcher) {
            val vm = openFolderWithTwoVideos()

            vm.effect.test {
                vm.playAllFavorites(PlayQueueOrder.Sequential)
                val effect = awaitItem() as PersonalUiEffect.OpenPlayer
                assertThat(effect.aid).isEqualTo(10L)
                // 收藏夹接口不带 CID：交给播放器自己取
                assertThat(effect.cid).isEqualTo(0L)
            }

            assertThat(videoInfoRepository.playQueue.value?.title).isEqualTo("电影")
            assertThat(videoInfoRepository.playQueue.value?.canLoadMore).isTrue()

            // 界面只加载过第 1 页：补页从第 2 页开始，音频之类的条目跳过
            val audio = fakeFavoriteItem(99).copy(type = FavoriteItemType.Audio)
            coEvery { favoriteRepo.getFavoriteFolderData(1, any(), 2, any()) } returns
                fakeFavoriteFolderData(listOf(audio, fakeFavoriteItem(12)), hasMore = false)

            assertThat(videoInfoRepository.extendPlayQueue(currentAid = 11L)).isTrue()
            assertThat(videoInfoRepository.videoList.value.map { it.aid }).containsExactly(10L, 11L, 12L).inOrder()
            // 最后一页之后加载器才说「没有下一页」，队列这时记下到底；之后不再去取
            assertThat(videoInfoRepository.extendPlayQueue(currentAid = 12L)).isFalse()
            assertThat(videoInfoRepository.playQueue.value?.canLoadMore).isFalse()
            assertThat(videoInfoRepository.extendPlayQueue(currentAid = 12L)).isFalse()
            coVerify(exactly = 1) { favoriteRepo.getFavoriteFolderData(1, any(), 1, any()) }
            // 第 2 页是最后一页：只取这一次，之后不再请求
            coVerify(exactly = 1) { favoriteRepo.getFavoriteFolderData(1, any(), 2, any()) }
        }

    @Test
    fun `a page that fails to load ends the queue instead of breaking playback`() =
        runTest(testDispatcher) {
            openFolderWithTwoVideos()
            vmPlayAll()

            coEvery { favoriteRepo.getFavoriteFolderData(1, any(), 2, any()) } throws RuntimeException("network error")

            assertThat(videoInfoRepository.extendPlayQueue(currentAid = 11L)).isFalse()
            assertThat(videoInfoRepository.playQueue.value?.canLoadMore).isFalse()
            assertThat(videoInfoRepository.videoList.value.map { it.aid }).containsExactly(10L, 11L).inOrder()
        }

    @Test
    fun `play all of favorites does nothing before a folder is opened`() =
        runTest(testDispatcher) {
            coEvery { favoriteRepo.getAllFavoriteFolderMetadataList(any(), any(), any(), any()) } returns emptyList()
            val vm = createViewModel()
            advanceUntilIdle()

            vm.effect.test {
                vm.playAllFavorites(PlayQueueOrder.Sequential)
                expectNoEvents()
            }

            assertThat(videoInfoRepository.playQueue.value).isNull()
        }

    /** 当前收藏夹点「播放全部」（顺序），不关心它发出的进播放器事件。 */
    private suspend fun TestScope.vmPlayAll() {
        viewModel.effect.test {
            viewModel.playAllFavorites(PlayQueueOrder.Sequential)
            awaitItem()
        }
    }

    // ── 页内搜索（runME 补充）──────────────────────────────────────────

    /** 打开个人页，让完整历史先加载出来（两条）。 */
    private suspend fun TestScope.openWithHistory(): PersonalViewModel {
        coEvery { historyRepo.getHistories(0, any()) } returns
            fakeHistoryData(listOf(fakeHistoryItem(1), fakeHistoryItem(2)), cursor = 0)
        return createViewModel().also { advanceUntilIdle() }
    }

    private fun historyPage(
        vararg oids: Long,
        hasMore: Boolean,
    ) = HistorySearchPage(items = oids.map { fakeHistoryItem(it) }, hasMore = hasMore)

    @Test
    fun `searching the history replaces the list and pages by page number`() =
        runTest(testDispatcher) {
            val vm = openWithHistory()
            coEvery { historyRepo.searchHistories("教程", 1, any()) } returns historyPage(5, hasMore = true)

            vm.searchHistory("  教程 ")
            // 词一提交列表就换成搜索结果、加载态就置上，都不等请求回来（还没让调度器跑）
            assertThat(vm.uiState.value.historyItems).isEmpty()
            assertThat(vm.uiState.value.historyLoading).isTrue()
            advanceUntilIdle()

            assertThat(vm.uiState.value.historyKeyword).isEqualTo("教程")
            assertThat(
                vm.uiState.value.historyItems
                    .map { it.oid },
            ).containsExactly(5L)

            // 翻页走搜索接口的下一页，不再用游标接口
            coEvery { historyRepo.searchHistories("教程", 2, any()) } returns historyPage(6, hasMore = false)
            vm.loadHistory()
            advanceUntilIdle()

            assertThat(
                vm.uiState.value.historyItems
                    .map { it.oid },
            ).containsExactly(5L, 6L).inOrder()
            assertThat(vm.uiState.value.historyHasMore).isFalse()
            coVerify(exactly = 1) { historyRepo.getHistories(any(), any()) }
        }

    @Test
    fun `a blank keyword cancels the history search and clearHistorySearch does nothing otherwise`() =
        runTest(testDispatcher) {
            val vm = openWithHistory()
            coEvery { historyRepo.searchHistories(any(), any(), any()) } returns historyPage(5, hasMore = false)
            vm.searchHistory("教程")
            advanceUntilIdle()
            assertThat(vm.uiState.value.historyKeyword).isEqualTo("教程")

            vm.searchHistory("   ")
            advanceUntilIdle()

            assertThat(vm.uiState.value.historyKeyword).isEmpty()
            assertThat(
                vm.uiState.value.historyItems
                    .map { it.oid },
            ).containsExactly(1L, 2L).inOrder()

            // 没在搜索时取消什么都不做，也不会多发一次请求
            coVerify(exactly = 2) { historyRepo.getHistories(0, any()) }
            vm.clearHistorySearch()
            advanceUntilIdle()
            coVerify(exactly = 2) { historyRepo.getHistories(0, any()) }
        }

    @Test
    fun `refreshing the history keeps the keyword and searches the first page again`() =
        runTest(testDispatcher) {
            val vm = openWithHistory()
            coEvery { historyRepo.searchHistories("教程", 1, any()) } returns historyPage(5, hasMore = false)
            vm.searchHistory("教程")
            advanceUntilIdle()

            coEvery { historyRepo.searchHistories("教程", 1, any()) } returns historyPage(7, hasMore = false)
            vm.refreshHistory()
            advanceUntilIdle()

            assertThat(vm.uiState.value.historyKeyword).isEqualTo("教程")
            assertThat(
                vm.uiState.value.historyItems
                    .map { it.oid },
            ).containsExactly(7L)
            coVerify(exactly = 1) { historyRepo.getHistories(any(), any()) }
        }

    @Test
    fun `the history is not synced into the search results`() =
        runTest(testDispatcher) {
            val vm = openWithHistory()
            coEvery { historyRepo.searchHistories("教程", any(), any()) } returns historyPage(5, hasMore = false)
            vm.searchHistory("教程")
            advanceUntilIdle()

            // 看完视频回到页面：完整历史的第一页里都是不匹配的记录，不能并进搜索结果
            vm.syncHistory()
            advanceUntilIdle()

            assertThat(
                vm.uiState.value.historyItems
                    .map { it.oid },
            ).containsExactly(5L)
            coVerify(exactly = 1) { historyRepo.getHistories(any(), any()) }
        }

    @Test
    fun `pages of the history search that hold nothing showable are skipped`() =
        runTest(testDispatcher) {
            val vm = openWithHistory()
            coEvery { historyRepo.searchHistories("直播", any(), any()) } returnsMany
                listOf(
                    historyPage(hasMore = true),
                    historyPage(hasMore = true),
                    historyPage(7, hasMore = true),
                    historyPage(8, hasMore = false),
                )

            vm.searchHistory("直播")
            advanceUntilIdle()

            // 第 1、2 页全是直播之类的记录，第 3 页才有能看的视频
            assertThat(
                vm.uiState.value.historyItems
                    .map { it.oid },
            ).containsExactly(7L)
            assertThat(vm.uiState.value.historyHasMore).isTrue()

            // 下一页接着第 3 页往后数
            vm.loadHistory()
            advanceUntilIdle()
            assertThat(
                vm.uiState.value.historyItems
                    .map { it.oid },
            ).containsExactly(7L, 8L).inOrder()
            assertThat(vm.uiState.value.historyHasMore).isFalse()
        }

    @Test
    fun `the history search stops after several empty pages in a row`() =
        runTest(testDispatcher) {
            val vm = openWithHistory()
            coEvery { historyRepo.searchHistories("直播", any(), any()) } returns historyPage(hasMore = true)

            vm.searchHistory("直播")
            advanceUntilIdle()

            assertThat(vm.uiState.value.historyItems).isEmpty()
            // 当到底了处理，不然界面上一边写着「没有匹配」一边还能往下翻
            assertThat(vm.uiState.value.historyHasMore).isFalse()
            assertThat(vm.uiState.value.historyLoading).isFalse()
            coVerify(exactly = 3) { historyRepo.searchHistories("直播", any(), any()) }
            coVerify(exactly = 0) { historyRepo.searchHistories("直播", 4, any()) }
        }

    @Test
    fun `a failing history search shows the error and keeps the keyword`() =
        runTest(testDispatcher) {
            val vm = openWithHistory()
            coEvery { historyRepo.searchHistories("教程", any(), any()) } throws RuntimeException("network error")

            vm.searchHistory("教程")
            advanceUntilIdle()

            assertThat(vm.uiState.value.historyError).isTrue()
            assertThat(vm.uiState.value.historyLoading).isFalse()
            assertThat(vm.uiState.value.historyKeyword).isEqualTo("教程")
            assertThat(vm.uiState.value.historyItems).isEmpty()
        }

    @Test
    fun `changing the history keyword drops the previous search that is still in flight`() =
        runTest(testDispatcher) {
            val vm = openWithHistory()
            val staleSearch = CompletableDeferred<Unit>()
            coEvery { historyRepo.searchHistories("旧词", any(), any()) } coAnswers {
                staleSearch.await()
                historyPage(50, hasMore = false)
            }
            coEvery { historyRepo.searchHistories("新词", any(), any()) } returns historyPage(60, hasMore = false)

            vm.searchHistory("旧词")
            runCurrent()
            vm.searchHistory("新词")
            runCurrent()
            staleSearch.complete(Unit)
            advanceUntilIdle()

            assertThat(vm.uiState.value.historyKeyword).isEqualTo("新词")
            assertThat(
                vm.uiState.value.historyItems
                    .map { it.oid },
            ).containsExactly(60L)
            assertThat(vm.uiState.value.historyLoading).isFalse()
        }

    @Test
    fun `logging out clears both keywords`() =
        runTest(testDispatcher) {
            val vm = openFolderWithTwoVideos()
            coEvery { historyRepo.searchHistories("教程", any(), any()) } returns historyPage(5, hasMore = false)
            coEvery { favoriteRepo.getFavoriteFolderData(1, any(), 1, any(), "教程") } returns
                fakeFavoriteFolderData(listOf(fakeFavoriteItem(30)), hasMore = false)
            vm.searchHistory("教程")
            vm.searchFavorites("教程")
            advanceUntilIdle()
            assertThat(vm.uiState.value.historyKeyword).isEqualTo("教程")
            assertThat(vm.uiState.value.favoriteKeyword).isEqualTo("教程")

            accountState.value = AccountUiState()
            runCurrent()

            assertThat(vm.uiState.value.historyKeyword).isEmpty()
            assertThat(vm.uiState.value.favoriteKeyword).isEmpty()
            assertThat(vm.uiState.value.historyItems).isEmpty()
            assertThat(vm.uiState.value.favoriteItems).isEmpty()
        }

    @Test
    fun `switching accounts clears both keywords`() =
        runTest(testDispatcher) {
            val vm = openFolderWithTwoVideos()
            coEvery { historyRepo.searchHistories("教程", any(), any()) } returns historyPage(5, hasMore = false)
            coEvery { favoriteRepo.getFavoriteFolderData(1, any(), 1, any(), "教程") } returns
                fakeFavoriteFolderData(listOf(fakeFavoriteItem(30)), hasMore = false)
            vm.searchHistory("教程")
            vm.searchFavorites("教程")
            advanceUntilIdle()

            accountState.value = AccountUiState(isLogin = true, uid = 8L)
            advanceUntilIdle()

            assertThat(vm.uiState.value.historyKeyword).isEmpty()
            assertThat(vm.uiState.value.favoriteKeyword).isEmpty()
        }

    @Test
    fun `searching the open folder passes the keyword and pages by page number`() =
        runTest(testDispatcher) {
            val vm = openFolderWithTwoVideos()
            coEvery { favoriteRepo.getFavoriteFolderData(1, any(), 1, any(), "教程") } returns
                fakeFavoriteFolderData(listOf(fakeFavoriteItem(30)), hasMore = true)

            vm.searchFavorites(" 教程 ")
            advanceUntilIdle()

            assertThat(vm.uiState.value.favoriteKeyword).isEqualTo("教程")
            assertThat(
                vm.uiState.value.favoriteItems
                    .map { it.id },
            ).containsExactly(30L)

            coEvery { favoriteRepo.getFavoriteFolderData(1, any(), 2, any(), "教程") } returns
                fakeFavoriteFolderData(listOf(fakeFavoriteItem(31)), hasMore = false)
            vm.loadFavoriteItems(1)
            advanceUntilIdle()

            assertThat(
                vm.uiState.value.favoriteItems
                    .map { it.id },
            ).containsExactly(30L, 31L).inOrder()
            assertThat(vm.uiState.value.favoriteHasMore).isFalse()
        }

    @Test
    fun `switching folders drops the favorite keyword`() =
        runTest(testDispatcher) {
            val vm = openFolderWithTwoVideos()
            coEvery { favoriteRepo.getFavoriteFolderData(1, any(), 1, any(), "教程") } returns
                fakeFavoriteFolderData(listOf(fakeFavoriteItem(30)), hasMore = false)
            vm.searchFavorites("教程")
            advanceUntilIdle()

            coEvery { favoriteRepo.getFavoriteFolderData(2, any(), 1, any(), isNull()) } returns
                fakeFavoriteFolderData(listOf(fakeFavoriteItem(20)), hasMore = false)
            vm.loadFavoriteItems(2, forceRefresh = true)
            advanceUntilIdle()

            // 换了夹子就不按上一个夹子的词筛，不然这个夹子看着像空了
            assertThat(vm.uiState.value.favoriteKeyword).isEmpty()
            assertThat(
                vm.uiState.value.favoriteItems
                    .map { it.id },
            ).containsExactly(20L)
        }

    @Test
    fun `refreshing favorites keeps the keyword and searches the first page again`() =
        runTest(testDispatcher) {
            val vm = openFolderWithTwoVideos()
            coEvery { favoriteRepo.getFavoriteFolderData(1, any(), 1, any(), "教程") } returns
                fakeFavoriteFolderData(listOf(fakeFavoriteItem(30)), hasMore = false)
            vm.searchFavorites("教程")
            advanceUntilIdle()

            vm.refreshFavorite()
            advanceUntilIdle()

            assertThat(vm.uiState.value.favoriteKeyword).isEqualTo("教程")
            assertThat(
                vm.uiState.value.favoriteItems
                    .map { it.id },
            ).containsExactly(30L)
            coVerify(exactly = 2) { favoriteRepo.getFavoriteFolderData(1, any(), 1, any(), "教程") }
        }

    @Test
    fun `a blank keyword cancels the favorite search and clearFavoriteSearch does nothing otherwise`() =
        runTest(testDispatcher) {
            val vm = openFolderWithTwoVideos()
            coEvery { favoriteRepo.getFavoriteFolderData(1, any(), 1, any(), "教程") } returns
                fakeFavoriteFolderData(listOf(fakeFavoriteItem(30)), hasMore = false)
            vm.searchFavorites("教程")
            advanceUntilIdle()

            vm.searchFavorites("  ")
            advanceUntilIdle()

            assertThat(vm.uiState.value.favoriteKeyword).isEmpty()
            assertThat(
                vm.uiState.value.favoriteItems
                    .map { it.id },
            ).containsExactly(10L, 11L).inOrder()

            vm.clearFavoriteSearch()
            advanceUntilIdle()
            coVerify(exactly = 2) { favoriteRepo.getFavoriteFolderData(1, any(), 1, any(), isNull()) }
        }

    @Test
    fun `play all of a searched folder fetches the later pages with the keyword`() =
        runTest(testDispatcher) {
            val vm = openFolderWithTwoVideos()
            coEvery { favoriteRepo.getFavoriteFolderData(1, any(), 1, any(), "教程") } returns
                fakeFavoriteFolderData(listOf(fakeFavoriteItem(30), fakeFavoriteItem(31)), hasMore = true)
            vm.searchFavorites("教程")
            advanceUntilIdle()
            vmPlayAll()

            coEvery { favoriteRepo.getFavoriteFolderData(1, any(), 2, any(), "教程") } returns
                fakeFavoriteFolderData(listOf(fakeFavoriteItem(32)), hasMore = false)

            // 队列是筛过的：补页不带关键词的话，连播会接到不匹配的视频
            assertThat(videoInfoRepository.extendPlayQueue(currentAid = 31L)).isTrue()
            assertThat(videoInfoRepository.videoList.value.map { it.aid }).containsExactly(30L, 31L, 32L).inOrder()
        }

    @Test
    fun `searching favorites before a folder is open only records the keyword`() =
        runTest(testDispatcher) {
            coEvery { favoriteRepo.getAllFavoriteFolderMetadataList(any(), any(), any(), any()) } returns emptyList()
            val vm = createViewModel()
            advanceUntilIdle()

            vm.searchFavorites("教程")
            advanceUntilIdle()

            assertThat(vm.uiState.value.favoriteKeyword).isEqualTo("教程")
            coVerify(exactly = 0) { favoriteRepo.getFavoriteFolderData(any(), any(), any(), any(), any()) }
        }
}
