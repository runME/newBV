package dev.frost819.newbv.player.impl.exo.effect

import android.opengl.GLES20
import androidx.annotation.OptIn
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram

/** 着色器里输入纹理采样器的名字；[BaseEnhanceShaderProgram] 每帧自动绑定。 */
internal const val INPUT_SAMPLER = "uTexSampler"

/** Media3 全屏四边形的顶点属性名。 */
private const val FRAME_POSITION_ATTRIBUTE = "aFramePosition"

/**
 * 全屏四边形的顶点着色器（GLSL ES 1.00）。
 *
 * 中间效果的输入是 Media3 转存好的内部纹理，纹理坐标与裁剪坐标一一对应，
 * 不需要 Media3 自带顶点着色器里的那两个变换矩阵。
 */
internal val FULL_SCREEN_VERTEX_SHADER =
    """
    #version 100
    attribute vec4 aFramePosition;
    varying vec2 vTexSamplingCoord;
    void main() {
      gl_Position = aFramePosition;
      vTexSamplingCoord = aFramePosition.xy * 0.5 + 0.5;
    }
    """.trimIndent()

/**
 * 片元着色器通用的精度声明：支持 highp 的设备用 highp，否则退回 mediump。
 *
 * 纹理坐标必须尽量用 highp：mediump 只有 10 位尾数，在大纹理上取相邻像素会取到同一个位置。
 */
internal val FRAGMENT_PRECISION_HEADER =
    """
    #version 100
    #ifdef GL_FRAGMENT_PRECISION_HIGH
    precision highp float;
    #else
    precision mediump float;
    #endif
    """.trimIndent()

/**
 * 播放器自带着色器程序的公共骨架。
 *
 * Media3 的 [BaseGlShaderProgram] 已经管好了输入输出纹理池、监听器与错误上报，
 * 这里只补三件事：持有 [GlProgram]、在首次配置时挂上全屏四边形的顶点、
 * 在每帧绘制时让子类填 uniform 并出图。
 *
 * @param glProgram 子类编译好的着色器程序，片元着色器必须声明采样器 [INPUT_SAMPLER]
 */
@OptIn(UnstableApi::class)
internal abstract class BaseEnhanceShaderProgram(
    protected val glProgram: GlProgram,
) : BaseGlShaderProgram(
        // useHighPrecisionColorComponents =
        false,
        // texturePoolCapacity =
        1,
    ) {
    /** 尺寸配置完成，返回输出尺寸。 */
    protected abstract fun onConfigured(
        inputWidth: Int,
        inputHeight: Int,
    ): Size

    /** 绑定除采样器之外的 uniform；采样器在调用前已经绑定好。 */
    protected abstract fun bindUniforms()

    override fun configure(
        inputWidth: Int,
        inputHeight: Int,
    ): Size {
        glProgram.setBufferAttribute(
            FRAME_POSITION_ATTRIBUTE,
            GlUtil.getNormalizedCoordinateBounds(),
            GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE,
        )
        return onConfigured(inputWidth, inputHeight)
    }

    override fun drawFrame(
        inputTexId: Int,
        presentationTimeUs: Long,
    ) {
        // uniform 只作用于当前使用的程序，所以必须先 use() 再设
        glProgram.use()
        // 采样器固定用 0 号纹理单元
        glProgram.setSamplerTexIdUniform(INPUT_SAMPLER, inputTexId, 0)
        bindUniforms()
        glProgram.bindAttributesAndUniforms()
        // 四个顶点的三角带（从第 0 个顶点起）构成一个覆盖整个输出纹理的四边形
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GlUtil.checkGlError()
    }

    @Throws(VideoFrameProcessingException::class)
    override fun release() {
        try {
            glProgram.delete()
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e)
        }
        super.release()
    }
}
