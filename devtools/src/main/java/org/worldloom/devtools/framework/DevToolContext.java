package org.worldloom.devtools.framework;

import com.badlogic.gdx.scenes.scene2d.Stage;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** 框架提供给各工具页的公共能力，页面不必直接接触窗口或 VisUI 对话框 API。 */
public interface DevToolContext {
    /** 串行执行纯文件任务，完成后在UI线程回调；已有任务时拒绝并返回false，后台不得读取Actor。 */
    boolean runIo(Supplier<String> task, Consumer<String> completed);

    /**
     * 当前舞台，供需要挂载自定义弹窗（如文件选择器）的页面使用。
     *
     * @return 舞台
     */
    Stage stage();

    /**
     * 在窗口角落弹出一条几秒后自动消失的提示。
     *
     * @param message 提示文字
     */
    void toast(String message);

    /**
     * 弹出只有“确定”的提示框。
     *
     * @param title   标题
     * @param message 正文
     */
    void alert(String title, String message);

    /**
     * 弹出“确定/取消”确认框，仅在选择确定时执行回调。
     *
     * @param title   标题
     * @param message 正文
     * @param onYes   确定后执行的动作
     */
    void confirm(String title, String message, Runnable onYes);
}
