package org.worldloom.system;

import com.artemis.Aspect;
import com.artemis.BaseEntitySystem;
import com.artemis.ComponentMapper;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.SpriteBatch;
import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Vector2;
import org.worldloom.component.Inert;
import org.worldloom.component.LightBeam;
import org.worldloom.component.Pos;
import org.worldloom.component.Render;
import org.worldloom.component.TopDownPointLight;
import org.worldloom.render.MapVisibility;
import org.worldloom.render.RenderGeometry;
import org.worldloom.render.RenderResources;

/** 在环境光之后叠加世界空间光束。共享软遮罩和绘制批次，不创建额外点光或帧缓冲。 */
public final class LightBeamSystem extends BaseEntitySystem {
    private static final int SEGMENTS = 16;
    private final float scale;
    private final Vector2 start = new Vector2();
    private final Vector2 end = new Vector2();
    private final float[] quad = new float[20];
    private ComponentMapper<LightBeam> beams;
    private ComponentMapper<TopDownPointLight> lights;
    private ComponentMapper<Pos> positions;
    private ComponentMapper<Render> renders;
    private CameraSystem cameras;
    private LightSystem lighting;
    private SpriteBatch batch;
    private Texture mask;

    /** 引擎自动安装，世界缩放和点光源保持一致。 */
    public LightBeamSystem(float worldScale) {
        super(Aspect.all(LightBeam.class, Pos.class).exclude(Inert.class));
        scale = worldScale;
    }

    /** 首条可见光束开始绘制，同一帧只提交一个共享批次。 */
    @Override protected void processSystem() {
        var ids = subscription.getEntities();
        if (ids.isEmpty()) return;
        float ambient = lighting.pointLightAmbientScale();
        try {
            for (int i = 0; i < ids.size(); i++) draw(ids.get(i), ambient);
        } finally {
            if (batch != null && batch.isDrawing()) batch.end();
        }
    }

    /** 绑定时直接用点光组件的本帧坐标，即使落点在屏外、尚未创建物理灯也能绘制。 */
    private void draw(int id, float ambient) {
        LightBeam beam = beams.get(id);
        if (!beam.onOff || !MapVisibility.inViewedMap(world, id)) return;
        TopDownPointLight light = beam.linkPointLight ? lights.get(id) : null;
        if (beam.linkPointLight && (light == null || !light.onOff)) return;
        Color color = light == null ? beam.color : light.color;
        float strength = color.a * (beam.useAmbient ? ambient : 1f);
        if (!(strength > 0f)) return;

        Pos pos = positions.get(id);
        Render render = renders.get(id);
        RenderGeometry.lightPosition(pos, render, beam.startX, beam.startY, beam.followRotation, scale, start);
        if (light == null) {
            RenderGeometry.lightPosition(pos, render, beam.endX, beam.endY, beam.followRotation, scale, end);
        } else {
            RenderGeometry.lightPosition(pos, render, light.offsetX, light.offsetY, light.followRotation, scale, end);
        }
        float dx = end.x - start.x, dy = end.y - start.y;
        float length = Vector2.len(dx, dy);
        if (!(length > 0f) || !Float.isFinite(length)) return;
        float width = Math.max(beam.middleWidth, Math.max(beam.startWidth, beam.endWidth));
        float pad = scale * Math.max(beam.glowRadius, width * .5f);
        if (!(pad > 0f) || !cameras.camera.frustum.boundsInFrustum(start.x + dx * .5f, start.y + dy * .5f, 0,
            Math.abs(dx) * .5f + pad, Math.abs(dy) * .5f + pad, 1)) return;

        beginBatch();
        if (beam.glowRadius > 0f) {
            float radius = beam.glowRadius * scale;
            glow(color, radius, strength * .48f);
            glow(color, radius * (7f / 24f), strength);
        }
        if (width > 0f) drawStrip(beam, dx, dy, length, color, strength);
    }

    /** 首次可见时才申请图形资源，加法混合保留目标缓冲的透明度。 */
    private void beginBatch() {
        if (batch == null) {
            batch = new SpriteBatch(256);
            batch.setBlendFunctionSeparate(GL20.GL_SRC_ALPHA, GL20.GL_ONE, GL20.GL_ZERO, GL20.GL_ONE);
        }
        if (mask == null) mask = RenderResources.createSoftMask(64, .14f);
        if (!batch.isDrawing()) {
            batch.setProjectionMatrix(cameras.camera.combined);
            batch.begin();
        }
    }

    /** 用同一遮罩绘制起点的柔光和亮芯。 */
    private void glow(Color color, float radius, float strength) {
        batch.setColor(color.r, color.g, color.b, strength);
        batch.draw(mask, start.x - radius, start.y - radius, radius * 2, radius * 2);
    }

    /** 扩散光加密起点处的采样，自定义中宽时保证采到中点拐角。 */
    private void drawStrip(LightBeam beam, float dx, float dy, float length, Color color, float strength) {
        float nx = -dy / length, ny = dx / length;
        float radius = beam.widthAt(0) * scale * .5f;
        float tint = tintAt(beam, color, strength, 0f);
        float px = start.x, py = start.y;
        for (int i = 1; i <= SEGMENTS; i++) {
            vertex(0, px - nx * radius, py - ny * radius, tint, 0);
            vertex(5, px + nx * radius, py + ny * radius, tint, 1);
            float t = i / (float) SEGMENTS;
            if (beam.middleWidth < 0 && beam.startWidth < beam.endWidth) t *= t;
            radius = beam.widthAt(t) * scale * .5f;
            px = start.x + dx * t;
            py = start.y + dy * t;
            tint = tintAt(beam, color, strength, t);
            vertex(10, px + nx * radius, py + ny * radius, tint, 1);
            vertex(15, px - nx * radius, py - ny * radius, tint, 0);
            batch.draw(mask, quad, 0, quad.length);
        }
    }

    /** 纵向亮度插值和可选的末端淡出。 */
    static float tintAt(LightBeam beam, Color color, float strength, float t) {
        float alpha = MathUtils.lerp(beam.startAlpha, beam.endAlpha, t);
        if (beam.endFade > 0) alpha *= Math.min(1f, (1f - t) / Math.min(1f, beam.endFade));
        return Color.toFloatBits(color.r, color.g, color.b, MathUtils.clamp(strength * alpha, 0f, 1f));
    }

    /** 写入批次顶点，固定采样遮罩中线，复用顶点数组。 */
    private void vertex(int index, float x, float y, float tint, float u) {
        quad[index] = x;
        quad[index + 1] = y;
        quad[index + 2] = tint;
        quad[index + 3] = u;
        quad[index + 4] = .5f;
    }

    /** 释放本系统独占的遮罩和批次。 */
    @Override protected void dispose() {
        if (mask != null) mask.dispose();
        if (batch != null) batch.dispose();
    }
}
