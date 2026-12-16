package org.worldloom.devtools.tiled;

import com.badlogic.gdx.graphics.*;
import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.scenes.scene2d.*;
import com.badlogic.gdx.scenes.scene2d.ui.Widget;
import com.badlogic.gdx.scenes.scene2d.utils.ClickListener;
import com.badlogic.gdx.utils.Disposable;
import com.kotcrab.vis.ui.widget.*;
import org.worldloom.devtools.framework.*;
import org.worldloom.tilepack.TileImages;
import java.io.IOException;
import java.nio.file.Path;

/** 单图 TSX 查看、换位、单向复制和外部图片导入。 */
public final class TileImageTool implements DevTool, Disposable {
    private final TiledPaths paths;
    private DevToolContext context;
    private Grid grid;
    private VisLabel status;
    private TileImages current;
    private int target = -1, source = -1;
    private boolean busy;

    /** 复用打包页的目录配置。 */
    public TileImageTool(TiledPaths paths) { this.paths = paths; }
    /** 和打包工具共用分类。 */
    @Override public String category() { return "Tiled"; }
    /** 页签名称。 */
    @Override public String title() { return "图块替换"; }

    /** 载入和写入在后台执行，缩放和选择只更新当前网格。 */
    @Override public Actor createPage(DevToolContext context) {
        this.context = context;
        grid = new Grid();
        status = new VisLabel("载入单图 TSX 后，先选目标格，再选来源格。");
        var page = new VisTable();
        var tsx = new PathField(context, "图集 TSX", false, paths.tiled());
        var png = new PathField(context, "单格 PNG", false, null);
        var scroll = new VisScrollPane(grid);
        scroll.setFlickScroll(false);
        scroll.setFadeScrollBars(false);
        scroll.setOverscroll(false, false);
        page.defaults().pad(5);
        page.add(tsx).growX();
        page.add(button("载入 / 刷新", () -> load(tsx.path(), null))).row();
        page.add(status).left().colspan(2).row();
        page.add(scroll).grow().minSize(100).colspan(2).row();
        var actions = new VisTable();
        actions.defaults().padRight(10);
        actions.add(button("缩小", () -> grid.zoom(-1)));
        actions.add(button("放大", () -> grid.zoom(1)));
        actions.add(button("清空选择", () -> { target = source = -1; describe(); }));
        actions.add(button("交换两格", () -> apply(null, true)));
        actions.add(button("来源复制到目标", () -> apply(null, false)));
        page.add(actions).left().colspan(2).row();
        page.add(png).growX();
        page.add(button("导入目标格", () -> apply(png.path(), false))).row();
        return page;
    }

    /** 忙碌时忽略重复操作。 */
    private VisTextButton button(String label, Runnable run) {
        var button = new VisTextButton(label);
        button.addListener(new ClickListener() {
            /** 仅在界面线程读取选区。 */
            @Override public void clicked(InputEvent event, float x, float y) {
                if (busy) return;
                try { run.run(); }
                catch (IllegalArgumentException ex) { context.alert("参数无效", ex.getMessage()); }
            }
        });
        return button;
    }

    /** 将选择编号固定到已载入的快照，弹窗明确写入范围。 */
    private void apply(Path file, boolean swap) {
        if (target < 0 || file == null && source < 0) { context.toast("请先选好图块"); return; }
        int a = target, b = source;
        TileImages data = current;
        String action = file != null ? file.getFileName()+" → #"+a : "#"+b+(swap ? " ↔ #" : " → #")+a;
        context.confirm("确认替换", data.png.getFileName()+"   "+action+"\n"
            + (data.packed() ? "同步源零件和合成 PNG" : "直接写入独立 PNG")
            + "，保留编号和全部参数。所有引用这些格子的对象都会更新。", () -> load(data.tsx, () -> {
                if (file == null) data.replace(a, b, swap);
                else data.replace(a, file);
            }));
    }

    /** 保存动作可抛出文件错误。 */
    private interface Edit {
        /** 在后台执行一次文件事务。 */
        void write() throws IOException;
    }

    /** 后台读取像素，成功后才切换预览。 */
    private void load(Path tsx, Edit edit) {
        TileImages[] loaded = new TileImages[1];
        byte[][] bytes = new byte[1][];
        busy = context.runIo(() -> {
            try {
                if (edit != null) edit.write();
                loaded[0] = new TileImages(tsx, paths.art());
                bytes[0] = loaded[0].preview();
                return "";
            } catch (Exception ex) { return ex.toString(); }
        }, error -> {
            busy = false;
            if (!error.isEmpty()) {
                if (edit == null) { grid.clearImage(); current = null; target = source = -1; describe(); }
                context.alert("图块操作失败", error);
                return;
            }
            grid.show(bytes[0]);
            current = loaded[0];
            target = source = -1;
            if (edit == null) grid.scale = Math.clamp(48 / Math.max(current.width, current.height), 1, 6);
            grid.invalidateHierarchy();
            describe();
            if (edit != null) context.toast("已保存 PNG，请在 Tiled 中重新加载");
        });
    }

