package org.worldloom.shader;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.glutils.ShaderProgram;
import com.badlogic.gdx.utils.Disposable;
import org.worldloom.manager.JsonManager;
import org.worldloom.manager.ShaderManager;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/** 每个世界持有一份命名着色器目录。编译程序共享，运行时参数回调仍属于各自实体。 */
public final class EntityShaderLibrary implements Disposable {
    /** 配置中的程序引用，顶点和片元路径都省略后缀；负边距表示禁止几何裁剪。 */
    public record Variant(String vertex, String fragment, String uniforms, float padding) { }
    private record ProgramKey(String vertex, String fragment, String uniforms) { }
    private static final class Config {
        public Entry[] shaders;
    }
    private static final class Entry {
        public String name, vertex, fragment;
        public String uniforms = "";
        public float padding = -1;
    }

    private final Map<String, Map<String, Variant>> sets = new HashMap<>();
    private final Map<ProgramKey, ShaderProgram> programs = new HashMap<>();

    /** 按资源路径惰性读取，配置只在本世界第一次使用时解析。 */
    public Map<String, Variant> variants(String path) {
        return sets.computeIfAbsent(path, file -> parse(Gdx.files.internal(file).readString("UTF-8")));
    }

    /** 使用明确的配置类型，拒绝空路径、重复名称、保留名称及无效的裁剪边距。 */
    public static Map<String, Variant> parse(String text) {
        Config config = JsonManager.readConfig(Config.class, text);
        if (config.shaders == null || config.shaders.length == 0)
            throw new IllegalArgumentException("Empty entity shader set");
        Map<String, Variant> entries = new LinkedHashMap<>();
        for (Entry entry : config.shaders) {
            if (entry == null || entry.name == null || entry.name.isBlank() || "NORMAL".equals(entry.name)
                || entry.vertex == null || entry.vertex.isBlank() || entry.fragment == null || entry.fragment.isBlank()
                || entry.uniforms == null || !Float.isFinite(entry.padding) || (entry.padding < 0 && entry.padding != -1))
                throw new IllegalArgumentException("Invalid entity shader entry");
            if (entries.putIfAbsent(entry.name, new Variant(entry.vertex, entry.fragment, entry.uniforms, entry.padding)) != null)
                throw new IllegalArgumentException("Duplicate entity shader: " + entry.name);
        }
        return java.util.Collections.unmodifiableMap(entries);
    }

    /** 返回借用的程序；不同参数回调隔离，防止复用不兼容的参数状态。 */
    public ShaderProgram program(Variant variant) {
        ProgramKey key = new ProgramKey(variant.vertex, variant.fragment, variant.uniforms);
        return programs.computeIfAbsent(key, k -> compile(k.vertex, k.fragment));
    }

    /** 在 GL 线程编译一个程序，返回值由调用方释放，失败时立即清理。 */
    public static ShaderProgram compile(String vertex, String fragment) {
        ShaderManager manager = ShaderManager.getInstance();
        String vs = manager.getVertexContext(vertex);
        String fs = manager.getFragmentContext(fragment);
        if (vs == null || fs == null) throw new IllegalArgumentException("Missing shader: " + vertex + "/" + fragment);
        ShaderProgram program = new ShaderProgram(vs, fs);
        if (!program.isCompiled()) {
            String log = program.getLog();
            program.dispose();
            throw new IllegalStateException("Could not compile " + fragment + ": " + log);
        }
        return program;
    }

    /** 由世界渲染系统统一回收，切图和单个实体退出不影响其它使用者。 */
    @Override public void dispose() {
        for (ShaderProgram program : programs.values()) program.dispose();
        programs.clear();
        sets.clear();
    }
}
