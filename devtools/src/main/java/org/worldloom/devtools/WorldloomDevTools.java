package org.worldloom.devtools;

import org.worldloom.devtools.framework.*;
import org.worldloom.devtools.config.*;
import org.worldloom.devtools.i18n.I18nTool;
import org.worldloom.devtools.packaging.*;
import org.worldloom.devtools.tiled.*;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Pattern;

/** 项目启动入口。仅注册需要的工具，路径、语言规则、发布任务均由调用项目提供。 */
public final class WorldloomDevTools {
    private final List<DevTool> tools = new ArrayList<>();
    private Path font;
    private String title = "Worldloom";
    /** 仅通过构建入口创建。 */
    private WorldloomDevTools() {}
    /** 新建独立的工具集合。 */
    public static WorldloomDevTools builder() { return new WorldloomDevTools(); }
    /** 设置窗口标题。 */
    public WorldloomDevTools title(String title) { this.title = title; return this; }
    /** 指定系统缺少中文字体时的备用文件。 */
    public WorldloomDevTools font(Path font) { this.font = font; return this; }
    /** 注册打包、改名及图块编辑，三者使用相同的项目目录。 */
    public WorldloomDevTools tiled(TiledPaths paths) {
        return register(new PackTool(paths)).register(new RenameGroupTool(paths)).register(new TileImageTool(paths));
    }
    /** 语言文件的第一份为基准语言。 */
    public WorldloomDevTools i18n(List<Path> files, Comparator<String> order, Pattern keys) {
        return register(new I18nTool(files, order, keys));
    }
    /** 配置中心使用宿主提供的目录与字段说明。 */
    public WorldloomDevTools configs(Path root, List<String> folders, Path guide) {
        return register(new ConfigTool(new ConfigFiles(root,folders,guide)));
    }
    /** 加入 Windows 便携包构建。 */
    public WorldloomDevTools windows(WindowsPackage job) {
        return register(new WindowsPackageTool(job, Path.of(System.getProperty("java.home"))));
    }
    /** 允许宿主注册自定义页面。 */
    public WorldloomDevTools register(DevTool tool) { tools.add(Objects.requireNonNull(tool)); return this; }
    /** 从桌面主线程启动工具。 */
    public void launch() {
        if (tools.isEmpty()) throw new IllegalStateException("No tools registered");
        DevToolsLauncher.run(title, tools, font);
    }
}
