package org.worldloom.devtools.tiled;

import com.badlogic.gdx.scenes.scene2d.Actor;
import com.badlogic.gdx.scenes.scene2d.utils.ChangeListener;
import com.kotcrab.vis.ui.widget.VisLabel;
import com.kotcrab.vis.ui.widget.VisSelectBox;
import com.kotcrab.vis.ui.widget.VisTable;
import com.kotcrab.vis.ui.widget.VisTextButton;
import com.kotcrab.vis.ui.widget.VisTextField;
import org.worldloom.devtools.framework.DevTool;
import org.worldloom.devtools.framework.DevToolContext;
import org.worldloom.devtools.framework.LogPane;

/** 图集组改名页：一次改完源图目录、合并 tsx/png 的文件名以及所有 tmx 里的引用（gid 不变），并列出残留的旧名文本引用。 */
public final class RenameGroupTool implements DevTool {
    private final TiledPaths defaults;

    /**
     * 创建改名工具。
     *
     * @param defaults 三个路径的默认值
     */
    public RenameGroupTool(TiledPaths defaults) {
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
     * @return 图集组改名
     */
    @Override
    public String title() {
        return "图集组改名";
    }

    /**
     * 构建页面：路径、旧名选择、新名输入、改名按钮与日志。改名前弹确认框。
     *
     * @param context 框架上下文
     * @return 页面根控件
     */
    @Override
    public Actor createPage(DevToolContext context) {
        TiledPathsPanel paths = new TiledPathsPanel(context, defaults);
        VisSelectBox<String> from = new VisSelectBox<>();
        VisTextField to = new VisTextField();
        to.setOnlyFontChars(false);
        to.setMessageText("新组名，如 combat_16x16");
        VisTextButton refresh = new VisTextButton("刷新组列表");
        VisTextButton rename = new VisTextButton("改名");
        LogPane log = new LogPane();
        VisTable page = new VisTable();
        Runnable reload = () -> from.setItems(paths.groups());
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
        rename.addListener(new ChangeListener() {
            /**
             * 确认后执行改名，输出结果并刷新组列表。
             *
             * @param event 事件
             * @param actor 触发控件
             */
            @Override
            public void changed(ChangeEvent event, Actor actor) {
                String oldName = from.getSelected();
                String newName = to.getText().strip();
                if (oldName == null || newName.isEmpty()) {
                    context.toast("请选择旧组名并填写新组名");
                    return;
                }
                context.confirm("确认改名", "把图集组 " + oldName + " 改名为 " + newName + "？\n请先关闭 Tiled。", () -> {
                    paths.execute((tool, out) -> tool.rename(oldName, newName), page, log, reload);
                });
            }
        });
        VisTable row = new VisTable();
        row.add(new VisLabel("旧组名")).width(140).left();
        row.add(from).width(260).padRight(6);
        row.add(refresh).row();
        row.add(new VisLabel("新组名")).width(140).left().padTop(4);
        row.add(to).width(260).padTop(4).padRight(6);
        row.add(rename).padTop(4);
        page.add(new VisLabel("命名规范：组名_宽x高，如 combat_32x32。gid 不变，改名后请在 Tiled 中重新载入。")).left().row();
        page.add(paths).growX().pad(6, 0, 6, 0).row();
        page.add(row).left().row();
        page.add(log).grow().padTop(6);
        return page;
    }
}
