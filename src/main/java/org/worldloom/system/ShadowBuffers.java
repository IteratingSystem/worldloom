package org.worldloom.system;

import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture.TextureFilter;
import com.badlogic.gdx.graphics.glutils.FrameBuffer;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.Disposable;

/** 单个尺寸下的完整阴影缓冲集合；成功创建后才交给渲染系统替换旧集合。 */
final class ShadowBuffers implements Disposable {
    final FrameBuffer groundDownsampleBuffer, entityMask;
    final FrameBuffer groundShadowSource, groundShadowMask, receiverShadowMask, sunShadowMap;
    private final Array<FrameBuffer> owned = new Array<>();
    private HeightMap heightMap;

    /** 部分分配失败时释放已完成的资源，调用方原有集合保持可用。 */
    ShadowBuffers(int width, int height) {
        try {
            int depth = Math.max(1, (height + 1) / 2);
            groundDownsampleBuffer = create(width, depth, false, TextureFilter.Nearest);
            entityMask = create(width, height, false, TextureFilter.Nearest);
            groundShadowSource = create(width, height, false, TextureFilter.Nearest);
            groundShadowMask = create(width, depth, false, TextureFilter.Linear);
            receiverShadowMask = create(width, height, false, TextureFilter.Linear);
            sunShadowMap = create(width, height, true, TextureFilter.Nearest);
        } catch (RuntimeException | Error failure) {
            try { dispose(); } catch (RuntimeException cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    /** 扩大高度图容量时保留已有缓冲，直到新的一组分配完成。 */
    HeightMap fitHeightMap(int width, int height) {
        if (heightMap != null && heightMap.source.getWidth() >= width
            && heightMap.source.getHeight() >= height) return heightMap;
        HeightMap previous = heightMap;
        if (previous != null) {
            width = Math.max(width, previous.source.getWidth());
            height = Math.max(height, previous.source.getHeight());
        }
        heightMap = new HeightMap(width, height);
        if (previous != null) previous.dispose();
        return heightMap;
    }

    /** 创建后立即登记所有权，再设置采样，覆盖后续设置失败的清理路径。 */
    private FrameBuffer create(int width, int height, boolean depth, TextureFilter filter) {
        return create(owned, width, height, depth, filter);
    }

    /** 将新缓冲登记到对应资源组，便于分配失败时整组回收。 */
    private static FrameBuffer create(Array<FrameBuffer> group, int width, int height, boolean depth, TextureFilter filter) {
        FrameBuffer buffer = new FrameBuffer(Pixmap.Format.RGBA8888, width, height, depth);
        group.add(buffer);
        buffer.getColorBufferTexture().setFilter(filter, filter);
        return buffer;
    }

    /** 幂等逆序释放全部已登记缓冲。 */
    @Override public void dispose() {
        try {
            if (heightMap != null) heightMap.dispose();
        } finally {
            heightMap = null;
            disposeGroup(owned);
        }
    }

    /** 逆序回收整组，单个缓冲释放失败时继续回收其余项。 */
    private static void disposeGroup(Array<FrameBuffer> group) {
        RuntimeException failure = null;
        while (group.notEmpty()) {
            try { group.pop().dispose(); }
            catch (RuntimeException error) {
                if (failure == null) failure = error; else failure.addSuppressed(error);
            }
        }
        if (failure != null) throw failure;
    }

    /** 高度采样覆盖可见精灵的屏外部分，独立于屏幕尺寸的合成遮罩。 */
    static final class HeightMap implements Disposable {
        final FrameBuffer source, downsample, expanded;
        private final Array<FrameBuffer> owned = new Array<>();

        /** 保留原高度图的半高采样，整组纹理可独立调整尺寸。 */
        HeightMap(int width, int height) {
            try {
                int depth = (height + 1) / 2;
                source = create(owned, width, height, false, TextureFilter.Nearest);
                downsample = create(owned, width, depth, false, TextureFilter.Nearest);
                expanded = create(owned, width, depth, false, TextureFilter.Linear);
            } catch (RuntimeException | Error failure) {
                try { dispose(); } catch (RuntimeException cleanup) { failure.addSuppressed(cleanup); }
                throw failure;
            }
        }

        /** 释放扩展高度图的三张纹理。 */
        @Override public void dispose() { disposeGroup(owned); }
    }
}
