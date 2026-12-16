package org.worldloom.devtools.framework;

import com.kotcrab.vis.ui.widget.VisLabel;
import com.kotcrab.vis.ui.widget.VisScrollPane;
import com.kotcrab.vis.ui.widget.VisTable;

/** 只读滚动日志区，用来展示工具运行输出。 */
public final class LogPane extends VisTable {
    private final VisLabel label = new VisLabel("", "small");
    private final VisScrollPane scroll;

    /** 创建空日志区。 */
    public LogPane() {
        label.setWrap(true);
        VisTable inner = new VisTable();
        inner.add(label).growX().top().left().pad(4);
        scroll = new VisScrollPane(inner);
        scroll.setFadeScrollBars(false);
        add(scroll).grow();
    }

    /**
     * 替换日志内容并滚到末尾。
     *
     * @param text 新内容
     */
    public void setText(String text) {
        label.setText(text);
        scroll.layout();
        scroll.setScrollPercentY(1f);
    }
}
