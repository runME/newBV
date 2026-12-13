package dev.frost819.newbv.app.harness

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.HardwareBuffer
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.KeyEvent
import android.view.WindowManager
import androidx.annotation.RequiresApi
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import dev.frost819.newbv.app.MainActivity
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * 把主界面起到一块虚拟副屏上的测试夹具。
 *
 * 盒子常常有人在看电视：测试不能占住主屏、不能抢遥控器焦点，也不能出声。这里：
 * 1. 用 [DisplayManager.createVirtualDisplay] 建一块只有本应用能画内容的副屏，主屏上不显示任何东西；
 * 2. 让 shell 执行 `am start --display` 把 [MainActivity] 起到这块副屏上（见 [launchMainActivity]）；
 * 3. 在 Activity 的窗口挂到窗口管理器之前，把窗口标成不可聚焦（[WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE]）；
 * 4. 按键不经过输入系统，直接派发给 Activity；截图从副屏的 [ImageReader] 取帧存成 PNG。
 *
 * ## 只有 Android 10 起才真的不碍事
 *
 * 「主屏焦点不变、真实按键不会漏进副屏」依赖两项 Android 10 才有的机制：多 resumed（主屏上的 Activity
 * 不会被暂停）和按显示设备划分的输入焦点。Android 9 两者都没有——窗口管理器找焦点窗口时拿的是**全局**的
 * 焦点应用，并把它与候选窗口所在的 display id 做比较（`DisplayContent.mFindFocusedWindow`），焦点应用在
 * 副屏期间，主屏上所有窗口都被判成「在焦点应用之下」，整个系统没有窗口能拿到焦点，遥控器失效；
 * 同时主屏上的 Activity 会被暂停。所以在 Android 9 的盒子上，这个夹具只适合没人在看的时候用；
 * 有人在看时请用 Android 10 以上的设备或模拟器。
 *
 * 不要用它跑会起播的页面：硬解通常只有一个会话，会把别人正在看的视频挤掉。
 */
