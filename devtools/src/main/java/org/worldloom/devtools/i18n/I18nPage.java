package org.worldloom.devtools.i18n;

import com.badlogic.gdx.scenes.scene2d.Actor;
import com.badlogic.gdx.scenes.scene2d.utils.ChangeListener;
import com.badlogic.gdx.scenes.scene2d.ui.Table;
import com.kotcrab.vis.ui.widget.VisCheckBox;
import com.kotcrab.vis.ui.widget.VisDialog;
import com.kotcrab.vis.ui.widget.VisLabel;
import com.kotcrab.vis.ui.widget.VisScrollPane;
import com.kotcrab.vis.ui.widget.VisSplitPane;
import com.kotcrab.vis.ui.widget.VisTable;
import com.kotcrab.vis.ui.widget.VisTextArea;
import com.kotcrab.vis.ui.widget.VisTextButton;
import com.kotcrab.vis.ui.widget.VisTextField;
import org.worldloom.devtools.framework.DevToolContext;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 多语言维护页：左侧按 "." 分层的 key 树（可过滤），右侧同时编辑该 key 在所有语言下的值，
 * 工具栏提供新增、重命名（含整组）、删除、还原、保存（先预览差异）与重新载入。
 * 所有数据逻辑在 {@link BundleSet}，这里只做界面与事件接线。
 */
final class I18nPage extends VisTable {
    private final DevToolContext context;
    private final List<Path> files;
    private final Comparator<String> keyOrder;
    private final Pattern keyPattern;
    private BundleSet set;

    private final KeyTree tree = new KeyTree();
    private final VisTextField filter = new VisTextField();
    private final VisCheckBox onlyChanged = new VisCheckBox(" 仅看有改动");
    private final VisCheckBox onlyProblems = new VisCheckBox(" 仅看有问题");
    private final VisLabel summary = new VisLabel();
    private final VisLabel header = new VisLabel();
    private final VisLabel issueLabel = new VisLabel();
    private final List<VisTextArea> editors = new ArrayList<>();
    private String currentKey;
    private boolean loading;

    /**
     * 创建页面并载入语言文件。
     *
     * @param context    框架上下文
     * @param files      语言文件，第一个为参照语言
     * @param keyOrder   保存时组内 key 的排序规则
     * @param keyPattern 合法 key 的格式，新增/重命名时校验
     * @throws IOException 语言文件读取失败时抛出
     */
    I18nPage(DevToolContext context, List<Path> files, Comparator<String> keyOrder, Pattern keyPattern) throws IOException {
        this.context = context;
        this.files = files;
        this.keyOrder = keyOrder;
        this.keyPattern = keyPattern;
        this.set = BundleSet.load(files);
        build();
        refreshAll();
    }

    /** 搭建控件并接线事件。 */
    private void build() {
        filter.setOnlyFontChars(false);
        filter.setMessageText("过滤：key 或任意语言的文字");
        ChangeListener refilter = new ChangeListener() {
            /**
             * 过滤条件变化时重建树。
             *
             * @param event 事件
             * @param actor 触发控件
             */
            @Override
            public void changed(ChangeEvent event, Actor actor) {
                refreshTree();
            }
        };
        filter.addListener(refilter);
        onlyChanged.addListener(refilter);
        onlyProblems.addListener(refilter);
        tree.addListener(new ChangeListener() {
            /**
             * 选中节点变化时载入右侧编辑区。
             *
             * @param event 事件
             * @param actor 触发控件
             */
            @Override
            public void changed(ChangeEvent event, Actor actor) {
                showSelection();
            }
        });

        VisTable toolbar = new VisTable();
        toolbar.defaults().padRight(6);
        toolbar.add(button("新增键", this::addDialog));
        toolbar.add(button("重命名", this::renameDialog));
        toolbar.add(button("删除", this::deleteSelected));
        toolbar.add(button("还原", this::revertSelected));
        toolbar.add(button("保存…", this::saveDialog));
        toolbar.add(button("重新载入", this::reload));
        toolbar.add(summary).padLeft(12).expandX().left();

        VisTable filters = new VisTable();
        filters.add(onlyChanged).padRight(8);
        filters.add(onlyProblems);
        VisTable left = new VisTable();
        left.add(filter).growX().row();
        left.add(filters).left().padTop(4).row();
        VisScrollPane treeScroll = new VisScrollPane(tree);
        treeScroll.setFadeScrollBars(false);
        left.add(treeScroll).grow().padTop(4);

        VisTable editorTable = new VisTable();
        List<String> names = set.locales();
        for (int i = 0; i < names.size(); i++) {
            VisTextArea area = new VisTextArea();
            area.setOnlyFontChars(false);
            area.setPrefRows(3);
            area.setTextFieldFilter((field, c) -> c != '\n' && c != '\r');
            int index = i;
            area.addListener(new ChangeListener() {
                /**
                 * 编辑某语言的值，立即写入模型并刷新着色与提示。
                 *
                 * @param event 事件
                 * @param actor 触发控件
                 */
                @Override
                public void changed(ChangeEvent event, Actor actor) {
                    onEdit(index, area.getText());
                }
            });
            editors.add(area);
            editorTable.add(new VisLabel(names.get(i))).left().row();
            editorTable.add(area).growX().padBottom(8).row();
        }
        issueLabel.setWrap(true);
        VisTable right = new VisTable();
        right.add(header).left().growX().row();
        right.add(editorTable).growX().top().padTop(6).row();
        right.add(issueLabel).growX().top().left().padTop(4).row();
        right.add().grow();

        VisSplitPane split = new VisSplitPane(left, right, false);
        split.setSplitAmount(0.38f);
        add(toolbar).growX().padBottom(6).row();
        add(split).grow();
    }

