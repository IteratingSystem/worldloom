package org.worldloom.system;

import com.artemis.annotations.All;
import com.badlogic.gdx.math.Vector2;
import net.mostlyoriginal.api.plugin.extendedcomponentmapper.M;
import org.worldloom.component.PointLight;
import org.worldloom.component.Pos;
import org.worldloom.component.Render;
import org.worldloom.render.RenderGeometry;

/**
 * 更新Box2D Lights传统点光源。
 */
@All({Pos.class, PointLight.class})
public class PointLightSystem extends ViewedMapIteratingSystem {
    private LightSystem lightSystem;
    private M<Pos> mPos;
    private M<PointLight> mPointLight;
    private M<Render> mRender;
    private final Vector2 lightPosition = new Vector2();
    private final float worldScale;

    /** 保留默认世界缩放下的独立系统构造入口。 */
    public PointLightSystem() {
        this(1f);
    }

    /** 使用引擎世界缩放，使光源位置与精灵坐标一致。 */
    public PointLightSystem(float worldScale) {
        this.worldScale = worldScale;
    }

    /** 仅创建观察图的灯光，已离图的灯光停用但保留对象以便返回时恢复。 */
    @Override
    protected void processViewed(int entityId) {
        if (lightSystem.rayHandler == null) {
            return;
        }

        PointLight pointLight = mPointLight.get(entityId);
        RenderGeometry.lightPosition(mPos.get(entityId), mRender.get(entityId),
            pointLight.offsetX, pointLight.offsetY, pointLight.followRotation, worldScale, lightPosition);
        if (pointLight.light == null) {
            pointLight.light = new box2dLight.PointLight(
                lightSystem.rayHandler,
                pointLight.rays,
                pointLight.color,
                pointLight.distance,
                lightPosition.x,
                lightPosition.y);
        }

        pointLight.light.setActive(pointLight.onOff);
        pointLight.light.setPosition(lightPosition.x, lightPosition.y);
    }
    /** 离开观察图后立即停用旧灯光，不能仅跳过更新而让光源继续渲染。 */
    @Override protected void processOutsideView(int entityId) {
        PointLight pointLight = mPointLight.get(entityId);
        if (pointLight.light != null) pointLight.light.setActive(false);
    }
}
