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
 * 对比度自适应锐化（Contrast Adaptive Sharpening）。
 *
 * 算法是 AMD FidelityFX CAS 的 5 抽头无缩放路径（Timothy Lottes，MIT 许可），在源分辨率上运行。
 * 滤波核的负瓣随局部对比度自适应：平坦区域和暗部锐化得多，靠近信号上下限或高对比的边缘
 * 锐化得少，因此不会像固定模板的锐化那样在边缘两侧振铃。
 *
 * 半径取一个**输入**像素而不是一个输出像素：放大后再锐化时，以输出像素为半径的邻域只覆盖
 * 到零点几个输入像素，量不到真实的局部对比度，噪声被当成细节放大。在源分辨率上先锐化、
 * 再放大，等价于每个输出像素都用到完整的 3x3 输入邻域。
 *
 * @param sharpness 锐化强度，0..1
 */
@OptIn(UnstableApi::class)
internal data class SharpenEffect(
    val sharpness: Float,
) : GlEffect {
    override fun toGlShaderProgram(
        context: Context,
        useHdr: Boolean,
    ): GlShaderProgram =
        if (useHdr) {
            // 着色器按 gamma 2.0 近似线性域编写，对 HDR 的线性光数据不成立：原样透传
            PassthroughShaderProgram()
        } else {
            SharpenShaderProgram(sharpness)
        }
}

/**
 * [SharpenEffect] 的着色器程序：输入输出同尺寸，每像素 5 次采样。
 */
@OptIn(UnstableApi::class)
internal class SharpenShaderProgram(
    sharpness: Float,
) : BaseEnhanceShaderProgram(GlProgram(FULL_SCREEN_VERTEX_SHADER, FRAGMENT_SHADER)) {
    /** 滤波核负瓣系数（负数）：强度 0 对应 -1/8（振铃最小），1 对应 -1/5（最强），与 AMD 的 CasSetup 一致。 */
    private val peak = -1f / (8f - 3f * sharpness.coerceIn(0f, 1f))
    private var texelX = 0f
    private var texelY = 0f

    override fun onConfigured(
        inputWidth: Int,
        inputHeight: Int,
    ): Size {
        texelX = 1f / inputWidth
        texelY = 1f / inputHeight
        return Size(inputWidth, inputHeight)
    }

    override fun bindUniforms() {
        glProgram.setFloatUniform("uTexelX", texelX)
        glProgram.setFloatUniform("uTexelY", texelY)
        glProgram.setFloatUniform("uPeak", peak)
    }

    private companion object {
        private val FRAGMENT_SHADER =
            """
            ${FRAGMENT_PRECISION_HEADER}
            uniform sampler2D ${INPUT_SAMPLER};
            uniform float uTexelX;
            uniform float uTexelY;
            uniform float uPeak;
            varying vec2 vTexSamplingCoord;

            void main() {
              // 半径固定为一个输入像素的十字邻域，越界部分由纹理的边缘钳制补齐
              vec3 b = texture2D(uTexSampler, vTexSamplingCoord + vec2(0.0, -uTexelY)).rgb;
              vec3 d = texture2D(uTexSampler, vTexSamplingCoord + vec2(-uTexelX, 0.0)).rgb;
              vec3 e = texture2D(uTexSampler, vTexSamplingCoord).rgb;
              vec3 f = texture2D(uTexSampler, vTexSamplingCoord + vec2(uTexelX, 0.0)).rgb;
              vec3 h = texture2D(uTexSampler, vTexSamplingCoord + vec2(0.0, uTexelY)).rgb;

              // 近似线性域（gamma 2.0）：CAS 是线性滤波器，直接在感知域上跑会过锐
              b *= b;
              d *= d;
              e *= e;
              f *= f;
              h *= h;

              // 局部最小/最大值给出对比度。离信号上下限越近、局部对比越大，
              // 可用的锐化量越小，所以边缘两侧不会出现过冲
              vec3 mn = min(min(d, e), min(min(b, h), f));
              vec3 mx = max(max(d, e), max(max(b, h), f));
              vec3 amp = clamp(min(mn, 1.0 - mx) / max(mx, 1e-4), 0.0, 1.0);
              vec3 w = sqrt(amp) * uPeak;

              //   0 w 0
              //   w 1 w      归一化后仍是原图的加权平均，平坦区域不变
              //   0 w 0
              vec3 sharpened = (e + (b + d + f + h) * w) / (1.0 + 4.0 * w);
              gl_FragColor = vec4(sqrt(clamp(sharpened, 0.0, 1.0)), 1.0);
            }
            """.trimIndent()
    }
}