@RequiresApi(Build.VERSION_CODES.O)
class SecondaryDisplay(
    private val width: Int = 1920,
    private val height: Int = 1080,
    private val dpi: Int = 320,
) : Closeable {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val displayManager = requireNotNull(context.getSystemService(DisplayManager::class.java))

    /**
     * 副屏画面的出口：窗口管理器把副屏的合成结果画到这个 Surface 上。
     *
     * Android 10 起 ImageReader 可以指定缓冲用途：SurfaceFlinger 是用 GPU 把副屏合成进这块缓冲的，
     * 不带 GPU 输出用途在部分设备（如 API 34 的模拟器）上不出帧；而截图要 CPU 读像素，所以还得带 CPU 读用途。
     * Android 9 没有这个重载，默认用途在那边两种需求都满足。
     */
    private val frames: ImageReader =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ImageReader.newInstance(
                width,
                height,
                PixelFormat.RGBA_8888,
                MAX_FRAMES,
                HardwareBuffer.USAGE_GPU_COLOR_OUTPUT or HardwareBuffer.USAGE_CPU_READ_OFTEN,
            )
        } else {
            ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, MAX_FRAMES)
        }

    private var virtualDisplay: VirtualDisplay? = null
    private var activity: MainActivity? = null

    /** 副屏的 display id，创建后才有意义。 */
    val displayId: Int
        get() = requireNotNull(virtualDisplay?.display?.let { it.displayId }) { "secondary display not created yet" }

    /** 建副屏，等它就绪。 */
    fun start() {
        check(virtualDisplay == null) { "already started" }
        virtualDisplay =
            displayManager.createVirtualDisplay(
                DISPLAY_NAME,
                width,
                height,
                dpi,
                frames.surface,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY,
            )
        await("secondary display to appear") { virtualDisplay?.display != null }
    }

    /**
     * 把 [MainActivity] 起到副屏上，等它进入 resumed 状态。
     *
     * 由 shell（经 UiAutomation）执行 `am start --display`，而不是本进程直接 `startActivity`：
     * 应用自己建的虚拟屏是「不受信任」的，Android 10 起应用把 Activity 起到它上面需要 signature 级的
     * `ACTIVITY_EMBEDDING` 权限，只有持有 `INTERNAL_SYSTEM_WINDOW` 的 shell 能起。Activity 仍然跑在被测
     * 进程里，所以生命周期回调、Compose 语义树都照常可用。
     *
     * @param amArguments 附加给 `am start` 的参数（例如 `--es key value`），用来定制启动意图
     * @throws IllegalStateException `am start` 失败或 Activity 没有在副屏上 resumed
     */
    fun launchMainActivity(amArguments: String = ""): MainActivity {
        val resumed = LinkedBlockingQueue<Activity>()
        val monitor =
            ActivityLifecycleCallback { candidate, stage ->
                if (candidate is MainActivity && stage == Stage.RESUMED) {
                    // 窗口在 onResume 之后才挂到窗口管理器上，这时改标志，它从挂上去那一刻起就不可聚焦，
                    // 焦点从头到尾都留在主屏。回调在主线程上执行，直接改窗口属性即可。
                    candidate.window.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
                    resumed.add(candidate)
                }
            }
        val lifecycle = ActivityLifecycleMonitorRegistry.getInstance()
        lifecycle.addLifecycleCallback(monitor)
        try {
            val output =
                shell(
                    "am start -W --display $displayId " +
                        "-n ${context.packageName}/${MainActivity::class.java.name} $amArguments",
                )
            check("Error" !in output && "Exception" !in output) { "am start on display $displayId failed: $output" }
            activity =
                checkNotNull(resumed.poll(RESUME_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                    "MainActivity was not resumed on display $displayId; am start said: $output"
                } as MainActivity
        } finally {
            lifecycle.removeLifecycleCallback(monitor)
        }
        return checkNotNull(activity)
    }

    /**
     * 向副屏上的界面派发一次按键（按下 + 抬起）。
     *
     * 等价于用户按了一下遥控器，只是不经过输入系统——输入系统会把按键交给焦点所在的窗口，也就是主屏上的应用。
     */
    fun pressKey(keyCode: Int) {
        runOnActivity { target ->
            val time = SystemClock.uptimeMillis()
            target.dispatchKeyEvent(KeyEvent(time, time, KeyEvent.ACTION_DOWN, keyCode, 0))
            target.dispatchKeyEvent(KeyEvent(time, time + KEY_UP_DELAY_MS, KeyEvent.ACTION_UP, keyCode, 0))
        }
    }

    /**
     * 等副屏画出下一帧并存成 PNG。
     *
     * @param name 文件名（不含扩展名），存在应用外部私有目录的 `harness/` 下，用 `adb pull` 取
     * @return 截图文件
     */
    fun screenshot(name: String): File {
        SystemClock.sleep(SETTLE_MS)
        // 丢掉积压的旧帧，取最新的一张
        var image = frames.acquireLatestImage()
        repeat(MAX_STALE_FRAMES) {
            val newer = frames.acquireLatestImage() ?: return@repeat
            image?.close()
            image = newer
            SystemClock.sleep(FRAME_INTERVAL_MS)
        }
        val latest = checkNotNull(image) { "no frame from the secondary display" }
        latest.use { frame ->
            val plane = frame.planes[0]
            val pixels = tightlyPacked(plane.buffer, plane.rowStride)
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            bitmap.copyPixelsFromBuffer(pixels)
            val file = screenshotDirectory().resolve("$name.png")
            file.outputStream().use { out -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, out) }
            return file
        }
    }

    override fun close() {
        runOnActivityCatching { it.finish() }
        // 副屏一释放，上面还没退干净的窗口也会被收走
        virtualDisplay?.release()
        virtualDisplay = null
        activity = null
        frames.close()
    }

    private fun runOnActivity(block: (MainActivity) -> Unit) {
        val target = checkNotNull(activity) { "call launchMainActivity() first" }
        instrumentation.runOnMainSync { block(target) }
    }

    /** 以 shell 身份执行命令并取回输出（shell 持有 INTERNAL_SYSTEM_WINDOW）。 */
    private fun shell(command: String): String {
        val descriptor = instrumentation.uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(descriptor).bufferedReader().use { it.readText() }
    }

    private fun runOnActivityCatching(block: (MainActivity) -> Unit) {
        val target = activity ?: return
        instrumentation.runOnMainSync {
            runCatching { block(target) }
        }
    }

    private fun screenshotDirectory(): File =
        requireNotNull(context.getExternalFilesDir(HARNESS_DIRECTORY)) { "no external files directory" }

    /** 把可能带行尾补齐的图像缓冲整理成 [Bitmap.copyPixelsFromBuffer] 要求的紧凑排列。 */
    private fun tightlyPacked(
        buffer: ByteBuffer,
        rowStride: Int,
    ): ByteBuffer {
        val rowBytes = width * BYTES_PER_PIXEL
        if (rowStride == rowBytes) {
            buffer.rewind()
            return buffer
        }
        val packed = ByteBuffer.allocateDirect(rowBytes * height)
        buffer.rewind()
        repeat(height) {
            val row = ByteArray(rowBytes)
            buffer.get(row)
            buffer.position(buffer.position() + rowStride - rowBytes)
            packed.put(row)
        }
        packed.rewind()
        return packed
    }

    private fun await(
        what: String,
        condition: () -> Boolean,
    ) {
        val deadline = SystemClock.uptimeMillis() + AWAIT_TIMEOUT_MS
        while (!condition()) {
            check(SystemClock.uptimeMillis() < deadline) { "timed out waiting for $what" }
            SystemClock.sleep(POLL_INTERVAL_MS)
        }
    }

    private companion object {
        const val DISPLAY_NAME = "newbv-harness"

        /** ImageReader 里最多积压的帧数。 */
        const val MAX_FRAMES = 3

        const val RESUME_TIMEOUT_SECONDS = 20L
        const val AWAIT_TIMEOUT_MS = 5_000L
        const val POLL_INTERVAL_MS = 50L
        const val KEY_UP_DELAY_MS = 20L

        /** 操作之后等界面稳定的时间。 */
        const val SETTLE_MS = 800L

        /** 截图时最多连续丢弃的旧帧数，用来跳到最新画面。 */
        const val MAX_STALE_FRAMES = 2
        const val FRAME_INTERVAL_MS = 200L

        const val HARNESS_DIRECTORY = "harness"

        /** ImageReader 的 RGBA_8888 每个像素的字节数。 */
        const val BYTES_PER_PIXEL = 4
    }
}
