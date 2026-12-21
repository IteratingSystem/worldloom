package org.worldloom.system;

import box2dLight.RayHandler;
import com.artemis.Aspect;
import com.artemis.BaseSystem;
import com.artemis.EntitySubscription;
import com.artemis.utils.IntBag;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Mesh;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.VertexAttribute;
import com.badlogic.gdx.graphics.VertexAttributes;
import com.badlogic.gdx.graphics.g2d.SpriteBatch;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.graphics.glutils.FrameBuffer;
import com.badlogic.gdx.graphics.glutils.ShaderProgram;
import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Rectangle;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.utils.IntArray;
import com.badlogic.gdx.utils.ObjectMap;
import net.mostlyoriginal.api.plugin.extendedcomponentmapper.M;
import org.worldloom.component.Inert;
import org.worldloom.component.Pos;
import org.worldloom.component.Render;
import org.worldloom.component.SoarHeight;
import org.worldloom.component.TopDownShadow;
import org.worldloom.component.ZIndex;
import org.worldloom.light.SunLightConfig;
import org.worldloom.light.TopDownShadowConfig;
import org.worldloom.light.TopDownShadowLight;
import org.worldloom.light.TopDownSunLight;
import org.worldloom.light.OpaqueRegionCache;
import org.worldloom.light.ShadowVolumeGeometry;
import org.worldloom.manager.ShaderManager;
import org.worldloom.render.MapVisibility;
import org.worldloom.render.RenderGeometry;


/**
 * 为带有TopDownShadow组件的精灵生成并合成俯视角阴影。
 */
public class TopDownShadowSystem extends BaseSystem {
    private static final String TAG = TopDownShadowSystem.class.getSimpleName();
    private static final int SHADOW_SEGMENTS = 32;
    private static final int MAX_VOLUME_LAYERS = 16;
    private static final int GL_MAX_BLEND_EQUATION = 0x8008;
    private static final String SHADER_PATH = "shader/topdown/";

    private final float worldScale;
    private final TopDownShadowConfig config;
    private final SunLightConfig sunConfig;
    private float maxCasterHeight;
    // Pos 可直接写入，每帧按实际脚点重新分桶，同一桶只计算一次投影范围。
    private final com.badlogic.gdx.utils.LongMap<Boolean> shadowCells = new com.badlogic.gdx.utils.LongMap<>();
    private static final int CELL_PIXELS = 256;
    private final IntArray sortedShadowEntities = new IntArray();
    private final IntArray visibleReceivers = new IntArray();
    private final Rectangle receiverView = new Rectangle();
    private final Rectangle receiverBounds = new Rectangle();
    private final Rectangle entityBounds = new Rectangle();
    private final Rectangle heightMapBounds = new Rectangle();
    private final com.badlogic.gdx.utils.Array<ShadowOrder> shadowOrder = new com.badlogic.gdx.utils.Array<>();
    private final com.badlogic.gdx.utils.Array<ShadowOrder> shadowOrderSlots = new com.badlogic.gdx.utils.Array<>();
    private final Vector2 lightDirection = new Vector2();
    private final Vector2 lightPosition = new Vector2();
    private final Vector3 lightAxisU = new Vector3();
    private final Vector3 lightAxisV = new Vector3();
    private final Vector3 lightAxisDepth = new Vector3();
    private final OpaqueRegionCache opaqueRegions = new OpaqueRegionCache();
    private final ObjectMap<ShadowVolumeGeometry, Mesh> volumeMeshes = new ObjectMap<>();
    private final com.badlogic.gdx.utils.Array<com.badlogic.gdx.utils.Disposable> renderResources = new com.badlogic.gdx.utils.Array<>();

    /** 主线程在动态纹理改写或释放前调用；只释放派生轮廓和网格，不拥有调用方纹理。 */
    public void invalidateTexture(Texture texture) {
        for (ShadowVolumeGeometry geometry : opaqueRegions.invalidate(texture)) {
            Mesh mesh = volumeMeshes.remove(geometry);
            if (mesh != null) {
                renderResources.removeValue(mesh, true);
                mesh.dispose();
            }
        }
    }
    private ShadowBuffers buffers;
    private ShadowBuffers.HeightMap heightMap;
    // -2表示本帧高度图尚未生成，-1表示包含全部接收者的高度。
    private int heightMapExcludedEntity = -2;
    private int pointBufferWidth, pointBufferHeight;

    private B2dSystem b2dSystem;
    private CameraSystem cameraSystem;
    private PixelPerfectRenderSystem pixelPerfectRenderSystem;
    private TiledMapSystem tiledMapSystem;
    private M<Pos> mPos;
    private M<Render> mRender;
    private M<ZIndex> mZIndex;
    private M<SoarHeight> mSoarHeight;
    private M<TopDownShadow> mTopDownShadow;

    private EntitySubscription shadowSubscription;
    private RayHandler pointRayHandler;
    private TopDownSunLight sunLight;
    private SpriteBatch spriteBatch;
    private Mesh screenQuad;
    private Mesh projectedShadowMesh;
    private final Mesh[] volumeSliceMeshes = new Mesh[MAX_VOLUME_LAYERS + 1];
    private ShaderProgram heightMapShader;
    private ShaderProgram entityMaskShader;
    private ShaderProgram projectedShadowShader;
    private ShaderProgram receiverShader;
    private ShaderProgram lightSpaceCasterShader;
    private ShaderProgram lightSpaceGroundShader;
    private ShaderProgram sunCompositeShader;
    private ShaderProgram pointCompositeShader;
    private ShaderProgram depthDownsampleShader;
    private ShaderProgram depthExpandShader;
    private int bufferWidth;
    private int bufferHeight;
    private int maxTextureSize;
    private float shadowTime;
    private float lightUvMinX;
    private float lightUvMinY;
    private float lightUvSizeX;
    private float lightUvSizeY;
    private float lightDepthMin;
    private float lightDepthMax;
    private float lightDepthBias;
    private final ShadowView shadowView = new ShadowView();
    private ShadowPointLights pointLights;
    private ShadowCompositePass compositePass;
    private LightSystem lightSystem;
    public TopDownShadowSystem(float worldScale, TopDownShadowConfig config) {
        this(worldScale, config, new SunLightConfig());
    }

    public TopDownShadowSystem(float worldScale, TopDownShadowConfig config,
                               SunLightConfig sunConfig) {
        if (worldScale <= 0f) {
            throw new IllegalArgumentException("worldScale must be greater than zero");
        }
        if (config == null) {
            throw new IllegalArgumentException("config cannot be null");
        }
        if (sunConfig == null) {
            throw new IllegalArgumentException("sunConfig cannot be null");
        }
        this.worldScale = worldScale;
        this.config = config;
        this.sunConfig = sunConfig;
    }

