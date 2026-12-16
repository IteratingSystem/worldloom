package org.worldloom.system;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Mesh;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.glutils.ShaderProgram;
import org.worldloom.light.TopDownShadowConfig;

/** 最终日光/点光合成阶段，独占日光阴影与环境光合成前的场景颜色副本。 */
final class ShadowCompositePass {
    private final PixelPerfectRenderSystem pixelPerfectRenderSystem;
    private final TopDownShadowConfig config;
    private final Mesh screenQuad;
    private final ShaderProgram sunCompositeShader, pointCompositeShader;
    private Texture sceneColor;

    /** 借用已成功构建的渲染资源，所有权仍在TopDownShadowSystem。 */
    ShadowCompositePass(PixelPerfectRenderSystem target, TopDownShadowConfig config, Mesh quad,
                        ShaderProgram sunShader, ShaderProgram pointShader) {
        pixelPerfectRenderSystem = target;
        this.config = config;
        screenQuad = quad;
        sunCompositeShader = sunShader;
        pointCompositeShader = pointShader;
    }

    /** 以普通透明混合合成日光遮罩，继续使用既有世界渲染目标。 */
    void sun(ShadowBuffers buffers, ShadowView view) {
        pixelPerfectRenderSystem.resumeWorldTarget();
        Gdx.gl.glEnable(GL20.GL_BLEND);
        Gdx.gl.glBlendFunc(GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA);
        bindCompositeMasks(buffers, view, sunCompositeShader);
        sunCompositeShader.setUniformf(
            "u_shadowOpacity", config.getSunShadowOpacity());
        screenQuad.render(sunCompositeShader, GL20.GL_TRIANGLE_FAN);
        finishComposite();
    }

    /** 在日光阴影和环境光合成前复制世界颜色，供逐灯合成使用原始材质色。 */
    void captureSceneColor() {
        pixelPerfectRenderSystem.resumeWorldTarget();
        int width = pixelPerfectRenderSystem.getRenderWidth();
        int height = pixelPerfectRenderSystem.getRenderHeight();
        Gdx.gl.glActiveTexture(GL20.GL_TEXTURE0);
        if (sceneColor == null || sceneColor.getWidth() != width || sceneColor.getHeight() != height) {
            Texture next = new Texture(width, height, Pixmap.Format.RGBA8888);
            try {
                next.setFilter(Texture.TextureFilter.Nearest, Texture.TextureFilter.Nearest);
            } catch (RuntimeException | Error failure) {
                next.dispose();
                throw failure;
            }
            Texture previous = sceneColor;
            sceneColor = next;
            if (previous != null) previous.dispose();
        }
        sceneColor.bind(0);
        Gdx.gl.glCopyTexSubImage2D(GL20.GL_TEXTURE_2D, 0, 0, 0, 0, 0, width, height);
    }

    /** 环境光后按当前照度余量累加点光贡献，保留世界透明度。 */
    void point(ShadowBuffers buffers, ShadowView view, Texture lightMap, float ambientScale) {
        pixelPerfectRenderSystem.resumeWorldTarget();
        Gdx.gl.glEnable(GL20.GL_BLEND);
        Gdx.gl.glBlendFuncSeparate(GL20.GL_ONE, GL20.GL_ONE, GL20.GL_ZERO, GL20.GL_ONE);
        sceneColor.bind(4);
        buffers.receiverShadowMask.getColorBufferTexture().bind(3);
        buffers.entityMask.getColorBufferTexture().bind(2);
        buffers.groundShadowMask.getColorBufferTexture().bind(1);
        lightMap.bind(0);
        pointCompositeShader.bind();
        pointCompositeShader.setUniformi("u_lightMap", 0);
        pointCompositeShader.setUniformi("u_groundShadow", 1);
        pointCompositeShader.setUniformi("u_entityMask", 2);
        pointCompositeShader.setUniformi("u_receiverShadow", 3);
        pointCompositeShader.setUniformi("u_sceneColor", 4);
        pointCompositeShader.setUniformf("u_ambientScale", ambientScale);
        view.applyUniforms(pointCompositeShader);
        ShadowView.applyDrawBounds(pointCompositeShader, view.pointDrawBounds());
        screenQuad.render(pointCompositeShader, GL20.GL_TRIANGLE_FAN);
        finishComposite();
    }

    /** 释放本阶段创建的场景颜色副本。 */
    void dispose() {
        if (sceneColor != null) {
            sceneColor.dispose();
            sceneColor = null;
        }
    }

    /** 绑定三张日光遮罩并写入统一视口参数。 */
    private void bindCompositeMasks(ShadowBuffers buffers, ShadowView view, ShaderProgram shader) {
        buffers.receiverShadowMask.getColorBufferTexture().bind(2);
        buffers.entityMask.getColorBufferTexture().bind(1);
        buffers.groundShadowMask.getColorBufferTexture().bind(0);
        shader.bind();
        shader.setUniformi("u_groundShadow", 0);
        shader.setUniformi("u_entityMask", 1);
        shader.setUniformi("u_receiverShadow", 2);
        view.applyUniforms(shader);
    }

    /** 结束合成，恢复默认活动纹理单元并关闭混合。 */
    private void finishComposite() {
        Gdx.gl.glActiveTexture(GL20.GL_TEXTURE0);
        Gdx.gl.glDisable(GL20.GL_BLEND);
    }
}
