package dev.frost819.newbv.player.impl.exo.effect

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import androidx.media3.effect.PassthroughShaderProgram

/**
 * 沿单一坐标轴的 Catmull-Rom 双三次重采样。
 *
 * 双三次插值是可分离的：先横向 4 抽头、再纵向 4 抽头，与直接做 4x4 的 16 抽头结果相同，
 * 但每个输出像素的平均采样数从 16 降到约 6（随放大倍数变化），电视盒子的 GPU 才跑得动。
 * 所以放大需要两个实例串联：先 [horizontal] 为 true 的，再为 false 的。
 *
 * 选 Catmull-Rom 而不是双线性：离线实验里两者 PSNR / SSIM 相当，但 Catmull-Rom 在 2.25 倍
 * 放大下 PSNR 高约 0.5 dB、感知质量评分高 4 分以上——双线性偏软，锐化补不回它的插值损失。
 *
 * 采样位置按「像素中心对像素中心」换算，放大后不产生半个像素的偏移：错位半像素时，落在源像素
 * 中心的那一列输出列是原图、落在两列之间的那一列是两列的平均，画面会出现一软一硬的交替。
 *
 * @param inputWidth 构造时预期的输入宽度
 * @param inputHeight 构造时预期的输入高度
 * @param outputWidth 输出宽度；输入尺寸变了也不变，它就是量好的显示区域
 * @param outputHeight 输出高度；同上
 * @param horizontal true 时沿 x 轴重采样，false 时沿 y 轴
 */
@OptIn(UnstableApi::class)
internal data class BicubicUpscaleEffect(
    val inputWidth: Int,
    val inputHeight: Int,
    val outputWidth: Int,
    val outputHeight: Int,
    val horizontal: Boolean,
) : GlEffect {
    init {
        require(inputWidth > 0 && inputHeight > 0) { "input size must be positive: ${inputWidth}x$inputHeight" }
        require(outputWidth > 0 && outputHeight > 0) { "output size must be positive: ${outputWidth}x$outputHeight" }
    }

    override fun toGlShaderProgram(
        context: Context,
        useHdr: Boolean,
    ): GlShaderProgram =
        if (useHdr) {
            PassthroughShaderProgram()
        } else {
            BicubicUpscaleShaderProgram(this)
        }
}

/**
 * [BicubicUpscaleEffect] 的着色器程序，每像素 4 次采样。
 */
@OptIn(UnstableApi::class)
internal class BicubicUpscaleShaderProgram(
    private val effect: BicubicUpscaleEffect,
) : BaseEnhanceShaderProgram(GlProgram(FULL_SCREEN_VERTEX_SHADER, FRAGMENT_SHADER)) {
    private var sourceWidth = 1f
    private var sourceHeight = 1f

    override fun onConfigured(
        inputWidth: Int,
        inputHeight: Int,
    ): Size {
        sourceWidth = inputWidth.toFloat()
        sourceHeight = inputHeight.toFloat()
        // 输入尺寸与构造时的预期不一致（中途切档）时，缩放比跟着变、输出尺寸不变：
        // 输出就是量好的显示区域，这样也不会越过 1080P 上限。不重采样的那个轴原样输出。
        val outputWidth = if (effect.horizontal) effect.outputWidth else inputWidth
        val outputHeight = if (effect.horizontal) inputHeight else effect.outputHeight
        return Size(outputWidth, outputHeight)
    }

    override fun bindUniforms() {
        glProgram.setFloatUniform("uSourceW", sourceWidth)
        glProgram.setFloatUniform("uSourceH", sourceHeight)
        glProgram.setIntUniform("uHorizontal", if (effect.horizontal) 1 else 0)
    }

    private companion object {
        private val FRAGMENT_SHADER =
            """
            ${FRAGMENT_PRECISION_HEADER}
            uniform sampler2D ${INPUT_SAMPLER};
            uniform float uSourceW;
            uniform float uSourceH;
            uniform int uHorizontal;
            varying vec2 vTexSamplingCoord;

            // Catmull-Rom（Keys a = -0.5）的四个权重，t 取 [0, 1)，四项之和恒为 1
            vec4 catmullRom(float t) {
              float t2 = t * t;
              float t3 = t2 * t;
              return vec4(
                  -0.5 * t3 + t2 - 0.5 * t,
                  1.5 * t3 - 2.5 * t2 + 1.0,
                  -1.5 * t3 + 2.0 * t2 + 0.5 * t,
                  0.5 * t3 - 0.5 * t2);
            }

            void main() {
              // 输出像素 j 的中心在 j + 0.5，落在输入里的连续坐标（输入像素 i 覆盖 [i, i + 1]）是
              // (j + 0.5) * 输入 / 输出。vTexSamplingCoord 是归一化的输出坐标，乘以输入尺寸正好得到它
              vec2 sourceCoord = vTexSamplingCoord * vec2(uSourceW, uSourceH);
              // 换成「输入像素 i 的中心记作 i」的写法，方便取整和插值
              vec2 sourceCenter = sourceCoord - 0.5;
              vec2 base = floor(sourceCenter);
              vec2 fraction = sourceCenter - base;
              vec4 weights = catmullRom(uHorizontal == 1 ? fraction.x : fraction.y);
              vec2 direction = uHorizontal == 1 ? vec2(1.0, 0.0) : vec2(0.0, 1.0);
              vec2 invSize = 1.0 / vec2(uSourceW, uSourceH);

              // 不重采样的轴缩放比为 1：归一化的输出坐标就是归一化的输入坐标，直接用。
              // 不要对它取 floor：像素中心落在 i + 0.5 附近，浮点误差可能把它带到整数的另一侧
              vec2 baseUv = mix(vTexSamplingCoord, (base + 0.5) * invSize, direction);

              vec3 color = vec3(0.0);
              for (int i = -1; i <= 2; i++) {
                vec3 tap = texture2D(uTexSampler, baseUv + direction * float(i) * invSize).rgb;
                color += tap * weights[i + 1];
              }
              gl_FragColor = vec4(clamp(color, 0.0, 1.0), 1.0);
            }
            """.trimIndent()
    }
}