    @Override
    protected void initialize() {
        maxTextureSize = shadowView.maxTextureSize();
        shadowSubscription = world.getAspectSubscriptionManager().get(
            Aspect.all(Render.class, Pos.class, ZIndex.class, TopDownShadow.class)
                .exclude(Inert.class));

        RayHandler.useDiffuseLight(true);
        try {
            pointRayHandler = own(new RayHandler(b2dSystem.box2DWorld));
            pointRayHandler.setAmbientLight(0f);
            pointRayHandler.setBlur(true);
            pointRayHandler.setBlurNum(1);
            pointRayHandler.setLightMapRendering(false);
            sunLight = new TopDownSunLight(pointRayHandler, 0f,
                config.getHeightRange());
            sunLight.setSunBearingDegree(sunConfig.getReferenceBearingDegree());
            sunLight.setElevationDegree(sunConfig.getMinimumElevationDegree());

            spriteBatch = own(new SpriteBatch());
            screenQuad = own(org.worldloom.render.RenderResources.createScreenQuad());
            projectedShadowMesh = own(createProjectedShadowMesh(SHADOW_SEGMENTS));
            ShaderProgram.pedantic = false;
            ShaderManager shaderManager = ShaderManager.getInstance();
            heightMapShader = compileShader(
                shaderManager.getVertexContext(SHADER_PATH + "sprite"),
                shaderManager.getFragmentContext(SHADER_PATH + "height_map"),
                "Height map");
            entityMaskShader = compileShader(
                shaderManager.getVertexContext(SHADER_PATH + "sprite"),
                shaderManager.getFragmentContext(SHADER_PATH + "entity_mask"),
                "Entity mask");
            projectedShadowShader = compileShader(
                shaderManager.getVertexContext(SHADER_PATH + "projected_shadow"),
                shaderManager.getFragmentContext(SHADER_PATH + "projected_shadow"),
                "Projected shadow");
            receiverShader = compileShader(
                shaderManager.getVertexContext(SHADER_PATH + "receiver"),
                shaderManager.getFragmentContext(SHADER_PATH + "receiver"),
                "Receiver shadow");
            lightSpaceCasterShader = compileShader(
                shaderManager.getVertexContext(SHADER_PATH + "light_space_caster"),
                shaderManager.getFragmentContext(SHADER_PATH + "light_space_caster"),
                "Light-space caster");
            lightSpaceGroundShader = compileShader(
                shaderManager.getVertexContext(SHADER_PATH + "screen"),
                shaderManager.getFragmentContext(SHADER_PATH + "light_space_ground"),
                "Light-space ground");
            sunCompositeShader = compileShader(
                shaderManager.getVertexContext(SHADER_PATH + "screen"),
                shaderManager.getFragmentContext(SHADER_PATH + "sun_composite"),
                "Sun composite");
            pointCompositeShader = compileShader(
                shaderManager.getVertexContext(SHADER_PATH + "screen_region"),
                shaderManager.getFragmentContext(SHADER_PATH + "point_composite"),
                "Point composite");
            depthDownsampleShader = compileShader(
                shaderManager.getVertexContext(SHADER_PATH + "screen"),
                shaderManager.getFragmentContext(SHADER_PATH + "depth_downsample"),
                "Shadow depth downsample");
            depthExpandShader = compileShader(
                shaderManager.getVertexContext(SHADER_PATH + "screen_region"),
                shaderManager.getFragmentContext(SHADER_PATH + "depth_expand"),
                "Shadow depth expansion");
            pointLights = new ShadowPointLights(world, worldScale, pointRayHandler);
            compositePass = new ShadowCompositePass(pixelPerfectRenderSystem, config, screenQuad,
                sunCompositeShader, pointCompositeShader);
            validateRenderOrder();
            Gdx.app.log(TAG, "Top-down shadow system initialized");
        } catch (RuntimeException | Error failure) {
            try { dispose(); } catch (RuntimeException cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    /** 检查阴影合成是否位于世界渲染之后。 */
    private void validateRenderOrder() {
        int shadowIndex = -1;
        int renderIndex = -1;
        for (int i = 0; i < world.getSystems().size(); i++) {
            BaseSystem system = world.getSystems().get(i);
            if (system == this) {
                shadowIndex = i;
            } else if (system instanceof RenderBatchingSystem) {
                renderIndex = i;
            }
        }
        if (renderIndex >= 0 && shadowIndex >= 0 && shadowIndex < renderIndex) {
            Gdx.app.error(TAG,
                "TopDownShadowSystem must be registered with LOWEST priority "
                    + "after the world render systems");
        }
    }

    /** 只合成观察图阴影与灯光，保留本图屏外投影者的影响。 */
    @Override
    protected void processSystem() {
        shadowTime = (shadowTime + Math.min(world.getDelta(), 1f / 15f)) % 1000f;
        int width = Math.max(1, Math.round(pixelPerfectRenderSystem.getRenderWidth() * config.getResolutionScale()));
        int height = ShadowView.pairedHeight(Math.round(pixelPerfectRenderSystem.getRenderHeight() * config.getResolutionScale()));
        pointLights.synchronize(b2dSystem.box2DWorld, cameraSystem.camera, width, height);
        boolean hasPointLights = pointLights.hasViewedLights();
        boolean sunEnabled = config.isSunEnabled(tiledMapSystem.getCurrent());
        if ((!sunEnabled && !hasPointLights)
            || (shadowSubscription.getEntities().isEmpty() && !hasPointLights)) {
            return;
        }

        resizeBuffersIfNeeded(width, height);
        int previousActiveTexture = shadowView.captureTextureBindings();
        try {
            shadowView.beginCamera(cameraSystem.camera, bufferWidth, bufferHeight);
            RenderGeometry.viewBounds(cameraSystem.camera, receiverView);
            if (sunEnabled) updateSunLightSpace();
            sortShadowEntities(sunEnabled);
            collectVisibleReceivers(sunEnabled);
            int heightWidth = ShadowView.heightMapSize(bufferWidth, receiverView.width,
                receiverView.x - heightMapBounds.x,
                heightMapBounds.x + heightMapBounds.width - (receiverView.x + receiverView.width), maxTextureSize);
            int heightHeight = ShadowView.heightMapSize(bufferHeight, receiverView.height,
                receiverView.y - heightMapBounds.y,
                heightMapBounds.y + heightMapBounds.height - (receiverView.y + receiverView.height), maxTextureSize);
            heightMap = buffers.fitHeightMap(heightWidth, heightHeight);
            renderEntityMask();
            heightMapExcludedEntity = -2;

            if (hasPointLights) compositePass.captureSceneColor();
            if (sunEnabled) {
                renderSunShadowMap();
                renderShadowMasks(sunLight, -1, -1);
                compositePass.sun(buffers, shadowView);
            }
        } finally {
            try { shadowView.endCamera(cameraSystem.camera); }
            finally { shadowView.restoreTextureBindings(previousActiveTexture); }
        }
    }

    /** 在环境光合成完成后绘制点光源，避免环境光再次压暗灯光。 */
    void renderPointLightsAfterAmbient() {
        if (!pointLights.hasViewedLights()) {
            return;
        }
        float ambientScale = lightSystem.pointLightAmbientScale();
        if (ambientScale <= 0f) return;

        int previousActiveTexture = shadowView.captureTextureBindings();
        try {
            shadowView.beginCamera(cameraSystem.camera, bufferWidth, bufferHeight);
            resizePointBuffersIfNeeded();
            pointLights.render(cameraSystem.camera, (component, ownerId) -> {
                shadowView.setPointBounds(cameraSystem.camera.combined,
                    component.light.getX(), component.light.getY(), component.light.getShadowRange());
                int excludedCaster = component.castOwnShadow ? -1 : ownerId;
                renderShadowMasks(component.light, ownerId, excludedCaster);
                compositePass.point(buffers, shadowView, pointRayHandler.getLightMapTexture(), ambientScale);
            });
        } finally {
            try { shadowView.endCamera(cameraSystem.camera); }
            finally { shadowView.restoreTextureBindings(previousActiveTexture); }
        }
    }

    /** 按脚点分桶，只排序可能影响相机或可见灯光的实体；跨桶移动不依赖位置事件。 */
    private void sortShadowEntities(boolean sunEnabled) {
        shadowCells.clear();
        IntBag entities = shadowSubscription.getEntities();
        int count = 0;
        maxCasterHeight = 0;
        for (int i = 0; i < entities.size(); i++) {
            int id = entities.get(i);
            if (!MapVisibility.inViewedMap(world, id) || !isRenderable(mRender.get(id))) continue;
            float foot = getFootY(id);
            if (!mayAffectView(id, foot, sunEnabled)) continue;
            if (count == shadowOrderSlots.size) shadowOrderSlots.add(new ShadowOrder());
            ShadowOrder entry = shadowOrderSlots.get(count);
            entry.entityId = id;
            entry.footY = foot;
            entry.ordinal = count++;
            if (pointLights.hasViewedLights()) maxCasterHeight = Math.max(maxCasterHeight, getMaximumHeight(id));
        }
        // 槽位始终对应订阅序号，运动但未改变相对顺序时也无需重新排序。
        if (shadowOrder.size != count) {
            shadowOrder.clear();
            for (int i = 0; i < count; i++) shadowOrder.add(shadowOrderSlots.get(i));
        }
        for (int i = 1; i < count; i++) {
            if (shadowOrder.get(i - 1).compareTo(shadowOrder.get(i)) > 0) {
                shadowOrder.sort();
                break;
            }
        }
        sortedShadowEntities.clear();
        for (int i = 0; i < count; i++) sortedShadowEntities.add(shadowOrder.get(i).entityId);
    }

    /** 只对确定能被桶包围的常规精灵粗筛；旋转、切片、大尺寸等走原精确路径。 */
    private boolean mayAffectView(int id, float foot, boolean sunEnabled) {
        Render r = mRender.get(id);
        if (r.rotation != 0 || r.textureSheets != null && !r.textureSheets.isEmpty()) return true;
        float size = CELL_PIXELS * worldScale, margin = size * .5f;
        float width = r.keyframe.getRegionWidth() * r.scaleWidth * worldScale;
        float height = r.keyframe.getRegionHeight() * r.scaleHeight * worldScale;
        float left = (mPos.get(id).x + r.offsetX) * worldScale;
        float bottom = (mPos.get(id).y + r.offsetY + getSoarHeight(id)) * worldScale;
        float dx = r.originX * (1 - worldScale * r.scaleWidth);
        float dy = r.originY * (1 - worldScale * r.scaleHeight);
        float x = left + width * .5f;
        if (Math.abs(dx) + Math.abs(width) * .5f > margin
            || Math.abs(bottom - foot + dy) > margin || Math.abs(bottom - foot + dy + height) > margin
            || bottom + Math.abs(height) - foot > margin || getShadowDepth(id, r.keyframe) > size)
            return true;
        int col = MathUtils.floor(x / size), row = MathUtils.floor(foot / size);
        long key = ((long) col << 32) | (row & 0xffffffffL);
        Boolean known = shadowCells.get(key);
        if (known != null) return known;
        float cx = (col + .5f) * size, cy = (row + .5f) * size;
        entityBounds.set(cx - size, cy - size, 2 * size, 2 * size);
        // 光轴计算中的高度相对于脚点；桶内地面纵深为脚点范围加上物体厚度。
        boolean visible = receiverView.overlaps(entityBounds)
            || (sunEnabled && overlapsLightAxis(lightAxisU, lightUvMinX, lightUvSizeX, cy, 2 * size)
                && overlapsLightAxis(lightAxisV, lightUvMinY, lightUvSizeY, cy, 2 * size))
            || pointLights.affectsCell(cx, cy, size);
        shadowCells.put(key, visible);
        return visible;
    }

    /** 脚点按降序排列，跳过点光半径加最高投影高度仍无法触达的区域。 */
    private int firstCaster(float upper) {
        int low = 0, high = shadowOrder.size;
        while (low < high) {
            int middle = (low + high) >>> 1;
            if (shadowOrder.get(middle).footY > upper) low = middle + 1;
            else high = middle;
        }
        return low;
    }

    /** 收集屏幕接收者，并为太阳的高度射线保留接收者在屏外的完整轮廓。 */
    private void collectVisibleReceivers(boolean sunEnabled) {
        visibleReceivers.clear();
        heightMapBounds.set(receiverView);
        float worldPerTexelY = receiverView.height / bufferHeight;
        for (int i = 0; i < sortedShadowEntities.size; i++) {
            int id = sortedShadowEntities.get(i);
            Render render = mRender.get(id);
            Pos pos = mPos.get(id);
            float height = getSoarHeight(id);
            boolean visible = false;
            if (render.textureSheets == null || render.textureSheets.isEmpty()) {
                RenderGeometry.bounds(render, pos, render.keyframe, height, worldScale, entityBounds);
                visible = receiverView.overlaps(entityBounds);
            } else {
                boolean firstSheet = true;
                for (int sheet = 0; sheet < render.textureSheets.size; sheet++) {
                    TextureRegion region = render.textureSheets.get(sheet);
                    if (region == null) continue;
                    RenderGeometry.bounds(render, pos, region, height + sheet * render.sheetOffset, worldScale, receiverBounds);
                    visible |= receiverView.overlaps(receiverBounds);
                    if (firstSheet) entityBounds.set(receiverBounds);
                    else entityBounds.merge(receiverBounds);
                    firstSheet = false;
                }
            }
            if (!visible) continue;
            visibleReceivers.add(id);
            if (sunEnabled) {
                // 纵深扩展最多读两侧各16个半分辨率纹素，额外保留线性采样边缘。
                float padding = Math.min(getMaximumShadowDepth(id) * 0.5f, 32f * worldPerTexelY)
                    + 2f * worldPerTexelY;
                entityBounds.y -= padding;
                entityBounds.height += 2f * padding;
                heightMapBounds.merge(entityBounds);
            }
        }
    }

    /** 复用排序槽位，脚点每帧只计算一次，同脚点沿用原订阅顺序。 */
    private static final class ShadowOrder implements Comparable<ShadowOrder> {
        int entityId, ordinal;
        float footY;
        /** 按脚点降序排列，高度相同则稳定保留输入顺序。 */
        @Override public int compareTo(ShadowOrder other) {
            int comparison = other.footY == footY ? 0 : Float.compare(other.footY, footY);
            return comparison == 0 ? Integer.compare(ordinal, other.ordinal) : comparison;
        }
    }

    private void renderEntityMask() {
        buffers.entityMask.begin();
        clearBuffer();
        Gdx.gl.glEnable(GL20.GL_BLEND);
        Gdx.gl.glBlendEquation(GL_MAX_BLEND_EQUATION);
        Gdx.gl.glBlendFunc(GL20.GL_ONE, GL20.GL_ONE);
        spriteBatch.setProjectionMatrix(cameraSystem.camera.combined);
        spriteBatch.setShader(entityMaskShader);
        spriteBatch.begin();
        entityMaskShader.setUniformi("u_texture", 0);
        for (int i = 0; i < visibleReceivers.size; i++) {
            drawEntity(visibleReceivers.get(i));
        }
        spriteBatch.end();
        spriteBatch.setShader(null);
        Gdx.gl.glBlendEquation(GL20.GL_FUNC_ADD);
        Gdx.gl.glDisable(GL20.GL_BLEND);
        buffers.entityMask.end();
    }

    /** 公用高度图覆盖全图。排除单个灯具时，扩展结果只需覆盖本灯的接收射线。 */
    private void renderHeightMap(int excludedEntity, TopDownShadowLight light) {
        heightMap.source.begin();
        clearBuffer();
        spriteBatch.setProjectionMatrix(shadowView.heightMapProjection(cameraSystem.camera.combined,
            heightMap.source.getWidth(), heightMap.source.getHeight()));
        spriteBatch.setShader(heightMapShader);
        spriteBatch.disableBlending();
        spriteBatch.begin();
        heightMapShader.setUniformi("u_texture", 0);
        heightMapShader.setUniformf("u_heightRange", config.getHeightRange());
        float maximumDepth = 0f;
        for (int i = 0; i < visibleReceivers.size; i++) {
            int entityId = visibleReceivers.get(i);
            if (entityId == excludedEntity) continue;
            float depth = getMaximumShadowDepth(entityId);
            maximumDepth = Math.max(maximumDepth, depth);
            heightMapShader.setUniformf("u_footY", getFootY(entityId));
            heightMapShader.setUniformf("u_shadowDepth", depth);
            drawEntity(entityId);
            spriteBatch.flush();
        }
        spriteBatch.end();
        spriteBatch.enableBlending();
        spriteBatch.setShader(null);
        heightMap.source.end();
        float sourceTexelY = cameraSystem.camera.viewportHeight * cameraSystem.camera.zoom / bufferHeight;
        Rectangle drawBounds = excludedEntity < 0 ? null : shadowView.pointHeightBounds(
            heightMap.source.getWidth(), heightMap.source.getHeight(), heightMap.expanded.getHeight(),
            maximumDepth * 0.5f, light.getShadowHeight());
        expandDepth(heightMap.source, heightMap.downsample, heightMap.expanded,
            sourceTexelY * heightMap.source.getHeight(), maximumDepth, drawBounds);
        heightMapExcludedEntity = excludedEntity;
    }

    /** 从太阳视角渲染带深度和实体ID的立体剪影。 */
    private void renderSunShadowMap() {
        buffers.sunShadowMap.begin();
        Gdx.gl.glClearColor(0f, 0f, 0f, 0f);
        Gdx.gl.glClearDepthf(1f);
        Gdx.gl.glClear(GL20.GL_COLOR_BUFFER_BIT | GL20.GL_DEPTH_BUFFER_BIT);
        Gdx.gl.glDisable(GL20.GL_BLEND);
        Gdx.gl.glEnable(GL20.GL_DEPTH_TEST);
        Gdx.gl.glDepthFunc(GL20.GL_LESS);
        Gdx.gl.glDepthMask(true);
        lightSpaceCasterShader.bind();
        lightSpaceCasterShader.setUniformi("u_texture", 0);
        setLightSpaceUniforms(lightSpaceCasterShader);
        boolean culling = Gdx.gl.glIsEnabled(GL20.GL_CULL_FACE);
        Gdx.gl.glDisable(GL20.GL_CULL_FACE);
        try {
            for (int i = 0; i < sortedShadowEntities.size; i++) {
                renderVolumeEntity(sortedShadowEntities.get(i));
            }
        } finally {
            if (culling) Gdx.gl.glEnable(GL20.GL_CULL_FACE);
            Gdx.gl.glDisable(GL20.GL_DEPTH_TEST);
            buffers.sunShadowMap.end();
        }
    }

    /**
     * 建立太阳的正交坐标系。U/V用于阴影图坐标，Depth用于比较遮挡先后。
     */
    private void updateSunLightSpace() {
        sunLight.getShadowDirection(lightDirection).nor();
        float sine = MathUtils.sinDeg(sunLight.getElevationDegree());
        float cosine = MathUtils.cosDeg(sunLight.getElevationDegree());
        lightAxisU.set(-lightDirection.y, lightDirection.x, 0f).nor();
        lightAxisV.set(lightDirection.x * sine,
            lightDirection.y * sine, cosine).nor();
        lightAxisDepth.set(lightDirection.x * cosine,
            lightDirection.y * cosine, -sine).nor();

        float halfWidth = cameraSystem.camera.viewportWidth
            * cameraSystem.camera.zoom * 0.5f;
        float halfHeight = cameraSystem.camera.viewportHeight
            * cameraSystem.camera.zoom * 0.5f;
        float centerX = cameraSystem.camera.position.x;
        float centerY = cameraSystem.camera.position.y;
        float halfHeightRange = config.getHeightRange() * 0.5f;
        // 直接从视域尺寸计算光空间范围，避免相机移动时浮点相减改变纹素大小。
        float centerU = centerX * lightAxisU.x + centerY * lightAxisU.y;
        float centerV = centerX * lightAxisV.x + centerY * lightAxisV.y
            + halfHeightRange * lightAxisV.z;
        float centerDepth = centerX * lightAxisDepth.x + centerY * lightAxisDepth.y
            + halfHeightRange * lightAxisDepth.z;
        float halfU = projectedHalfExtent(lightAxisU, halfWidth, halfHeight, halfHeightRange);
        float halfV = projectedHalfExtent(lightAxisV, halfWidth, halfHeight, halfHeightRange);
        float halfDepth = projectedHalfExtent(lightAxisDepth, halfWidth, halfHeight, halfHeightRange);
        float worldPerTexel = Math.max(
            cameraSystem.camera.viewportWidth * cameraSystem.camera.zoom
                / Math.max(1, bufferWidth),
            cameraSystem.camera.viewportHeight * cameraSystem.camera.zoom
                / Math.max(1, bufferHeight));
        float uvPadding = Math.max(2f, worldPerTexel * 2f);
        // 额外预留一个光空间纹素，向下吸附原点后仍覆盖原来的完整范围。
        float texelU = Math.max(1f, 2f * (halfU + uvPadding)) / Math.max(1, bufferWidth - 1);
        float texelV = Math.max(1f, 2f * (halfV + uvPadding)) / Math.max(1, bufferHeight - 1);
        lightUvSizeX = texelU * bufferWidth;
        lightUvSizeY = texelV * bufferHeight;
        float minimumU = centerU - halfU - uvPadding;
        float minimumV = centerV - halfV - uvPadding;
        lightUvMinX = bufferWidth > 1 ? (float) (Math.floor((double) minimumU / texelU) * texelU) : minimumU;
        lightUvMinY = bufferHeight > 1 ? (float) (Math.floor((double) minimumV / texelV) * texelV) : minimumV;
        float rayReach = config.getHeightRange() / Math.max(sine, 0.05f);
        float depthExtent = halfDepth + rayReach + uvPadding;
        lightDepthMin = centerDepth - depthExtent;
        lightDepthMax = centerDepth + depthExtent;
        lightDepthBias = Math.max(0.35f, worldPerTexel * 0.75f)
            / (lightDepthMax - lightDepthMin);
    }

    /** 视域长方体在指定光空间轴上的半范围，独立于相机位置。 */
    private float projectedHalfExtent(Vector3 axis, float halfWidth, float halfHeight, float halfHeightRange) {
        return Math.abs(axis.x) * halfWidth + Math.abs(axis.y) * halfHeight
            + Math.abs(axis.z) * halfHeightRange;
    }

    /** 用包围盒在光轴上的投影保守排除完全落在阴影图外的精灵。 */
    private boolean overlapsLightAxis(Vector3 axis, float min, float span, float foot, float depth) {
        float halfX = entityBounds.width * 0.5f, halfZ = entityBounds.height * 0.5f;
        float center = axis.x * (entityBounds.x + halfX) + axis.y * foot
            + axis.z * (entityBounds.y + halfZ - foot);
        float extent = projectedHalfExtent(axis, halfX, Math.abs(depth) * 0.5f, halfZ) + 1f;
        return center + extent >= min && center - extent <= min + span;
    }

    private void renderVolumeEntity(int entityId) {
        Render render = mRender.get(entityId);
        Pos pos = mPos.get(entityId);
        if (!isRenderable(render)) {
            return;
        }
        float soarHeight = getSoarHeight(entityId);
        if (render.textureSheets != null && !render.textureSheets.isEmpty()) {
            for (int i = 0; i < render.textureSheets.size; i++) {
                TextureRegion region = render.textureSheets.get(i);
                if (region != null) {
                    renderVolumeRegion(entityId, render, pos, region,
                        soarHeight + i * render.sheetOffset, getFootY(entityId));
                }
            }
            return;
        }
        renderVolumeRegion(entityId, render, pos, render.keyframe,
            soarHeight, getFootY(entityId));
    }

    /** 将闭合轮廓投影体写入原深度图，地面与对象受影共用同一遮挡结果。 */
    private void renderVolumeRegion(int entityId, Render render, Pos pos,
                                    TextureRegion region, float extraY,
                                    float footY) {
        float depth = getShadowDepth(entityId, region);
        RenderGeometry.bounds(render, pos, region, extraY, worldScale, entityBounds);
        // 与 light_space_caster.vert 使用同一个脚点及纵深，在光空间裁剪，完整保留屏外投影。
        if (!overlapsLightAxis(lightAxisU, lightUvMinX, lightUvSizeX, footY, depth)
            || !overlapsLightAxis(lightAxisV, lightUvMinY, lightUvSizeY, footY, depth)) return;
        ShadowVolumeGeometry geometry = opaqueRegions.getVolume(region);
        if (geometry != null && geometry.vertexCount() == 0) return;
        float drawX = worldScale * (pos.x + render.offsetX);
        float drawY = worldScale * (pos.y + render.offsetY + extraY);
        lightSpaceCasterShader.setUniformf("u_drawPosition", drawX, drawY);
        lightSpaceCasterShader.setUniformf(
            "u_origin", render.originX, render.originY);
        lightSpaceCasterShader.setUniformf(
            "u_size", region.getRegionWidth(), region.getRegionHeight());
        lightSpaceCasterShader.setUniformf("u_scale",
            worldScale * render.scaleWidth, worldScale * render.scaleHeight);
        lightSpaceCasterShader.setUniformf("u_rotation", render.rotation);
        lightSpaceCasterShader.setUniformf("u_footY", footY);
        lightSpaceCasterShader.setUniformf("u_spriteFlip",
            render.flipX ? 1f : 0f, render.flipY ? 1f : 0f);
        lightSpaceCasterShader.setUniformf("u_uvBottomLeft", region.getU(), region.getV2());
        lightSpaceCasterShader.setUniformf("u_uvTopRight", region.getU2(), region.getV());
        setEntityIdUniform(lightSpaceCasterShader, entityId);
        lightSpaceCasterShader.setUniformf("u_shadowDepth", depth);
        region.getTexture().bind(0);
        Mesh mesh;
        if (geometry == null) {
            // 压缩或特殊纹理无法提取轮廓时沿用原切片路径，不制造实心矩形阴影。
            float worldPerTexel = cameraSystem.camera.viewportHeight
                * cameraSystem.camera.zoom / Math.max(1, bufferHeight);
            int layers = MathUtils.clamp(
                MathUtils.ceil(depth / Math.max(worldPerTexel, 0.0001f)) + 1, 2, MAX_VOLUME_LAYERS);
            if (volumeSliceMeshes[layers] == null)
                volumeSliceMeshes[layers] = own(createVolumeSliceMesh(layers));
            mesh = volumeSliceMeshes[layers];
        } else {
            mesh = volumeMeshes.get(geometry);
            if (mesh == null) {
                mesh = own(new Mesh(true, geometry.vertexCount(), 0,
                    new VertexAttribute(VertexAttributes.Usage.Position, 3, "a_position"),
                    new VertexAttribute(VertexAttributes.Usage.TextureCoordinates, 2, "a_texCoord")));
                mesh.setVertices(geometry.vertices());
                volumeMeshes.put(geometry, mesh);
            }
        }
        mesh.render(lightSpaceCasterShader, GL20.GL_TRIANGLES);
    }

    private void setLightSpaceUniforms(ShaderProgram shader) {
        shader.setUniformf("u_lightAxisU", lightAxisU);
        shader.setUniformf("u_lightAxisV", lightAxisV);
        shader.setUniformf("u_lightAxisDepth", lightAxisDepth);
        shader.setUniformf("u_lightUvMin", lightUvMinX, lightUvMinY);
        shader.setUniformf("u_lightUvSize", lightUvSizeX, lightUvSizeY);
        shader.setUniformf(
            "u_lightDepthRange", lightDepthMin, lightDepthMax);
        if (shader.hasUniform("u_depthBias")) {
            shader.setUniformf("u_depthBias", lightDepthBias);
        }
    }

    /** 两个8位通道共同保存实体ID，零值保留给空像素。 */
    private void setEntityIdUniform(ShaderProgram shader, int entityId) {
        int encoded = (entityId + 1) & 0xffff;
        if (encoded == 0) {
            encoded = 1;
        }
        shader.setUniformf("u_entityId",
            (encoded & 0xff) / 255f,
            ((encoded >>> 8) & 0xff) / 255f);
    }

    /** 本灯独立选择投影者；无须排除可见实体时复用完整高度图。 */
    private void renderShadowMasks(TopDownShadowLight light, int ownerId, int excludedCaster) {
        int heightExclusion = visibleReceivers.contains(excludedCaster) ? excludedCaster : -1;
        if (heightExclusion != heightMapExcludedEntity) renderHeightMap(heightExclusion, light);
        renderGroundShadowMask(light, excludedCaster);
        renderReceiverShadowMask(light, ownerId);
    }

    /** 生成当前光源的地面阴影，点光根据组件排除所属投影者。 */
    private void renderGroundShadowMask(TopDownShadowLight light, int excludedCaster) {
        if (light.isDirectional()) {
            renderSunGroundShadowMask();
            return;
        }
        buffers.groundShadowSource.begin();
        clearBuffer();
        Gdx.gl.glEnable(GL20.GL_BLEND);
        Gdx.gl.glBlendEquation(GL_MAX_BLEND_EQUATION);
        Gdx.gl.glBlendFunc(GL20.GL_ONE, GL20.GL_ONE);
        projectedShadowShader.bind();
        projectedShadowShader.setUniformi("u_texture", 0);
        projectedShadowShader.setUniformMatrix(
            "u_projTrans", cameraSystem.camera.combined);
        projectedShadowShader.setUniformf(
            "u_heightRange", config.getHeightRange());
        setLightUniforms(projectedShadowShader, light);
        float maximumDepth = renderProjectedCasters(light, excludedCaster);
        Gdx.gl.glBlendEquation(GL20.GL_FUNC_ADD);
        Gdx.gl.glDisable(GL20.GL_BLEND);
        buffers.groundShadowSource.end();
        expandDepth(buffers.groundShadowSource, buffers.groundDownsampleBuffer, buffers.groundShadowMask,
            cameraSystem.camera.viewportHeight * cameraSystem.camera.zoom, maximumDepth, shadowView.pointDrawBounds());
    }

    private void renderSunGroundShadowMask() {
        buffers.groundShadowMask.begin();
        clearBuffer();
        Gdx.gl.glDisable(GL20.GL_BLEND);
        buffers.sunShadowMap.getColorBufferTexture().bind(0);
        lightSpaceGroundShader.bind();
        lightSpaceGroundShader.setUniformi("u_shadowMap", 0);
        lightSpaceGroundShader.setUniformMatrix(
            "u_invProjTrans", cameraSystem.camera.invProjectionView);
        setLightSpaceUniforms(lightSpaceGroundShader);
        screenQuad.render(lightSpaceGroundShader, GL20.GL_TRIANGLE_FAN);
        buffers.groundShadowMask.end();
    }

    /** 绘制能影响当前点光的投影者，返回纵深扩展所需的最大深度。 */
    private float renderProjectedCasters(TopDownShadowLight light, int excludedCaster) {
        float maximumDepth = 0f;
        light.getShadowPosition(lightPosition);
        float radius = light.getShadowRange() + maxCasterHeight + 0.01f;
        float lower = lightPosition.y - radius;
        for (int i = firstCaster(lightPosition.y + radius); i < sortedShadowEntities.size; i++) {
            if (shadowOrder.get(i).footY < lower) break;
            int entityId = sortedShadowEntities.get(i);
            if (entityId == excludedCaster || !isCasterInRange(entityId, light)) {
                continue;
            }
            renderProjectedEntity(entityId);
            maximumDepth = Math.max(maximumDepth, getMaximumShadowDepth(entityId));
        }
        return maximumDepth;
    }

    /** 绘制光源对实体的遮罩，点光接收面使用与高度图一致的精灵纵深。 */
    private void renderReceiverShadowMask(TopDownShadowLight light, int ownerId) {
        boolean directional = light.isDirectional();
        buffers.receiverShadowMask.begin();
        clearBuffer();
        Gdx.gl.glEnable(GL20.GL_BLEND);
        if (directional) {
            Gdx.gl.glBlendEquation(GL_MAX_BLEND_EQUATION);
            Gdx.gl.glBlendFunc(GL20.GL_ONE, GL20.GL_ONE);
        } else {
            // 点光按接收者绘制顺序覆盖阴影，发光体的零阴影也能覆盖背后的轮廓。
            Gdx.gl.glBlendEquation(GL20.GL_FUNC_ADD);
            spriteBatch.setBlendFunction(GL20.GL_ONE, GL20.GL_ONE_MINUS_SRC_ALPHA);
        }
        spriteBatch.setProjectionMatrix(cameraSystem.camera.combined);
        spriteBatch.setShader(receiverShader);
        spriteBatch.begin();
        receiverShader.setUniformi("u_texture", 0);
        receiverShader.setUniformi("u_heightMap", 1);
        receiverShader.setUniformi("u_sunShadowMap", 2);
        receiverShader.setUniformMatrix(
            "u_projTrans", cameraSystem.camera.combined);
        receiverShader.setUniformMatrix("u_heightMapProjTrans",
            shadowView.heightMapProjection(cameraSystem.camera.combined,
                heightMap.source.getWidth(), heightMap.source.getHeight()));
        receiverShader.setUniformf("u_heightRange", config.getHeightRange());
        receiverShader.setUniformf("u_time", shadowTime);
        setLightUniforms(receiverShader, light);
        setLightSpaceUniforms(receiverShader);
        heightMap.expanded.getColorBufferTexture().bind(1);
        buffers.sunShadowMap.getColorBufferTexture().bind(2);
        Gdx.gl.glActiveTexture(GL20.GL_TEXTURE0);
        for (int i = 0; i < visibleReceivers.size; i++) {
            int entityId = visibleReceivers.get(i);
            receiverShader.setUniformf("u_footY", getFootY(entityId));
            receiverShader.setUniformf("u_receiverHalfDepth",
                directional ? 0f : getMaximumShadowDepth(entityId) * 0.5f);
            setEntityIdUniform(receiverShader, entityId);
            receiverShader.setUniformf("u_ownLight", entityId == ownerId ? 1f : 0f);
            drawEntity(entityId);
            spriteBatch.flush();
        }
        spriteBatch.end();
        spriteBatch.setBlendFunction(GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA);
        spriteBatch.setShader(null);
        Gdx.gl.glActiveTexture(GL20.GL_TEXTURE0);
        Gdx.gl.glBlendEquation(GL20.GL_FUNC_ADD);
        Gdx.gl.glDisable(GL20.GL_BLEND);
        buffers.receiverShadowMask.end();
    }

    private void setLightUniforms(ShaderProgram shader,
                                  TopDownShadowLight light) {
        shader.setUniformf("u_pointMode", light.isDirectional() ? 0f : 1f);
        shader.setUniformf(
            "u_shadowDirection", light.getShadowDirection(lightDirection));
        if (shader.hasUniform("u_sunShadowLengthScale")) {
            shader.setUniformf("u_sunShadowLengthScale",
                light.getShadowLengthScale());
        }
        light.getShadowPosition(lightPosition);
        shader.setUniformf("u_lightPosition", lightPosition);
        shader.setUniformf("u_lightHeight", light.getShadowHeight());
        if (shader.hasUniform("u_lightRange")) {
            shader.setUniformf("u_lightRange", light.getShadowRange());
        }
    }

    private void renderProjectedEntity(int entityId) {
        Render render = mRender.get(entityId);
        Pos pos = mPos.get(entityId);
        if (!isRenderable(render)) {
            return;
        }
        float soarHeight = getSoarHeight(entityId);
        if (render.textureSheets != null && !render.textureSheets.isEmpty()) {
            for (int i = 0; i < render.textureSheets.size; i++) {
                TextureRegion region = render.textureSheets.get(i);
                if (region != null) {
                    renderProjectedRegion(entityId, render, pos, region,
                        soarHeight + i * render.sheetOffset, getFootY(entityId));
                }
            }
            return;
        }
        renderProjectedRegion(
            entityId, render, pos, render.keyframe, soarHeight, getFootY(entityId));
    }

    private void renderProjectedRegion(int entityId, Render render, Pos pos,
                                       TextureRegion region, float extraY,
                                       float footY) {
        projectedShadowShader.bind();
        Texture texture = region.getTexture();
        float drawX = worldScale * (pos.x + render.offsetX);
        float drawY = worldScale * (pos.y + render.offsetY + extraY);
        float scaleX = worldScale * render.scaleWidth;
        float scaleY = worldScale * render.scaleHeight;
        projectedShadowShader.setUniformf("u_drawPosition", drawX, drawY);
        projectedShadowShader.setUniformf(
            "u_origin", render.originX, render.originY);
        projectedShadowShader.setUniformf(
            "u_size", region.getRegionWidth(), region.getRegionHeight());
        projectedShadowShader.setUniformf("u_scale", scaleX, scaleY);
        projectedShadowShader.setUniformf("u_rotation", render.rotation);
        projectedShadowShader.setUniformf("u_footY", footY);
        projectedShadowShader.setUniformf(
            "u_shadowDepth", getShadowDepth(entityId, region));
        setTextureCoordinates(projectedShadowShader, render, region);
        texture.bind(0);
        projectedShadowMesh.render(
            projectedShadowShader, GL20.GL_TRIANGLE_STRIP);
    }

    private void setTextureCoordinates(ShaderProgram shader, Render render,
                                       TextureRegion region) {
        Texture texture = region.getTexture();
        float inverseWidth = 1f / texture.getWidth();
        float inverseHeight = 1f / texture.getHeight();
        float left = region.getRegionX() * inverseWidth;
        float right = (region.getRegionX() + region.getRegionWidth()) * inverseWidth;
        float bottom = (region.getRegionY() + region.getRegionHeight())
            * inverseHeight;
        float top = region.getRegionY() * inverseHeight;
        if (render.flipX) {
            float swap = left;
            left = right;
            right = swap;
        }
        if (render.flipY) {
            float swap = bottom;
            bottom = top;
            top = swap;
        }
        shader.setUniformf("u_uvBottomLeft", left, bottom);
        shader.setUniformf("u_uvTopRight", right, top);
    }

    private boolean isCasterInRange(int entityId, TopDownShadowLight light) {
        Render render = mRender.get(entityId);
        if (!isRenderable(render)) {
            return false;
        }
        if (light.isDirectional()) {
            return true;
        }
        light.getShadowPosition(lightPosition);
        Pos pos = mPos.get(entityId);
        float centerX = worldScale * (pos.x + render.offsetX)
            + render.keyframe.getRegionWidth() * worldScale
            * render.scaleWidth * 0.5f;
        return lightPosition.dst(centerX, getFootY(entityId))
            <= light.getShadowRange() + getMaximumHeight(entityId);
    }

    private float getMaximumHeight(int entityId) {
        Render render = mRender.get(entityId);
        float drawBottom = worldScale
            * (mPos.get(entityId).y + render.offsetY + getSoarHeight(entityId));
        float drawHeight = render.keyframe.getRegionHeight()
            * Math.abs(worldScale * render.scaleHeight);
        return Math.max(0f, drawBottom + drawHeight - getFootY(entityId));
    }

    private float getMaximumShadowDepth(int entityId) {
        Render render = mRender.get(entityId);
        if (!isRenderable(render)) {
            return 0f;
        }
        TopDownShadow shadow = mTopDownShadow.get(entityId);
        if (shadow.depth > 0f) {
            return shadow.depth * worldScale;
        }

        float maximumWidth = render.keyframe.getRegionWidth();
        if (render.textureSheets != null) {
            for (int i = 0; i < render.textureSheets.size; i++) {
                TextureRegion region = render.textureSheets.get(i);
                if (region != null) {
                    maximumWidth = Math.max(maximumWidth, region.getRegionWidth());
                }
            }
        }
        return maximumWidth * Math.abs(worldScale * render.scaleWidth) / 5f;
    }

    private float getShadowDepth(int entityId, TextureRegion region) {
        TopDownShadow shadow = mTopDownShadow.get(entityId);
        if (shadow.depth > 0f) {
            return shadow.depth * worldScale;
        }
        return region.getRegionWidth()
            * Math.abs(worldScale * mRender.get(entityId).scaleWidth) / 5f;
    }

    /** 保留原纹素网格，只扩展会被读取的区域和有可能覆盖目标的采样行。 */
    private void expandDepth(FrameBuffer source, FrameBuffer downsample, FrameBuffer target,
                             float worldHeight, float maximumDepth, Rectangle drawBounds) {
        downsampleDepth(source, downsample);
        target.begin();
        clearBuffer();
        Gdx.gl.glDisable(GL20.GL_BLEND);
        downsample.getColorBufferTexture().bind(0);
        depthExpandShader.bind();
        depthExpandShader.setUniformi("u_source", 0);
        float heightRange = config.getHeightRange();
        float worldPerTexelY = worldHeight / target.getHeight();
        depthExpandShader.setUniformf("u_heightRange", heightRange);
        depthExpandShader.setUniformf("u_texelY", 1f / target.getHeight());
        depthExpandShader.setUniformf("u_worldPerTexelY", worldPerTexelY);
        depthExpandShader.setUniformi("u_sampleRadius", depthSampleRadius(maximumDepth, heightRange, worldPerTexelY));
        ShadowView.applyDrawBounds(depthExpandShader, drawBounds);
        screenQuad.render(depthExpandShader, GL20.GL_TRIANGLE_FAN);
        target.end();
    }

    /** RGBA8 的深度可能向上舍入，覆盖边界保留一个量化单位和原着色器的容差。 */
    static int depthSampleRadius(float maximumDepth, float heightRange, float worldPerTexelY) {
        float depth = Math.min(maximumDepth + heightRange / 255f, heightRange);
        float extent = (depth * 0.5f + 0.001f) / worldPerTexelY;
        return Float.isFinite(extent) ? Math.min(16, MathUtils.ceil(extent)) : 16;
    }

    /** 在调用方指定的同宽半高缓冲做纵向降采样。 */
    private void downsampleDepth(FrameBuffer source, FrameBuffer target) {
        target.begin();
        clearBuffer();
        Gdx.gl.glDisable(GL20.GL_BLEND);
        source.getColorBufferTexture().bind(0);
        depthDownsampleShader.bind();
        depthDownsampleShader.setUniformi("u_source", 0);
        depthDownsampleShader.setUniformf(
            "u_sourceTexelY", 1f / source.getHeight());
        screenQuad.render(depthDownsampleShader, GL20.GL_TRIANGLE_FAN);
        target.end();
    }

    private void drawEntity(int entityId) {
        Render render = mRender.get(entityId);
        if (!isRenderable(render)) {
            return;
        }
        Pos pos = mPos.get(entityId);
        float soarHeight = getSoarHeight(entityId);
        if (render.textureSheets != null && !render.textureSheets.isEmpty()) {
            for (int i = 0; i < render.textureSheets.size; i++) {
                TextureRegion region = render.textureSheets.get(i);
                if (region != null) {
                    drawRegion(render, pos, region,
                        soarHeight + i * render.sheetOffset);
                }
            }
            return;
        }
        drawRegion(render, pos, render.keyframe, soarHeight);
    }

    private void drawRegion(Render render, Pos pos, TextureRegion region,
                            float extraY) {
        spriteBatch.draw(region.getTexture(),
            worldScale * (pos.x + render.offsetX),
            worldScale * (pos.y + render.offsetY + extraY),
            render.originX, render.originY,
            region.getRegionWidth(), region.getRegionHeight(),
            worldScale * render.scaleWidth,
            worldScale * render.scaleHeight,
            render.rotation,
            region.getRegionX(), region.getRegionY(),
            region.getRegionWidth(), region.getRegionHeight(),
            render.flipX, render.flipY);
    }

    private boolean isRenderable(Render render) {
        return render != null && render.visible && render.keyframe != null
            && render.keyframe.getTexture() != null;
    }

    /** 在共用地面脚点上叠加腾空高度，太阳和俯视点光的投影、受影及高度图均忽略排序修正。 */
    private float getFootY(int entityId) {
        Pos pos = mPos.get(entityId);
        Render render = mRender.get(entityId);
        return worldScale * (mZIndex.get(entityId).footY(pos, render) + getSoarHeight(entityId));
    }

    private float getSoarHeight(int entityId) {
        return mSoarHeight.has(entityId) ? mSoarHeight.get(entityId).height : 0f;
    }

    /** 只有实际需要合成阴影或灯光时才分配；完整集合创建成功后再替换旧集合。 */
    private void resizeBuffersIfNeeded(int width, int height) {
        if (buffers != null && width == bufferWidth && height == bufferHeight) return;
        ShadowBuffers next = new ShadowBuffers(width, height), previous = buffers;
        buffers = next; bufferWidth = width; bufferHeight = height;
        heightMapExcludedEntity = -2;
        if (previous != null) previous.dispose();
    }

    /** 只在点光源真正绘制时调整第三方灯光缓冲，纯日光场景不重复分配它。 */
    private void resizePointBuffersIfNeeded() {
        if (pointBufferWidth == bufferWidth && pointBufferHeight == bufferHeight) return;
        pointRayHandler.resizeFBO(bufferWidth, bufferHeight);
        pointBufferWidth = bufferWidth; pointBufferHeight = bufferHeight;
    }

    /** 退出或初始化失败时释放当前集合，不修改共享渲染资源。 */
    private void disposeBuffers() {
        if (buffers != null) { buffers.dispose(); buffers = null; }
        heightMap = null;
        bufferWidth = bufferHeight = pointBufferWidth = pointBufferHeight = 0;
    }

    private void clearBuffer() {
        Gdx.gl.glClearColor(0f, 0f, 0f, 0f);
        Gdx.gl.glClear(GL20.GL_COLOR_BUFFER_BIT);
    }

    private Mesh createProjectedShadowMesh(int segments) {
        int vertexCount = (segments + 1) * 2;
        Mesh mesh = new Mesh(true, vertexCount, 0,
            new VertexAttribute(VertexAttributes.Usage.Position, 2, "a_position"),
            new VertexAttribute(
                VertexAttributes.Usage.TextureCoordinates, 2, "a_texCoord"));
        float[] vertices = new float[vertexCount * 4];
        int offset = 0;
        for (int i = 0; i <= segments; i++) {
            float vertical = i / (float) segments;
            vertices[offset++] = 0f;
            vertices[offset++] = vertical;
            vertices[offset++] = 0f;
            vertices[offset++] = vertical;
            vertices[offset++] = 1f;
            vertices[offset++] = vertical;
            vertices[offset++] = 1f;
            vertices[offset++] = vertical;
        }
        mesh.setVertices(vertices);
        return mesh;
    }

    private Mesh createVolumeSliceMesh(int layers) {
        int vertexCount = layers * 6;
        Mesh mesh = new Mesh(true, vertexCount, 0,
            new VertexAttribute(VertexAttributes.Usage.Position, 3, "a_position"),
            new VertexAttribute(
                VertexAttributes.Usage.TextureCoordinates, 2, "a_texCoord"));
        float[] vertices = new float[vertexCount * 5];
        int offset = 0;
        for (int layer = 0; layer < layers; layer++) {
            float depthRatio = layer / (float) (layers - 1);
            offset = setVolumeVertex(
                vertices, offset, 0f, 0f, depthRatio, 0f, 0f);
            offset = setVolumeVertex(
                vertices, offset, 1f, 0f, depthRatio, 1f, 0f);
            offset = setVolumeVertex(
                vertices, offset, 1f, 1f, depthRatio, 1f, 1f);
            offset = setVolumeVertex(
                vertices, offset, 0f, 0f, depthRatio, 0f, 0f);
            offset = setVolumeVertex(
                vertices, offset, 1f, 1f, depthRatio, 1f, 1f);
            offset = setVolumeVertex(
                vertices, offset, 0f, 1f, depthRatio, 0f, 1f);
        }
        mesh.setVertices(vertices);
        return mesh;
    }

    private int setVolumeVertex(float[] vertices, int offset,
                                float x, float y, float depth,
                                float u, float v) {
        vertices[offset++] = x;
        vertices[offset++] = y;
        vertices[offset++] = depth;
        vertices[offset++] = u;
        vertices[offset++] = v;
        return offset;
    }

    private ShaderProgram compileShader(String vertex, String fragment,
                                        String name) {
        if (vertex == null || fragment == null) {
            throw new IllegalStateException(name + " shader source is missing");
        }
        ShaderProgram shader = new ShaderProgram(vertex, fragment);
        if (!shader.isCompiled()) {
            Gdx.app.error(TAG, name + " shader compile failed: " + shader.getLog());
            shader.dispose();
            throw new IllegalStateException(name + " shader compile failed");
        }
        return own(shader);
    }

    public TopDownSunLight getSunLight() {
        return sunLight;
    }

    /** 登记系统独占的固定资源，释放顺序与创建顺序相反，FBO另随尺寸独立管理。 */
    private <T extends com.badlogic.gdx.utils.Disposable> T own(T resource) {
        renderResources.add(resource);
        return resource;
    }

    /** 退出与初始化异常共用释放入口，重复调用不再释放同一资源，不触碰共享纹理。 */
    @Override
    protected void dispose() {
        shadowOrder.clear();
        shadowOrderSlots.clear();
        volumeMeshes.clear();
        java.util.Arrays.fill(volumeSliceMeshes, null);
        opaqueRegions.clear();
        try { disposeBuffers(); }
        finally {
            try { if (compositePass != null) compositePass.dispose(); }
            finally { while (renderResources.notEmpty()) renderResources.pop().dispose(); }
        }
    }
}