    /** 展示本地编号与源图状态，避免误认地图 GID。 */
    private void describe() {
        status.setText(current == null ? "请选择 TSX" : current.tsx.getFileName()+"   "+current.width+" × "+current.height
            +" px   "+grid.scale+"x   "+(current.packed() ? "源图同步" : "独立 PNG")
            +"   黄框目标 "+(target < 0 ? "未选" : "#"+target)+"   青框来源 "+(source < 0 ? "未选" : "#"+source));
    }

    /** 由工具框架在 GL 上下文退出前释放。 */
    @Override public void dispose() { if (grid != null) grid.clearImage(); }

    /** 单个控件绘制整个网格，避免按图块创建大量按钮。 */
    private final class Grid extends Widget {
        private int scale = 1;
        private Texture texture, pixel;
        /** 将 Scene2D 的下原点转换成图集左上原点。 */
        Grid() {
            addListener(new ClickListener() {
                /** 第三次选取时重新开始。 */
                @Override public void clicked(InputEvent e, float x, float y) {
                    if (busy || current == null || texture == null) return;
                    int id = current.hit((int)(x/scale), texture.getHeight()-1-(int)(y/scale));
                    if (id < 0) { context.toast("间隔或补白格不能写入"); return; }
                    if (target < 0 || source >= 0) { target = id; source = -1; }
                    else if (id != target) source = id;
                    describe();
                }
            });
        }
        /** 加载原生像素纹理和网格单色块。 */
        void show(byte[] bytes) {
            clearImage();
            Pixmap image = new Pixmap(bytes, 0, bytes.length);
            try { texture = new Texture(image); } finally { image.dispose(); }
            Pixmap dot = new Pixmap(1, 1, Pixmap.Format.RGBA8888);
            try { dot.setColor(Color.WHITE); dot.fill(); pixel = new Texture(dot); } finally { dot.dispose(); }
        }
        /** 仅释放本页所有的纹理。 */
        void clearImage() {
            if (texture != null) texture.dispose();
            if (pixel != null) pixel.dispose();
            texture = pixel = null;
            invalidateHierarchy();
        }
        /** 整数倍缩放，交由外部滚动条处理溢出。 */
        void zoom(int delta) { scale = Math.clamp(scale + delta, 1, 12); invalidateHierarchy(); describe(); }
        /** 原图占用的显示宽度。 */
        @Override public float getPrefWidth() { return texture == null ? 1 : texture.getWidth()*scale; }
        /** 原图占用的显示高度。 */
        @Override public float getPrefHeight() { return texture == null ? 1 : texture.getHeight()*scale; }
        /** 一次绘图，按行列画线，最后叠加选区边框。 */
        @Override public void draw(Batch batch, float alpha) {
            if (texture == null) return;
            float tint = batch.getPackedColor();
            float x = getX(), y = getY(), w = getPrefWidth(), h = getPrefHeight();
            batch.setColor(.24f,.28f,.32f,alpha);
            batch.draw(pixel,x,y,w,h);
            batch.setColor(1,1,1,alpha);
            batch.draw(texture,x,y,w,h);
            batch.setColor(1,1,1,.3f*alpha);
            for (int col=0; col<current.columns; col++)
                batch.draw(pixel,x+current.x(col)*scale,y,1,h);
            for (int i=0; i<current.count; i+=current.columns)
                batch.draw(pixel,x,y+h-1-current.y(i)*scale,w,1);
            outline(batch,target,Color.GOLD);
            outline(batch,source,Color.CYAN);
            batch.setPackedColor(tint);
        }
        /** 高亮一个实际可写格子。 */
        void outline(Batch batch, int id, Color color) {
            if (id < 0) return;
            float w = current.width*scale, h = current.height*scale;
            float x = getX()+current.x(id)*scale, y = getY()+getPrefHeight()-current.y(id)*scale-h;
            batch.setColor(color);
            batch.draw(pixel,x,y,w,2);
            batch.draw(pixel,x,y+h-2,w,2);
            batch.draw(pixel,x,y,2,h);
            batch.draw(pixel,x+w-2,y,2,h);
        }
    }
}
