package org.worldloom.internal;

import net.mostlyoriginal.plugin.profiler.ProfilerInvocationStrategy;
import com.artemis.World;
import com.artemis.WorldConfigurationBuilder;

/** 构造期间持有可回收的世界，运行时沿用性能插件原有采样与调度。 */
public final class WorldConstruction extends ProfilerInvocationStrategy {
    /** 仅由构建入口创建，避免外部接管未初始化完成的世界。 */
    private WorldConstruction() { }

    /** Artemis 初始化和插件首帧都会调用此方法，避免重复创建 Frame 行。 */
    @Override protected void initialize() {
        if (frameProfiler == null) super.initialize();
    }

    /** 注入或系统初始化失败时回收世界；清理失败附加到原始异常，不替换失败原因。 */
    public static World create(WorldConfigurationBuilder builder) {
        WorldConstruction construction = new WorldConstruction();
        builder.register(construction);
        try {
            return new World(builder.build());
        } catch (RuntimeException | Error failure) {
            if (construction.world != null) {
                try { construction.world.dispose(); }
                catch (RuntimeException | Error cleanupFailure) {
                    if (cleanupFailure != failure) failure.addSuppressed(cleanupFailure);
                }
            }
            throw failure;
        }
    }
}
