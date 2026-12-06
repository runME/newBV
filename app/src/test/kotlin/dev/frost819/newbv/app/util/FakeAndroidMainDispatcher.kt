package dev.frost819.newbv.app.util

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlin.coroutines.CoroutineContext

/**
 * 模拟 Android 主线程调度语义的 [MainCoroutineDispatcher]，经 `Dispatchers.setMain` 替换 [Dispatchers.Main]。
 *
 * Android 的 `Dispatchers.Main.immediate` 有一条 [StandardTestDispatcher] 和
 * [UnconfinedTestDispatcher] 都复现不出来的性质：协程经消息队列分发
 * （启动或挂起后恢复）的那一步里，第一次 [launch] 出的嵌套协程会**内联**执行到
 * 它自己的第一个挂起点。于是「加载器 A 在请求返回后调用加载器 B，而 B 用 A 尚未释放的 loading
 * 标志防重入」在真机上会把 B 直接拦掉，在普通测试调度器下却因为嵌套协程总是排队而测不出来。
 *
 * 模拟方式：把「正在 [runUntilIdle] 中执行队列」视为主线程。
 * - 一律入队，对应 `handler.post`；
 * - 队列执行期间视为已在主线程，[isDispatchNeeded] 返回 false，嵌套 launch 走 immediate 的内联路径。
 *
 * 只能在单个线程上使用。
 */
class FakeAndroidMainDispatcher : MainCoroutineDispatcher() {
    private val queue = ArrayDeque<Runnable>()
    private var isRunning = false

    /** Android 上 `Main.immediate` 即主线程调度器本身。 */
    override val immediate: MainCoroutineDispatcher
        get() = this

    override fun isDispatchNeeded(context: CoroutineContext): Boolean = !isRunning

    override fun dispatch(
        context: CoroutineContext,
        block: Runnable,
    ) {
        queue.addLast(block)
    }

    /** 把 [block] 入队并立即执行，相当于在主线程上执行一段代码。 */
    fun runOnMain(block: () -> Unit) {
        queue.addLast(Runnable(block))
        runUntilIdle()
    }

    /** 依次执行队列中的任务直到队列为空。执行期间当前线程被视为主线程。 */
    fun runUntilIdle() {
        check(!isRunning) { "runUntilIdle is not reentrant" }
        isRunning = true
        try {
            while (queue.isNotEmpty()) {
                queue.removeFirst().run()
            }
        } finally {
            isRunning = false
        }
    }
}
