package org.worldloom.devtools.i18n;

import com.badlogic.gdx.scenes.scene2d.Actor;
import com.kotcrab.vis.ui.widget.VisLabel;
import org.worldloom.devtools.framework.DevTool;
import org.worldloom.devtools.framework.DevToolContext;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;

/** 多语言维护工具：按 key 对齐多份 .properties，同步编辑所有语言，保存前按 key 预览差异。文件与排版规则由构造参数决定。 */
public final class I18nTool implements DevTool {
    private final List<Path> files;
    private final Comparator<String> keyOrder;
    private final Pattern keyPattern;

    /**
     * 创建工具。
     *
     * @param files      语言文件，第一个为参照语言
     * @param keyOrder   保存时组内 key 的排序规则
     * @param keyPattern 合法 key 的格式
     */
    public I18nTool(List<Path> files, Comparator<String> keyOrder, Pattern keyPattern) {
        this.files = List.copyOf(files);
        this.keyOrder = keyOrder;
        this.keyPattern = keyPattern;
    }

    /**
     * 分类名。
     *
     * @return 多语言
     */
    @Override
    public String category() {
        return "多语言";
    }

    /**
     * 页标题。
     *
     * @return 键值维护
     */
    @Override
    public String title() {
        return "键值维护";
    }

    /**
     * 构建页面；语言文件读取失败时返回错误提示而不是抛出。
     *
     * @param context 框架上下文
     * @return 页面根控件
     */
    @Override
    public Actor createPage(DevToolContext context) {
        try {
            return new I18nPage(context, files, keyOrder, keyPattern);
        } catch (IOException e) {
            return new VisLabel("载入语言文件失败：" + e.getMessage());
        }
    }
}
