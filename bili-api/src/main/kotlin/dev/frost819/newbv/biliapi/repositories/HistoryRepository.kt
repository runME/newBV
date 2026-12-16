package dev.frost819.newbv.biliapi.repositories

import bilibili.app.interfaces.v1.CursorItem
import bilibili.app.interfaces.v1.HistoryGrpcKt
import bilibili.app.interfaces.v1.cursor
import bilibili.app.interfaces.v1.cursorV2Req
import bilibili.app.interfaces.v1.searchReq
import dev.frost819.newbv.biliapi.entity.ApiType
import dev.frost819.newbv.biliapi.entity.user.HistoryData
import dev.frost819.newbv.biliapi.entity.user.HistoryItem
import dev.frost819.newbv.biliapi.entity.user.HistorySearchPage
import dev.frost819.newbv.biliapi.http.BiliHttpApi
import dev.frost819.newbv.biliapi.http.entity.history.HistorySearchParser

class HistoryRepository(
    private val authRepository: AuthRepository,
    private val channelRepository: ChannelRepository,
) {
    private val historyStub
        get() =
            runCatching {
                HistoryGrpcKt.HistoryCoroutineStub(channelRepository.requireDefaultChannel())
            }.getOrNull()

    suspend fun getHistories(
        cursor: Long,
        preferApiType: ApiType,
    ): HistoryData =
        when (preferApiType) {
            ApiType.Web -> {
                val data =
                    BiliHttpApi
                        .getHistories(
                            viewAt = cursor,
                        ).getResponseData()
                HistoryData.fromHistoryResponse(data)
            }

            ApiType.App -> {
                val reply =
                    historyStub?.cursorV2(
                        cursorV2Req {
                            this.cursor =
                                cursor {
                                    max = cursor
                                }
                            business = "archive"
                        },
                    )
                HistoryData.fromHistoryResponse(reply!!)
            }
        }

    /**
     * 按关键词搜索当前账号的历史记录。
     *
     * Web 走 `GET /x/web-interface/history/search`（没有结果时 `data`、`list` 可能是 null，见
     * [HistorySearchParser]），App 走 gRPC `History/Search`。两边都按页码翻页，不看游标。
     *
     * @param keyword 关键词
     * @param pageNumber 页码，从 1 开始
     * @param pageSize 每页数量
     * @param preferApiType 接口类型
     */
    suspend fun searchHistories(
        keyword: String,
        pageNumber: Int,
        preferApiType: ApiType,
        pageSize: Int = 20,
    ): HistorySearchPage =
        when (preferApiType) {
            ApiType.Web -> {
                // 没有命中时 data 是 null，那是一个空页，不是失败
                val result =
                    HistorySearchParser.parse(
                        BiliHttpApi.searchHistories(keyword, pageNumber, pageSize).getDataOrNull(),
                    )
                HistorySearchPage(
                    items = result.items.map { HistoryItem.fromSearchItem(it) },
                    // 服务端不单独说还有没有下一页：这一页一条都没有（连直播、专栏都算上）就是到底了
                    hasMore = result.rawCount > 0,
                )
            }

            ApiType.App -> {
                val reply =
                    checkNotNull(historyStub) { "gRPC channel is not available" }
                        .search(
                            searchReq {
                                this.keyword = keyword
                                pn = pageNumber.toLong()
                                business = "archive"
                            },
                        )
                HistorySearchPage(
                    items =
                        reply.itemsList
                            .filter {
                                it.cardItemCase == CursorItem.CardItemCase.CARD_UGC ||
                                    it.cardItemCase == CursorItem.CardItemCase.CARD_OGV
                            }.map { HistoryItem.fromHistoryItem(it) },
                    hasMore = reply.hasMore,
                )
            }
        }
}