    /**
     * 创建工具栏按钮。
     *
     * @param text   文字
     * @param action 点击动作
     * @return 按钮
     */
    private VisTextButton button(String text, Runnable action) {
        VisTextButton button = new VisTextButton(text);
        button.addListener(new ChangeListener() {
            /**
             * 点击时执行动作。
             *
             * @param event 事件
             * @param actor 触发控件
             */
            @Override
            public void changed(ChangeEvent event, Actor actor) {
                action.run();
            }
        });
        return button;
    }

    /**
     * 某个 key 当前的问题列表；已删除的 key 不报问题。
     *
     * @param key 完整 key
     * @return 问题描述
     */
    private List<String> problems(String key) {
        return set.status(key) == BundleSet.Kind.DELETED ? List.of() : set.issues(key);
    }

    /**
     * 判断 key 是否通过当前过滤条件（文字过滤、仅改动、仅问题）。
     *
     * @param key 完整 key
     * @return 应显示返回 true
     */
    private boolean matches(String key) {
        String query = filter.getText().strip().toLowerCase();
        if (!query.isEmpty()) {
            boolean hit = key.toLowerCase().contains(query);
            for (int i = 0; i < files.size() && !hit; i++) {
                String value = set.get(key, i);
                hit = value != null && value.toLowerCase().contains(query);
            }
            if (!hit) return false;
        }
        if (onlyChanged.isChecked() && set.status(key) == null) return false;
        return !onlyProblems.isChecked() || !problems(key).isEmpty();
    }

    /** 按过滤条件重建树；有过滤条件时全部展开。 */
    private void refreshTree() {
        boolean filtering = !filter.getText().isBlank() || onlyChanged.isChecked() || onlyProblems.isChecked();
        tree.rebuild(set, this::matches, filtering);
    }

    /** 重建树、刷新编辑区与摘要。 */
    private void refreshAll() {
        refreshTree();
        showSelection();
    }

    /** 刷新顶部摘要：改动的 key 数与有问题的 key 数。 */
    private void refreshSummary() {
        int changed = 0;
        int problem = 0;
        for (String key : set.allKeys()) {
            if (set.status(key) != null) changed++;
            if (!problems(key).isEmpty()) problem++;
        }
        summary.setText("改动 " + changed + " 个键，有问题 " + problem + " 个键" + (set.warnings().isEmpty() ? "" : "，载入警告 " + set.warnings().size() + " 条"));
    }

    /** 按树的当前选中项载入右侧编辑区；选中分组或未选中时编辑区置空禁用。 */
    private void showSelection() {
        String prefix = tree.selectedPrefix();
        boolean isKey = prefix != null && set.allKeys().contains(prefix);
        currentKey = isKey ? prefix : null;
        boolean editable = isKey && set.status(prefix) != BundleSet.Kind.DELETED;
        loading = true;
        for (int i = 0; i < editors.size(); i++) {
            VisTextArea area = editors.get(i);
            String value = isKey ? set.get(prefix, i) : null;
            area.setText(value == null ? "" : value);
            area.setMessageText(isKey ? "（缺少）" : "");
            area.setDisabled(!editable);
        }
        loading = false;
        if (prefix == null) {
            header.setText("从左侧选择一个键或分组");
        } else if (isKey) {
            header.setText(prefix + statusText(set.status(prefix)));
        } else {
            header.setText("分组 " + prefix + "（" + set.keysUnder(prefix).size() + " 个键）  可重命名 / 删除 / 还原");
        }
        refreshIssues();
        refreshSummary();
    }

