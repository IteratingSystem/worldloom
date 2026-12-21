package org.worldloom.system;

import box2dLight.RayHandler;
import com.artemis.World;
import com.artemis.Aspect;
import com.artemis.EntitySubscription;
import com.artemis.ComponentMapper;
import com.artemis.utils.IntBag;
import org.worldloom.component.Pos;
import org.worldloom.component.Inert;
import org.worldloom.component.Render;
import org.worldloom.render.MapVisibility;
import org.worldloom.render.RenderGeometry;
import com.badlogic.gdx.math.Vector2;

/** 观察图点光的生命周期与逐灯绘制；物理世界及RayHandler均由外部系统持有。 */
final class ShadowPointLights {
    private final World world;
    private final float worldScale;
    private final RayHandler pointRayHandler;
    private final ComponentMapper<Pos> mPos;
    private final ComponentMapper<Render> mRender;
    private final ComponentMapper<org.worldloom.component.TopDownPointLight> mTopDownPointLight;
    private final EntitySubscription pointLightSubscription;

    private final IntBag viewedLights = new IntBag();
    private final com.badlogic.gdx.math.Rectangle viewBounds = new com.badlogic.gdx.math.Rectangle();
    private final Vector2 lightPosition = new Vector2();

    /** 只订阅现有实体，后台地图灯光不创建渲染资源。 */
    ShadowPointLights(World world, float scale, RayHandler handler) {
        this.world = world;
        worldScale = scale;
        pointRayHandler = handler;
        mPos = world.getMapper(Pos.class);
        mRender = world.getMapper(Render.class);
        mTopDownPointLight = world.getMapper(org.worldloom.component.TopDownPointLight.class);
        pointLightSubscription = world.getAspectSubscriptionManager().get(
            Aspect.all(Pos.class, org.worldloom.component.TopDownPointLight.class).exclude(Inert.class));
    }

    /** 复用本帧已筛选的灯光；完全不能影响视域的灯不触发合成。 */
    boolean hasViewedLights() { return !viewedLights.isEmpty(); }

    /** 按完整视锥与一纹素对齐余量构造保守范围，保留屏外可照入的光源。 */
    private void updateView(com.badlogic.gdx.graphics.OrthographicCamera camera, int width, int height) {
        float minX = Float.POSITIVE_INFINITY, minY = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY;
        for (var corner : camera.frustum.planePoints) {
            minX = Math.min(minX, corner.x); minY = Math.min(minY, corner.y);
            maxX = Math.max(maxX, corner.x); maxY = Math.max(maxY, corner.y);
        }
        float padX = Math.abs(camera.viewportWidth * camera.zoom) / Math.max(1, width);
        float padY = Math.abs(camera.viewportHeight * camera.zoom) / Math.max(1, height);
        viewBounds.set(minX - padX, minY - padY, maxX - minX + 2 * padX, maxY - minY + 2 * padY);
    }

    /** 圆形照明范围与保守视域相交才需要逐灯更新；非有限配置保留旧处理路径。 */
    private boolean affectsView(float x, float y, float radius) {
        if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(radius)) return true;
        float dx = Math.max(viewBounds.x - x, Math.max(0f, x - viewBounds.x - viewBounds.width));
        float dy = Math.max(viewBounds.y - y, Math.max(0f, y - viewBounds.y - viewBounds.height));
        return (double) dx * dx + (double) dy * dy <= (double) radius * radius;
    }

    /** 将遮挡世界绑定到观察图，仅为本图创建点光源，避免后台地图污染光照。 */
    void synchronize(com.badlogic.gdx.physics.box2d.World physics,
                     com.badlogic.gdx.graphics.OrthographicCamera camera, int width, int height) {
        viewedLights.clear();
        if (pointLightSubscription.getEntities().isEmpty()) return;
        updateView(camera, width, height);
        pointRayHandler.setWorld(physics);
        IntBag entities = pointLightSubscription.getEntities();
        int[] ids = entities.getData();
        for (int i = 0; i < entities.size(); i++) {
            int entityId = ids[i];
            org.worldloom.component.TopDownPointLight component =
                mTopDownPointLight.get(entityId);
            // 熄灯与后台图不计算偏移、旋转和圆形裁剪。
            if (!component.onOff || !MapVisibility.inViewedMap(world, entityId)) {
                if (component.light != null && component.light.isActive()) component.light.setActive(false);
                continue;
            }
            RenderGeometry.lightPosition(mPos.get(entityId), mRender.get(entityId), component.offsetX, component.offsetY,
                component.followRotation, worldScale, lightPosition);
            float x = lightPosition.x;
            float y = lightPosition.y;
            float radius = component.light == null ? Math.max(0.01f, component.distance * worldScale)
                : component.light.getDistance();
            if (!affectsView(x, y, radius)) {
                if (component.light != null) {
                    component.light.setActive(false);
                }
                continue;
            }
            if (component.light == null) {
                component.light = new org.worldloom.light.TopDownPointLight(
                    pointRayHandler, Math.max(3, component.rays), component.color,
                    Math.max(0.01f, component.distance * worldScale),
                    x, y,
                    Math.max(0.01f, component.height * worldScale));
            }
            component.light.setPosition(x, y);
            component.light.setActive(false);
            viewedLights.add(entityId);
        }
    }

    /** 桶半宽和额外投影高度合计为 padding，球形范围取外接方形，随后仍逐实体精确判断。 */
    boolean affectsCell(float x, float y, float padding) {
        for (int i = 0; i < viewedLights.size(); i++) {
            var light = mTopDownPointLight.get(viewedLights.get(i)).light;
            light.getShadowPosition(lightPosition);
            float reach = light.getShadowRange() + padding + .01f;
            if (Math.abs(lightPosition.x - x) <= reach && Math.abs(lightPosition.y - y) <= reach) return true;
        }
        return false;
    }

    /** 逐灯传递所属实体与灯光组件，屏外光源仍可照亮视域内区域。 */
    void render(com.badlogic.gdx.graphics.OrthographicCamera camera,
                java.util.function.ObjIntConsumer<org.worldloom.component.TopDownPointLight> composite) {
        IntBag entities = viewedLights;
        int[] ids = entities.getData();
        pointRayHandler.setCombinedMatrix(camera);
        // 独立的点光 RayHandler 每轮只激活一盏灯。结束后保持停用，省掉全量恢复和下一帧再停用。
        for (int i = 0; i < entities.size(); i++) {
            var component = mTopDownPointLight.get(ids[i]);
            if (component == null || !component.onOff || component.light == null
                || !MapVisibility.inViewedMap(world, ids[i])) continue;
            var light = component.light;
            light.setActive(true);
            try {
                pointRayHandler.update();
                pointRayHandler.prepareRender();
                composite.accept(component, ids[i]);
            } finally {
                light.setActive(false);
            }
        }
    }
}
