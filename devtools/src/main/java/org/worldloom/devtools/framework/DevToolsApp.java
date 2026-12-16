package org.worldloom.devtools.framework;

import com.badlogic.gdx.ApplicationListener;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.scenes.scene2d.Actor;
import com.badlogic.gdx.scenes.scene2d.Stage;
import com.badlogic.gdx.scenes.scene2d.ui.Table;
import com.badlogic.gdx.scenes.scene2d.ui.Value;
import com.badlogic.gdx.utils.ScreenUtils;
import com.badlogic.gdx.utils.viewport.ScreenViewport;
import com.kotcrab.vis.ui.VisUI;
import com.kotcrab.vis.ui.util.dialog.ConfirmDialogListener;
import com.kotcrab.vis.ui.util.dialog.Dialogs;
import com.kotcrab.vis.ui.widget.VisTable;
import com.kotcrab.vis.ui.widget.tabbedpane.Tab;
import com.kotcrab.vis.ui.widget.tabbedpane.TabbedPane;
import com.kotcrab.vis.ui.widget.tabbedpane.TabbedPaneAdapter;
import com.kotcrab.vis.ui.util.ToastManager;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.function.Consumer;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 开发工具主程序：顶层标签是分类，分类下再用标签区分各工具页，页面在第一次打开时才构建。
 * 只依赖 {@link DevTool} 列表，不含任何业务逻辑。
 */
public final class DevToolsApp implements ApplicationListener, DevToolContext {
    private static final int FONT_SIZE = 15;

    private final List<DevTool> tools;
    private final java.nio.file.Path fallback;
    private Stage stage;
    private ToastManager toasts;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private boolean ioBusy;
    private volatile boolean disposed;

    /** 判断能否关闭窗口，文件事务执行期间保持窗口和结果回调有效。 */
    public boolean isIoBusy() { return ioBusy; }

    /** 只把纯IO任务移到后台，结果与控件状态统一回到主线程；同一应用禁止重叠文件操作。 */
    @Override public boolean runIo(Supplier<String> task, Consumer<String> completed) {
        if (disposed || ioBusy) {
            if (!disposed) toast("已有文件操作正在进行，请稍候");
            return false;
        }
        ioBusy = true;
        io.execute(() -> {
            String result;
            try { result = task.get(); }
            catch (RuntimeException error) { result = "Error: " + error.getMessage(); }
            String message = result;
            Gdx.app.postRunnable(() -> {
                ioBusy = false;
                if (!disposed) completed.accept(message);
            });
        });
        return true;
    }

    /**
     * 创建应用。
     *
     * @param tools 要展示的工具，顺序即标签顺序
     */
    public DevToolsApp(List<DevTool> tools, java.nio.file.Path fallback) {
        this.fallback = fallback;
        this.tools = List.copyOf(tools);
    }

    /** 初始化皮肤、舞台并搭建两级标签界面。 */
    @Override
    public void create() {
        VisUI.setSkipGdxVersionCheck(true);
        VisUI.load(CjkSkin.create(FONT_SIZE, fallback));
        stage = new Stage(new ScreenViewport());
        Gdx.input.setInputProcessor(stage);
        toasts = new ToastManager(stage);

        Map<String, List<DevTool>> categories = new LinkedHashMap<>();
        for (DevTool tool : tools) categories.computeIfAbsent(tool.category(), k -> new ArrayList<>()).add(tool);
        List<LazyTab> top = new ArrayList<>();
        categories.forEach((category, list) -> {
            List<LazyTab> pages = new ArrayList<>();
            for (DevTool tool : list) pages.add(new LazyTab(tool.title(), () -> tool.createPage(this)));
            top.add(new LazyTab(category, () -> tabbed(pages)));
        });
        Table root = new VisTable();
        root.setFillParent(true);
        root.add(tabbed(top)).grow().pad(4);
        stage.addActor(root);
    }

