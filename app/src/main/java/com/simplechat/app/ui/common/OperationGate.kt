package com.simplechat.app.ui.common

/**
 * 小型单飞操作闸门：用递增的票据 id 表示“当前谁是 owner”。
 *
 * 用于 UI 的导出/更新/导入等异步流程：开始一个操作时领取 ticket，协程回来后只有
 * [isActive] 为真才能提交结果或清忙碌态。旧 ticket 的 finally 不能清掉新操作的 busy，
 * 旧网络/IO 结果也不能覆盖新状态。不依赖 Compose / Android，可在普通 JVM 单测。
 */
internal class OperationGate {
    private var nextId = 0L
    var activeId: Long? = null
        private set

    val isBusy: Boolean get() = activeId != null

    /** 已有操作在跑时返回 null；否则领取新票并成为唯一 owner。 */
    fun tryBegin(): Long? {
        if (activeId != null) return null
        val id = ++nextId
        activeId = id
        return id
    }

    /** 无条件取代旧 owner（例如输入源变了）；旧 owner 的后续回调、finish 都会失效。 */
    fun beginOrReplace(): Long {
        val id = ++nextId
        activeId = id
        return id
    }

    fun isActive(id: Long): Boolean = activeId == id

    /** 只有当前 owner 可以结束操作；返回是否真的由本次调用清掉。 */
    fun finish(id: Long): Boolean {
        if (activeId != id) return false
        activeId = null
        return true
    }

    /** 主动放弃当前操作：之后旧 ticket 全部失效，直到再领取新票。 */
    fun invalidate() {
        if (activeId != null) activeId = null
        nextId++
    }
}
