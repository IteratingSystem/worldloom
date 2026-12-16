package org.worldloom.system;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.glutils.ShaderProgram;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Rectangle;
import com.badlogic.gdx.utils.BufferUtils;
import java.nio.IntBuffer;

/** 阴影阶段的视口与GL纹理状态；不拥有相机或纹理，成对捕获/恢复。 */
final class ShadowView {
    // 单轮灯光模糊、线性采样、阴影柔化和相机纹素对齐共用屏幕边缘余量。
    private static final float POINT_PADDING_TEXELS = 9f;
    private final IntBuffer glStateBuffer = BufferUtils.newIntBuffer(1);
    private final int[] previousTextureBindings = new int[5];
    private float shadowCameraOriginalX, shadowCameraOriginalY;
    private float shadowUvOffsetX, shadowUvOffsetY;
    private float shadowTexelOriginX, shadowTexelOriginY;
    private boolean shadowCameraActive;
    private int bufferWidth, bufferHeight;
    private final Matrix4 heightMapProjection = new Matrix4();
    private final Matrix4 heightMapClipScale = new Matrix4();
    private final Rectangle pointBounds = new Rectangle();
    private final Rectangle pointDrawBounds = new Rectangle();
    private final Rectangle pointHeightBounds = new Rectangle();
    private float worldUpUvX, worldUpUvY;

    /**
     * 横向对齐单纹素，纵向对齐地面遮罩和高度图共用的两行采样网格。
     * 主世界仍按屏幕像素移动，二者的差值在最终合成时补偿。
     */
    void beginCamera(com.badlogic.gdx.graphics.OrthographicCamera camera, int bufferWidth, int bufferHeight) {
        if (shadowCameraActive || bufferWidth <= 0 || bufferHeight <= 0) {
            return;
        }
        this.bufferWidth = bufferWidth;
        this.bufferHeight = bufferHeight;
        shadowCameraOriginalX = camera.position.x;
        shadowCameraOriginalY = camera.position.y;
        float viewWidth = camera.viewportWidth
            * camera.zoom;
        float viewHeight = camera.viewportHeight
            * camera.zoom;
        float texelX = viewWidth / bufferWidth;
        float texelY = viewHeight / bufferHeight;
        float shadowX = snapDown(shadowCameraOriginalX, texelX);
        // 取最近的双行网格点，将主相机和阴影相机的偏移限制在一个源纹素内。
        double rowPair = 2d * texelY;
        float shadowY = (float) (Math.floor(shadowCameraOriginalY / rowPair + 0.5d) * rowPair);
        // 缓冲左下角相对于世界原点的纹素坐标，供柔化采样保持固定相位。
        shadowTexelOriginX = shadowX / texelX - bufferWidth * 0.5f;
        shadowTexelOriginY = shadowY / texelY - bufferHeight * 0.5f;
        shadowUvOffsetX = (shadowCameraOriginalX - shadowX) / viewWidth;
        shadowUvOffsetY = (shadowCameraOriginalY - shadowY) / viewHeight;
        camera.position.set(
            shadowX, shadowY, camera.position.z);
        camera.update();
        shadowCameraActive = true;
    }

    /** 恢复像素相机本帧用于世界渲染的位置。 */
    void endCamera(com.badlogic.gdx.graphics.OrthographicCamera camera) {
        if (!shadowCameraActive) {
            return;
        }
        camera.position.set(
            shadowCameraOriginalX, shadowCameraOriginalY,
            camera.position.z);
        camera.update();
        shadowCameraActive = false;
    }

    /** 只扩展高度图的裁剪范围，保留同一相机中心和每个源纹素覆盖的世界距离。 */
    Matrix4 heightMapProjection(Matrix4 cameraProjection, int width, int height) {
        return heightMapProjection.set(cameraProjection).mulLeft(heightMapClipScale.setToScaling(
            (float) bufferWidth / width, (float) bufferHeight / height, 1f));
    }

    /** 将灯的世界照明圆投影为阴影视口矩形，并为合成和地面遮罩保留纹素余量。 */
    void setPointBounds(Matrix4 projection, float x, float y, float radius) {
        float[] m = projection.val;
        float u = (m[Matrix4.M00] * x + m[Matrix4.M01] * y + m[Matrix4.M03]) * 0.5f + 0.5f;
        float v = (m[Matrix4.M10] * x + m[Matrix4.M11] * y + m[Matrix4.M13]) * 0.5f + 0.5f;
        float du = (float) Math.hypot(m[Matrix4.M00], m[Matrix4.M01]) * radius * 0.5f;
        float dv = (float) Math.hypot(m[Matrix4.M10], m[Matrix4.M11]) * radius * 0.5f;
        worldUpUvX = m[Matrix4.M01] * 0.5f;
        worldUpUvY = m[Matrix4.M11] * 0.5f;
        pointBounds.set(u - du, v - dv, 2f * du, 2f * dv);
        float padX = POINT_PADDING_TEXELS / bufferWidth;
        float padY = POINT_PADDING_TEXELS / bufferHeight;
        setClippedBounds(pointDrawBounds, u - du - padX, v - dv - padY, u + du + padX, v + dv + padY);
    }

    /** 返回当前灯的场景合成和地面遮罩绘制范围。 */
    Rectangle pointDrawBounds() {
        return pointDrawBounds;
    }

