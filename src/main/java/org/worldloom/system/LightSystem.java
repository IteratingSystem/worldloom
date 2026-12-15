package org.worldloom.system;

import box2dLight.RayHandler;
import com.artemis.BaseSystem;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.math.Interpolation;
import com.badlogic.gdx.math.MathUtils;

/**
 * @author: WenLong
 * @date: 2026/1/14
 * @description: 光线系统, 使用box2dLight
 */

public class LightSystem extends BaseSystem {

    private CameraSystem cameraSystem;
    private B2dSystem b2dSystem;
    private PixelPerfectRenderSystem pixelPerfectRenderSystem;
    private final Color ambientLight = new Color(0.5f, 0.5f, 0.5f, 1f);

    public RayHandler rayHandler;
    private boolean enable;
    public LightSystem(boolean enable){
        this.enable = enable;
    }
    @Override
    protected void initialize() {
        super.initialize();

        if(!enable){
            return;
        }
        //光线相关
        RayHandler.useDiffuseLight(true);
        rayHandler = new RayHandler(b2dSystem.box2DWorld);
        rayHandler.setBlurNum(3);
        rayHandler.setAmbientLight(ambientLight);
    }

    /** 使用观察图的物理世界计算遮挡，灯光对象继续复用原有处理器。 */
    @Override
    protected void processSystem() {
        if(!enable){
            return;
        }

        if (rayHandler == null) {
            return;
        }
        rayHandler.setWorld(b2dSystem.box2DWorld);
        rayHandler.setCombinedMatrix(cameraSystem.camera);
        rayHandler.update();
        rayHandler.prepareRender();
        // box2dlights结束内部光照缓冲后会绑定默认屏幕，需要恢复世界目标。
        pixelPerfectRenderSystem.resumeWorldTarget();
        rayHandler.renderOnly();
    }
    /** 更新渲染使用的环境光，并复制颜色以隔离调用方后续修改。 */
    public void setAmbientLight(Color color){
        if(!enable){
            return;
        }

        ambientLight.set(color);
        rayHandler.setAmbientLight(ambientLight);
    }

    /** 从已应用的环境光亮度计算点光贡献，低照度平滑接近原强度。 */
    float pointLightAmbientScale() {
        if (!enable) return 1f;
        float brightness = 0.2126f * ambientLight.r + 0.7152f * ambientLight.g + 0.0722f * ambientLight.b;
        return 1f - Interpolation.smooth.apply(MathUtils.clamp(brightness, 0f, 1f));
    }
    @Override
    protected void dispose() {
        super.dispose();
        if (rayHandler != null) {
            rayHandler.dispose();
        }
    }


}