    /**
     * 状态的中文后缀。
     *
     * @param kind 状态，null 表示无改动
     * @return 带前导空格的文字，无改动为空串
     */
    private static String statusText(BundleSet.Kind kind) {
        if (kind == null) return "";
        return switch (kind) {
            case ADDED -> "  [新增]";
            case MODIFIED -> "  [已修改]";
            case DELETED -> "  [已删除，点还原可恢复]";
        };
    }

    /** 刷新当前 key 的问题提示。 */
    private void refreshIssues() {
        issueLabel.setText(currentKey == null ? "" : String.join("；", problems(currentKey)));
    }

    /**
     * 处理某语言编辑框的内容变化：把换行折成字面量 \n 后写入模型。
     *
     * @param locale 语言下标
     * @param text   编辑框当前文字
     */
    private void onEdit(int locale, String text) {
        if (loading || currentKey == null) return;
        String value = text.replaceAll("\\R", "\\\\n");
        if (value.isEmpty() && set.get(currentKey, locale) == null) return;
        set.set(currentKey, locale, value);
        header.setText(currentKey + statusText(set.status(currentKey)));
        tree.recolor(set);
        refreshIssues();
        refreshSummary();
    }

    /** 新增键对话框：填 key 与各语言的值，新分组需再填分组标题。 */
    private void addDialog() {
        String selected = tree.selectedPrefix();
        VisTextField key = new VisTextField(selected == null ? "" : selected + ".");
        key.setOnlyFontChars(false);
        List<VisTextField> values = new ArrayList<>();
        VisTextField title = new VisTextField();
        title.setOnlyFontChars(false);
        title.setMessageText("仅新分组需要，如 声音");
        VisDialog dialog = new VisDialog("新增键") {
            /**
             * 点击确定时校验并写入；校验失败提示原因并保持对话框打开。
             *
             * @param object 按钮返回值
             */
            @Override
            protected void result(Object object) {
                if (!Boolean.TRUE.equals(object)) return;
                String name = key.getText().strip();
                String error = validateNewKey(name);
                if (error != null) {
                    context.toast(error);
                    cancel();
                    return;
                }
                String[] texts = values.stream().map(VisTextField::getText).toArray(String[]::new);
                set.addKey(name, texts);
                String group = BundleSet.groupOf(name);
                if (!set.hasTitle(group)) set.setTitle(group, title.getText().isBlank() ? group : title.getText().strip());
                refreshAll();
                tree.select(name);
            }
        };
        dialog.setModal(true);
        dialog.closeOnEscape();
        Table content = dialog.getContentTable();
        content.add(new VisLabel("键")).left();
        content.add(key).width(520).row();
        List<String> names = set.locales();
        for (String name : names) {
            VisTextField value = new VisTextField();
            value.setOnlyFontChars(false);
            values.add(value);
            content.add(new VisLabel(name)).left().padTop(4);
            content.add(value).width(520).padTop(4).row();
        }
        content.add(new VisLabel("新分组标题")).left().padTop(4);
        content.add(title).width(520).padTop(4).row();
        content.add(new VisLabel("新增分组后请同步项目的语言检查规则。")).colspan(2).left().padTop(6);
        dialog.button("确定", true);
        dialog.button("取消", false);
        dialog.show(context.stage());
    }

    /**
     * 校验新键。
     *
     * @param name 新键
     * @return 错误说明；合法返回 null
     */
    private String validateNewKey(String name) {
        if (!keyPattern.matcher(name).matches()) return "键格式不合法：" + name;
        if (set.allKeys().contains(name)) return "键已存在（含已删除未保存的，请先还原）：" + name;
        return null;
    }