    /** 包含正面起点的纵深偏移、灯具高度及扩展高度图的线性采样边缘。 */
    Rectangle pointHeightBounds(int width, int height, int expandedHeight, float halfDepth, float lightHeight) {
        float scaleX = (float) bufferWidth / width;
        float scaleY = (float) bufferHeight / height;
        float dxFront = -halfDepth * worldUpUvX;
        float dyFront = -halfDepth * worldUpUvY;
        float dxLight = lightHeight * worldUpUvX;
        float dyLight = lightHeight * worldUpUvY;
        setClippedBounds(pointHeightBounds,
            0.5f + (pointBounds.x + Math.min(0f, Math.min(dxFront, dxLight)) - 0.5f) * scaleX - 2f / width,
            0.5f + (pointBounds.y + Math.min(0f, Math.min(dyFront, dyLight)) - 0.5f) * scaleY - 2f / expandedHeight,
            0.5f + (pointBounds.x + pointBounds.width + Math.max(0f, Math.max(dxFront, dxLight)) - 0.5f)
                * scaleX + 2f / width,
            0.5f + (pointBounds.y + pointBounds.height + Math.max(0f, Math.max(dyFront, dyLight)) - 0.5f)
                * scaleY + 2f / expandedHeight);
        return pointHeightBounds;
    }

    /** 用归一化目标坐标限制绘制，非有限的配置退回全视口。 */
    private static void setClippedBounds(Rectangle target, float left, float bottom, float right, float top) {
        if (!Float.isFinite(left) || !Float.isFinite(bottom) || !Float.isFinite(right) || !Float.isFinite(top)) {
            target.set(0f, 0f, 1f, 1f);
            return;
        }
        left = MathUtils.clamp(left, 0f, 1f);
        bottom = MathUtils.clamp(bottom, 0f, 1f);
        target.set(left, bottom, MathUtils.clamp(right, 0f, 1f) - left, MathUtils.clamp(top, 0f, 1f) - bottom);
    }

    /** 写入局部矩形的两角，空参数表示仍绘制完整目标。 */
    static void applyDrawBounds(ShaderProgram shader, Rectangle bounds) {
        if (bounds == null) shader.setUniformf("u_drawBounds", 0f, 0f, 1f, 1f);
        else shader.setUniformf("u_drawBounds", bounds.x, bounds.y, bounds.x + bounds.width, bounds.y + bounds.height);
    }

    /** 阴影源缓冲取偶数高度，每个降采样纹素始终对应两条完整源行。 */
    static int pairedHeight(int height) {
        return Math.max(2, height + (height & 1));
    }

    /** 以整对纹素对称扩展高度范围，容量增长时保留原有采样行配对。 */
    static int heightMapSize(int screenSize, float worldSize, float lowerOverflow, float upperOverflow, int limit) {
        float overflow = Math.max(lowerOverflow, upperOverflow);
        if (overflow < 0.001f || worldSize <= 0f) return screenSize;
        double padding = Math.ceil((overflow * screenSize / worldSize + 1f) / 32f) * 32d;
        int maxPadding = Math.max(0, (limit - screenSize) / 2);
        return screenSize + 2 * (int) Math.min(padding, maxPadding - (maxPadding & 1));
    }

    /** 查询 GPU 允许的单边纹理尺寸，供高度缓冲扩展使用。 */
    int maxTextureSize() { return getGlInteger(GL20.GL_MAX_TEXTURE_SIZE); }

    /** 对齐到不大于当前位置的缓冲纹素，避免阴影相机游移。 */
    private float snapDown(float value, float step) {
        if (step <= 0f) {
            return value;
        }
        return (float) Math.floor(value / step) * step;
    }

    /**
     * 保存本系统会占用的纹理单元，避免污染海洋等其它多纹理Shader。
     */
    int captureTextureBindings() {
        int activeTexture = getGlInteger(GL20.GL_ACTIVE_TEXTURE);
        for (int unit = 0; unit < previousTextureBindings.length; unit++) {
            Gdx.gl.glActiveTexture(GL20.GL_TEXTURE0 + unit);
            previousTextureBindings[unit] =
                getGlInteger(GL20.GL_TEXTURE_BINDING_2D);
        }
        Gdx.gl.glActiveTexture(activeTexture);
        return activeTexture;
    }

    /** 恢复本次阴影阶段占用的纹理单元。 */
    void restoreTextureBindings(int activeTexture) {
        for (int unit = 0; unit < previousTextureBindings.length; unit++) {
            Gdx.gl.glActiveTexture(GL20.GL_TEXTURE0 + unit);
            Gdx.gl.glBindTexture(
                GL20.GL_TEXTURE_2D, previousTextureBindings[unit]);
        }
        Gdx.gl.glActiveTexture(activeTexture);
    }

    /** 复用缓冲读取单个GL状态，不分配临时数组。 */
    private int getGlInteger(int parameter) {
        glStateBuffer.clear();
        Gdx.gl.glGetIntegerv(parameter, glStateBuffer);
        return glStateBuffer.get(0);
    }

    /** 写入阴影纹素大小、相对主相机偏移及世界纹素原点。 */
    void applyUniforms(ShaderProgram shader) {
        shader.setUniformf("u_shadowTexel",
            1f / bufferWidth, 1f / bufferHeight);
        shader.setUniformf("u_shadowUvOffset",
            shadowUvOffsetX, shadowUvOffsetY);
        shader.setUniformf("u_shadowTexelOrigin", shadowTexelOriginX, shadowTexelOriginY);
    }
}
