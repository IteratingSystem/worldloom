package org.worldloom.devtools.framework;

import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Application;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3ApplicationConfiguration;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3WindowAdapter;
import java.util.List;

/** 开发工具的启动入口：传入工具列表即可打开窗口，调用方不接触 libGDX 后端细节。 */
public final class DevToolsLauncher {
    private DevToolsLauncher() { }

    /**
     * 打开开发工具窗口并阻塞到窗口关闭。
     *
     * @param title 窗口标题
     * @param tools 要展示的工具页
     */
    public static void run(String title, List<DevTool> tools) {
        run(title, tools, null);
    }

    /** 启动工具并指定缺少系统中文字体时的备用字体。 */
    public static void run(String title, List<DevTool> tools, java.nio.file.Path fallback) {
        Lwjgl3ApplicationConfiguration config = new Lwjgl3ApplicationConfiguration();
        config.setTitle(title);
        config.setWindowedMode(1280, 800);
        config.useVsync(true);
        DevToolsApp app = new DevToolsApp(tools, fallback);
        config.setWindowListener(new Lwjgl3WindowAdapter() {
            /** 文件事务完成前保留窗口，不在写入一半时结束进程。 */
            @Override public boolean closeRequested() {
                if (!app.isIoBusy()) return true;
                app.toast("文件操作尚未完成，请完成后再关闭");
                return false;
            }
        });
        new Lwjgl3Application(app, config);
    }
}
