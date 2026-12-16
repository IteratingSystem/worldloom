package org.worldloom.devtools.tiled;

import org.worldloom.devtools.framework.DevToolContext;
import org.worldloom.devtools.framework.PathField;
import org.worldloom.devtools.framework.LogPane;
import org.worldloom.tilepack.TilePack;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import com.kotcrab.vis.ui.widget.VisTable;
import com.badlogic.gdx.scenes.scene2d.Actor;
import com.badlogic.gdx.scenes.scene2d.Group;
import com.badlogic.gdx.scenes.scene2d.utils.Disableable;
import java.util.ArrayList;
import java.util.List;

/**
 * 图集工具共用的三个路径输入（Tiled 目录、图集源图目录、引用扫描根目录），并负责按当前输入创建 {@link TilePack}。
 * 路径默认值由调用方传入，本类不含任何项目约定。
 */
final class TiledPathsPanel extends VisTable {
    private final PathField tiled;
    private final PathField art;
    private final PathField scanRoot;
    private final java.util.List<String> scanDirs;
    private final DevToolContext context;

    /**
     * 创建路径面板。
     *
     * @param context  框架上下文
     * @param defaults 默认路径
     */
    TiledPathsPanel(DevToolContext context, TiledPaths defaults) {
        this.context = context;
        tiled = new PathField(context, "Tiled 目录", true, defaults.tiled());
        art = new PathField(context, "图集源图目录", true, defaults.art());
        scanDirs = defaults.scanDirs();
        scanRoot = new PathField(context, "引用扫描根目录", true, defaults.scanRoot());
        add(tiled).growX().row();
        add(art).growX().padTop(4).row();
        add(scanRoot).growX().padTop(4);
    }

    /**
     * 按当前输入的路径创建工具实例。
     *
     * @param out 进度输出流
     * @return 工具实例
     */
    TilePack create(PrintStream out) {
        Path root = scanRoot.path();
        return new TilePack(tiled.path(), art.path(), root,
            scanDirs.stream().map(root::resolve).toList(), out);
    }

    /** 对 {@link TilePack} 的一次操作，可抛出受检异常。 */
    interface Action {
        /**
         * 执行操作。
         *
         * @param tool 已按当前路径创建的工具
         * @param out  与工具共用的日志输出，可追加自己的说明行
         * @throws IOException 文件读写失败
         */
        void run(TilePack tool, PrintStream out) throws IOException;
    }

    /**
     * 主线程快照路径、后台执行文件操作，完成后主线程恢复控件和日志；不让后台读取Actor。
     *
     * @param action 要执行的操作
     * @param controls 操作期间锁定的页面，防止重复提交或修改路径
     * @param log 完成日志控件
     * @param after 完成后在主线程刷新页面
     */
    void execute(Action action, Actor controls, LogPane log, Runnable after) {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(buffer, true, StandardCharsets.UTF_8);
        TilePack tool;
        try {
            tool = create(out);
        } catch (RuntimeException error) {
            out.close(); log.setText("Error: " + error.getMessage()); return;
        }
        List<Disableable> locked = new ArrayList<>();
        boolean started = context.runIo(() -> {
            try (out) { action.run(tool, out); }
            catch (IOException | RuntimeException error) {
                // PrintStream关闭后不能追加，直接把失败原因拼接到已有进度之后。
                return buffer.toString(StandardCharsets.UTF_8) + "\nError: " + error.getMessage();
            }
            return buffer.toString(StandardCharsets.UTF_8);
        }, result -> {
            for (Disableable control : locked) control.setDisabled(false);
            log.setText(result);
            after.run();
        });
        if (started) { lock(controls, locked); log.setText("Processing files..."); }
        else out.close();
    }

    /** 递归锁定当前可用控件并记住名单，不改变原本禁用的控件。 */
    private static void lock(Actor actor, List<Disableable> locked) {
        if (actor instanceof Disableable control && !control.isDisabled()) { control.setDisabled(true); locked.add(control); }
        if (actor instanceof Group group) for (Actor child : group.getChildren()) lock(child, locked);
    }

    /**
     * 列出当前源图目录下的图集组名。
     *
     * @return 组名数组；目录不可读时为空数组
     */
    String[] groups() {
        try {
            return create(new PrintStream(new ByteArrayOutputStream())).groups().toArray(new String[0]);
        } catch (IOException | RuntimeException e) {
            return new String[0];
        }
    }
}