    /**
     * 把一组懒加载标签装进“标签栏 + 内容区”。
     *
     * @param tabs 标签，顺序即显示顺序
     * @return 组合后的控件
     */
    private Table tabbed(List<LazyTab> tabs) {
        Table root = new VisTable();
        Table content = new VisTable();
        TabbedPane pane = new TabbedPane();
        pane.addListener(new TabbedPaneAdapter() {
            /**
             * 切换标签时替换内容区。
             *
             * @param tab 新选中的标签
             */
            @Override
            public void switchedTab(Tab tab) {
                content.clearChildren();
                if (tab != null) content.add(tab.getContentTable()).grow();
            }
        });
        for (LazyTab tab : tabs) pane.add(tab);
        // 按标签栏的首选高度留足字高，用下方留白分开两级标签及正文。
        root.add(pane.getTable()).growX().minHeight(Value.prefHeight).padBottom(8).row();
        root.add(content).grow();
        return root;
    }

    /**
     * 大小变化时同步视口。
     *
     * @param width  新宽度
     * @param height 新高度
     */
    @Override
    public void resize(int width, int height) {
        stage.getViewport().update(width, height, true);
    }

    /** 每帧更新并绘制舞台。 */
    @Override
    public void render() {
        ScreenUtils.clear(0.15f, 0.15f, 0.15f, 1f);
        stage.act(Gdx.graphics.getDeltaTime());
        stage.draw();
    }

    /** 暂停时无需处理。 */
    @Override
    public void pause() { }

    /** 恢复时无需处理。 */
    @Override
    public void resume() { }

    /** 释放舞台与皮肤。 */
    @Override
    public void dispose() {
        disposed = true;
        io.shutdown();
        for (DevTool tool : tools) if (tool instanceof com.badlogic.gdx.utils.Disposable resource) resource.dispose();
        stage.dispose();
        VisUI.dispose();
    }

    /**
     * 当前舞台。
     *
     * @return 舞台
     */
    @Override
    public Stage stage() {
        return stage;
    }

    /**
     * 弹出自动消失的提示。
     *
     * @param message 提示文字
     */
    @Override
    public void toast(String message) {
        toasts.show(message, 3f);
    }

    /**
     * 弹出只有确定按钮的提示框。
     *
     * @param title   标题
     * @param message 正文
     */
    @Override
    public void alert(String title, String message) {
        Dialogs.showOKDialog(stage, title, message);
    }

    /**
     * 弹出确定/取消确认框。
     *
     * @param title   标题
     * @param message 正文
     * @param onYes   确定后执行的动作
     */
    @Override
    public void confirm(String title, String message, Runnable onYes) {
        Dialogs.showConfirmDialog(stage, title, message, new String[] {"确定", "取消"}, new Integer[] {1, 0},
            new ConfirmDialogListener<Integer>() {
                /**
                 * 选择确定时执行回调。
                 *
                 * @param result 按钮对应的返回值
                 */
                @Override
                public void result(Integer result) {
                    if (result == 1) onYes.run();
                }
            });
    }

    /** 第一次被选中时才构建内容的标签。 */
    private static final class LazyTab extends Tab {
        private final String title;
        private final Supplier<Actor> factory;
        private final Table content = new VisTable();
        private boolean built;

        /**
         * 创建标签。
         *
         * @param title   标签标题
         * @param factory 构建内容的方法
         */
        LazyTab(String title, Supplier<Actor> factory) {
            super(false, false);
            this.title = title;
            this.factory = factory;
        }

        /**
         * 标签标题。
         *
         * @return 标题
         */
        @Override
        public String getTabTitle() {
            return title;
        }

        /**
         * 标签内容容器。
         *
         * @return 内容表格
         */
        @Override
        public Table getContentTable() {
            return content;
        }

        /** 第一次显示时构建页面。 */
        @Override
        public void onShow() {
            if (built) return;
            built = true;
            content.add(factory.get()).grow();
        }
    }
}
