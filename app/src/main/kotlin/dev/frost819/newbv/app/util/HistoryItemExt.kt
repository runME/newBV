package dev.frost819.newbv.app.util

import dev.frost819.newbv.biliapi.entity.user.HistoryItem

/**
 * 历史记录的稳定标识：类型 + 目标 id + 分集 id + 分 P id。
 *
 * 同一条记录在刷新、增量同步前后标识不变，用作列表 key 才能在内容更新时
 * 保留节点状态，并让网格按 key 锚定滚动位置（在头部插入记录时视口不跳动）。
 */
val HistoryItem.stableKey: String
    get() = "${type.name}:$oid:${epid ?: 0}:$cid"