    /** 重命名对话框：把选中的键或整个分组改成新前缀，所有语言同步，不会修改源码里的引用。 */
    private void renameDialog() {
        String from = tree.selectedPrefix();
        if (from == null) {
            context.toast("请先在左侧选择要重命名的键或分组");
            return;
        }
        VisTextField to = new VisTextField(from);
        to.setOnlyFontChars(false);
        VisDialog dialog = new VisDialog("重命名") {
            /**
             * 点击确定时校验所有目标键并执行改名。
             *
             * @param object 按钮返回值
             */
            @Override
            protected void result(Object object) {
                if (!Boolean.TRUE.equals(object)) return;
                String target = to.getText().strip();
                if (target.equals(from)) return;
                for (String key : set.keysUnder(from)) {
                    String renamed = target + key.substring(from.length());
                    if (!keyPattern.matcher(renamed).matches()) {
                        context.toast("改名后键格式不合法：" + renamed);
                        cancel();
                        return;
                    }
                }
                try {
                    int count = set.renamePrefix(from, target);
                    if (!from.contains(".") && !set.hasTitle(target)) set.setTitle(target, set.titleOf(from));
                    refreshAll();
                    tree.select(target);
                    context.toast("已改名 " + count + " 个键；源码里的引用需自行同步");
                } catch (IllegalStateException e) {
                    context.toast(e.getMessage());
                    cancel();
                }
            }
        };
        dialog.setModal(true);
        dialog.closeOnEscape();
        dialog.getContentTable().add(new VisLabel("原名：" + from)).left().row();
        dialog.getContentTable().add(to).width(520).padTop(4).row();
        dialog.getContentTable().add(new VisLabel("既可改单个键，也可改分组前缀（其下所有子键同步改）。")).left().padTop(6);
        dialog.button("确定", true);
        dialog.button("取消", false);
        dialog.show(context.stage());
    }

    /** 删除选中的键或整个分组（所有语言），需确认；保存前随时可还原。 */
    private void deleteSelected() {
        String prefix = tree.selectedPrefix();
        if (prefix == null) {
            context.toast("请先在左侧选择要删除的键或分组");
            return;
        }
        List<String> keys = set.keysUnder(prefix);
        context.confirm("确认删除", "删除 " + prefix + " 及其下共 " + keys.size() + " 个键（所有语言）？\n保存前可用“还原”恢复。", () -> {
            for (String key : keys) set.removeKey(key);
            refreshAll();
        });
    }

    /** 把选中的键或分组还原到上次保存/载入的状态。 */
    private void revertSelected() {
        String prefix = tree.selectedPrefix();
        if (prefix == null) {
            context.toast("请先在左侧选择要还原的键或分组");
            return;
        }
        for (String key : set.keysUnder(prefix)) set.revert(key);
        refreshAll();
    }

    /** 保存前预览：列出新分组、问题与完整差异，确认后写回三份文件。 */
    private void saveDialog() {
        if (!set.dirty()) {
            context.toast("没有改动");
            return;
        }
        StringBuilder warn = new StringBuilder();
        for (String key : set.allKeys()) {
            if (set.status(key) == null || set.status(key) == BundleSet.Kind.DELETED) continue;
            if (!keyPattern.matcher(key).matches()) warn.append("键格式不合法：").append(key).append('\n');
            for (String issue : problems(key)) warn.append(key).append("：").append(issue).append('\n');
        }
        for (String group : set.groups()) {
            if (!set.hasTitle(group)) warn.append("新分组 ").append(group).append("：标题 ").append(set.titleOf(group)).append("\n");
        }
        String text = (warn.length() > 0 ? "【需要注意】\n" + warn + "\n" : "") + "【变更】\n" + DiffText.format(set);
        VisLabel label = new VisLabel(text, "small");
        VisTable inner = new VisTable();
        inner.add(label).top().left().pad(4);
        VisScrollPane scroll = new VisScrollPane(inner);
        scroll.setFadeScrollBars(false);
        VisDialog dialog = new VisDialog("保存预览（按 key 对比）") {
            /**
             * 确认后写回文件。
             *
             * @param object 按钮返回值
             */
            @Override
            protected void result(Object object) {
                if (!Boolean.TRUE.equals(object)) return;
                try {
                    set.save(keyOrder);
                    refreshAll();
                    context.toast("已保存，请运行项目的语言检查");
                } catch (IOException e) {
                    context.alert("保存失败", e.getMessage());
                }
            }
        };
        dialog.setModal(true);
        dialog.closeOnEscape();
        dialog.getContentTable().add(scroll).size(960, 520);
        dialog.button("保存", true);
        dialog.button("取消", false);
        dialog.show(context.stage());
    }

    /** 重新读取语言文件，丢弃未保存的改动（有改动时先确认）。 */
    private void reload() {
        Runnable doReload = () -> {
            try {
                set = BundleSet.load(files);
                refreshAll();
                context.toast("已重新载入");
            } catch (IOException e) {
                context.alert("载入失败", e.getMessage());
            }
        };
        if (set.dirty()) context.confirm("放弃改动", "有未保存的改动，重新载入将丢弃它们。继续？", doReload);
        else doReload.run();
    }
}
