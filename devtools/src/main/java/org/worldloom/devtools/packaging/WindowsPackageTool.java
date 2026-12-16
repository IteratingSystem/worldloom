package org.worldloom.devtools.packaging;

import com.badlogic.gdx.scenes.scene2d.*;
import com.badlogic.gdx.scenes.scene2d.utils.ChangeListener;
import com.kotcrab.vis.ui.widget.*;
import org.worldloom.devtools.framework.*;
import java.nio.file.Path;

/** 用户选择打包 JDK，复用同一个后台任务和输出区。 */
public final class WindowsPackageTool implements DevTool {
    private final WindowsPackage job;
    private final Path jdk;
    /** 为不同项目提供自己的打包任务和工具链默认值。 */
    public WindowsPackageTool(WindowsPackage job, Path jdk) { this.job = job; this.jdk = jdk; }
    /** 顶层分类。 */
    @Override public String category() { return "构建发布"; }
    /** 页签名称。 */
    @Override public String title() { return "Windows EXE"; }

    /** 只将 JDK 路径快照传给后台，不在工作线程访问控件。 */
    @Override public Actor createPage(DevToolContext context) {
        var root = new VisTable();
        var path = new PathField(context, "打包 JDK 目录", true, jdk);
        var start = new VisTextButton("构建 Windows 便携包");
        var log = new LogPane();
        root.defaults().pad(7);
        root.add(path).growX().row();
        root.add(new VisLabel("Windows x64 · JDK 21+    输出 EXE、附带运行时的 ZIP 和 SHA256，保留历史包。")).left().row();
        root.add(start).left().row();
        root.add(log).grow();
        start.addListener(new ChangeListener() {
            /** 打包与图集写入互斥，完成后恢复按钮状态。 */
            @Override public void changed(ChangeEvent event, Actor actor) {
                Path home;
                try { home = path.path(); }
                catch (IllegalArgumentException error) { log.setText(error.getMessage()); return; }
                if (context.runIo(() -> {
                    try { return "打包完成\n" + job.build(home); }
                    catch (Exception failure) { return "打包失败\n" + failure; }
                }, result -> { log.setText(result); start.setDisabled(false); })) {
                    start.setDisabled(true);
                    log.setText("正在构建和校验，请等待完成…");
                }
            }
        });
        return root;
    }
}
