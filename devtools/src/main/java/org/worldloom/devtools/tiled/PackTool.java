package org.worldloom.devtools.tiled;

import com.badlogic.gdx.scenes.scene2d.Actor;
import com.badlogic.gdx.scenes.scene2d.utils.ChangeListener;
import com.kotcrab.vis.ui.widget.VisCheckBox;
import com.kotcrab.vis.ui.widget.VisLabel;
import com.kotcrab.vis.ui.widget.VisSelectBox;
import com.kotcrab.vis.ui.widget.VisTable;
import com.kotcrab.vis.ui.widget.VisTextButton;
import org.worldloom.devtools.framework.DevTool;
import org.worldloom.devtools.framework.DevToolContext;
import org.worldloom.devtools.framework.LogPane;
import org.worldloom.tilepack.TilePack;

/** Tiled 图集打包页：对选中的图集组（或全部）重新打包并重映射所有 tmx 的 gid，是 TilePack 的图形界面。 */
public final class PackTool implements DevTool {
    private static final String ALL = "（全部）";

    private final TiledPaths defaults;

    /**
     * 创建打包工具。
     *
     * @param defaults 三个路径的默认值
     */
    public PackTool(TiledPaths defaults) {
        this.defaults = defaults;
    }

    /**
     * 分类名。
     *
     * @return Tiled
     */
    @Override
    public String category() {
        return "Tiled";
    }

    /**
     * 页标题。
     *
     * @return 图集打包
     */
    @Override
    public String title() {
        return "图集打包";
    }

    /**
     * 构建页面：路径、组选择、仅检查开关、打包按钮与日志。
     *
     * @param context 框架上下文
     * @return 页面根控件
     */
    @Override
    public Actor createPage(DevToolContext context) {
        TiledPathsPanel paths = new TiledPathsPanel(context, defaults);
        VisSelectBox<String> group = new VisSelectBox<>();
        VisCheckBox dry = new VisCheckBox(" 仅检查，不写文件");
        VisTextButton refresh = new VisTextButton("刷新组列表");
        VisTextButton pack = new VisTextButton("开始打包");
        LogPane log = new LogPane();
        VisTable page = new VisTable();
        Runnable reload = () -> {
            String[] names = paths.groups();
            String[] items = new String[names.length + 1];
            items[0] = ALL;
            System.arraycopy(names, 0, items, 1, names.length);
            group.setItems(items);
        };
        reload.run();
        refresh.addListener(new ChangeListener() {
            /**
             * 重新读取组列表。
             *
             * @param event 事件
             * @param actor 触发控件
             */
            @Override
            public void changed(ChangeEvent event, Actor actor) {
                reload.run();
            }
        });
        pack.addListener(new ChangeListener() {
            /**
             * 对选中组（或全部组）打包，结果写入日志。关闭 Tiled 后再操作的提醒见页面说明。
             *
             * @param event 事件
             * @param actor 触发控件
             */
            @Override
            public void changed(ChangeEvent event, Actor actor) {
                boolean dryRun = dry.isChecked();
                String selected = group.getSelected();
                paths.execute((tool, out) -> {
                    if (ALL.equals(selected)) {
                        for (String name : tool.groups()) packOne(tool, out, name, dryRun);
                    } else {
                        packOne(tool, out, selected, dryRun);
                    }
                }, page, log, reload);
            }
        });
        VisTable row = new VisTable();
        row.add(new VisLabel("图集组")).width(140).left();
        row.add(group).width(260).padRight(6);
        row.add(refresh).padRight(12);
        row.add(dry).padRight(12);
        row.add(pack);
        page.add(new VisLabel("提示：打包前请先关闭 Tiled，打包后在 Tiled 中重新载入。")).left().row();
        page.add(paths).growX().pad(6, 0, 6, 0).row();
        page.add(row).left().row();
        page.add(log).grow().padTop(6);
        return page;
    }

    /**
     * 打包单个组并输出分隔标题。
     *
     * @param tool   工具
     * @param out    日志输出
     * @param name   组名
     * @param dryRun 是否只检查
     * @throws java.io.IOException 读写失败
     */
    private static void packOne(TilePack tool, java.io.PrintStream out, String name, boolean dryRun) throws java.io.IOException {
        out.println("===== " + name + " =====");
        tool.pack(name, dryRun);
    }
}
