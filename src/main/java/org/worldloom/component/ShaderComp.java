package org.worldloom.component;

import com.artemis.Entity;
import com.artemis.World;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.glutils.ShaderProgram;
import com.badlogic.gdx.utils.Disposable;
import org.worldloom.component.parent.SerializeComponent;
import org.worldloom.manager.ReflectionManager;
import org.worldloom.shader.EntityShaderLibrary;
import org.worldloom.system.RenderFrameSystem;
import java.util.HashMap;
import java.util.Map;
import org.worldloom.serialize.SerializeParam;
import org.worldloom.serialize.data.EntityDatum;
import org.worldloom.shader.ShaderUniforms;

/** 兼容单程序配置，也可从共享目录选择当前实体的活动着色器。 */
public class ShaderComp extends SerializeComponent implements Disposable {
    /** 顶点着色器源码路径，不含.vert后缀。 */
    @SerializeParam
    public String vertexName;
    /** 片元着色器源码路径，不含.frag后缀。 */
    @SerializeParam
    public String fragmentName;
    /** 可选的ShaderUniforms子类简称；留空时只使用着色程序。 */
    @SerializeParam
    public String uniformSimpleName;

    /** 可选的命名程序集 JSON 资源路径。留空时沿用原有单着色器字段。 */
    @SerializeParam public String shaderSet;
    /** 程序集加载后的初始名称。留空或 NORMAL 表示普通绘制，切换状态不写入存档。 */
    @SerializeParam public String initialShader;

    public ShaderProgram shaderProgram;
    public ShaderUniforms shaderUniforms;
    private record Binding(ShaderProgram program, ShaderUniforms uniforms, float padding) { }
    private final Map<String, Binding> bindings = new HashMap<>();
    private ShaderProgram owned;
    private String current = "NORMAL";
    private float padding;

    /** 载入时准备全部选项，保留旧配置的独占所有权。单个可选程序失败不影响其他选项。 */
    @Override public void reload(World world, EntityDatum entityDatum) {
        dispose();
        super.reload(world, entityDatum);
        try {
            if (shaderSet == null || shaderSet.isBlank()) {
                owned = EntityShaderLibrary.compile(vertexName, fragmentName);
                bind(world, "DEFAULT", owned, uniformSimpleName, -1);
                changeShader("DEFAULT");
                return;
            }
            EntityShaderLibrary library = world.getSystem(RenderFrameSystem.class).entityShaders();
            for (var entry : library.variants(shaderSet).entrySet()) {
                var variant = entry.getValue();
                try {
                    bind(world, entry.getKey(), library.program(variant), variant.uniforms(), variant.padding());
                } catch (RuntimeException error) {
                    Gdx.app.error(getTag(), "Failed to load shader " + shaderSet + "/" + entry.getKey(), error);
                }
            }
            if (initialShader != null && !initialShader.isBlank() && !changeShader(initialShader))
                Gdx.app.error(getTag(), "Unknown initial shader: " + initialShader);
        } catch (RuntimeException error) {
            dispose();
            Gdx.app.error(getTag(), "Failed to initialize entity shader", error);
        }
    }

    /** 兼容 ShaderUniforms(Entity) 在构造期间从组件读取当前程序的约定。 */
    private void bind(World world, String name, ShaderProgram program, String callback, float margin) {
        shaderProgram = program;
        try {
            ShaderUniforms uniforms = null;
            if (callback != null && !callback.isBlank()) {
                ReflectionManager reflection = ReflectionManager.getInstance();
                var type = reflection.getSubTypesOfWithGame(ShaderUniforms.class).stream()
                    .filter(c -> c.getSimpleName().equals(callback)).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("Unknown ShaderUniforms: " + callback));
                uniforms = reflection.createObject(type, new Class[]{Entity.class}, new Entity[]{world.getEntity(entityId)});
                if (uniforms == null) throw new IllegalStateException("Could not create ShaderUniforms: " + callback);
            }
            bindings.put(name, new Binding(program, uniforms, margin));
        } finally {
            shaderProgram = null;
        }
    }

    /** 在绘制前调用；名称不存在时返回 false 并保留现有效果，不在切换时编译。 */
    public boolean changeShader(String name) {
        if (current.equals(name)) return true;
        if ("NORMAL".equals(name)) {
            resetShader();
            return true;
        }
        Binding binding = bindings.get(name);
        if (binding == null) return false;
        shaderProgram = binding.program;
        shaderUniforms = binding.uniforms;
        padding = binding.padding;
        current = name;
        return true;
    }

    /** 恢复普通批处理，保留已经准备好的选项。 */
    public void resetShader() {
        shaderProgram = null;
        shaderUniforms = null;
        current = "NORMAL";
        padding = 0;
    }

    /** 读取当前名称，普通绘制返回 NORMAL。 */
    public String currentShader() { return current; }

    /** 返回当前效果在世界源像素中的额外裁剪边距，负数表示顶点位移未知。 */
    public float cullPadding() { return padding; }

    /** 释放旧式独占程序并解除共享引用，不释放其它实体正在使用的程序。 */
    @Override public void dispose() {
        resetShader();
        bindings.clear();
        ShaderProgram previous = owned;
        owned = null;
        if (previous != null) previous.dispose();
    }
}
