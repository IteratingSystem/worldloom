package org.worldloom.devtools.config;

import com.badlogic.gdx.scenes.scene2d.*;
import com.badlogic.gdx.scenes.scene2d.utils.*;
import com.kotcrab.vis.ui.widget.*;
import org.worldloom.devtools.config.ConfigFiles.*;
import org.worldloom.devtools.framework.*;
import java.util.List;
import java.util.Locale;

/** 配置中心。文件用途和读取点来自项目说明表，嵌套字段根据实际文本生成。 */
public final class ConfigTool implements DevTool {
    private final ConfigFiles files;
    private DevToolContext context;
    private VisList<Entry> index;
    private VisList<Field> fields;
    private VisTextField search, filter, path;
    private VisTextArea editor;
    private VisLabel heading, help;
    private List<Entry> entries = List.of();
    private List<Field> rows = List.of();
    private Document doc;
    private String inspected;

    /** 将配置范围与显示界面分离。 */
    public ConfigTool(ConfigFiles files) { this.files = files; }
    /** 顶层分类。 */
    @Override public String category() { return "配置中心"; }
    /** 子页名称。 */
    @Override public String title() { return "文件与字段"; }

    /** 左侧筛选文件，中间查看键值，右侧编辑完整原文。 */
    @Override public Actor createPage(DevToolContext context) {
        this.context = context;
        index = new VisList<>();
        fields = new VisList<>();
        search = input("筛选路径、用途、读取位置");
        filter = input("筛选字段、值、说明");
        path = input("新文件相对路径，例如 data/example.json");
        editor = new VisTextArea();
        editor.setOnlyFontChars(false);
        editor.setProgrammaticChangeEvents(false);
        heading = new VisLabel("选择一个配置文件");
        heading.setWrap(true);
        help = new VisLabel("");
        help.setWrap(true);
        var left = new VisTable();
        left.add(search).growX().row();
        left.add(new VisScrollPane(index)).grow().minSize(0).padTop(6).row();
        var middle = new VisTable();
        middle.add(filter).growX().row();
        middle.add(new VisScrollPane(fields)).grow().minSize(0).padTop(6).row();
        middle.add(help).growX().height(84).padTop(5);
        var split = new VisSplitPane(middle, editor, false);
        split.setSplitAmount(.37f);
        var main = new VisSplitPane(left, split, false);
        main.setSplitAmount(.23f);
        var page = new VisTable();
        page.defaults().pad(5);
        var actions = new VisTable();
        actions.defaults().padRight(6);
        actions.add(button("刷新目录", this::refresh));
        actions.add(button("维护说明", () -> open("@guide.properties",false)));
        actions.add(path).growX().minWidth(90);
        actions.add(button("新建", () -> open(path.getText().strip(),true)));
        actions.add(button("重新加载", () -> { if (doc != null) open(doc.entry().path(),false); }));
        actions.add(button("校验并刷新字段", this::inspect));
        actions.add(button("保存", this::save));
        page.add(actions).growX().row();
        page.add(heading).growX().height(64).row();
        page.add(main).grow().minSize(0).row();
        search.addListener(change(this::listFiles));
        filter.addListener(change(this::listFields));
        index.addListener(click(() -> {
            Entry entry = index.getSelected();
            if (entry != null && (doc == null || !doc.entry().path().equals(entry.path()))) open(entry.path(),false);
        }));
        fields.addListener(click(this::select));
        refresh();
        if (!entries.isEmpty()) open(entries.get(0).path(),false);
        return page;
    }

    /** 搜索框允许输入中文。 */
    private static VisTextField input(String hint) {
        var box = new VisTextField();
        box.setOnlyFontChars(false);
        box.setMessageText(hint);
        return box;
    }

    /** 响应输入变化。 */
    private static ChangeListener change(Runnable task) {
        return new ChangeListener() {
            /** 刷新筛选。 */
            @Override public void changed(ChangeEvent event, Actor actor) { task.run(); }
        };
    }

    /** 显式点击才切换文件，筛选列表重建不丢弃草稿。 */
    private static ClickListener click(Runnable task) {
        return new ClickListener() {
            /** 执行列表选择。 */
            @Override public void clicked(InputEvent event, float x, float y) { task.run(); }
        };
    }

    /** 创建工具栏命令。 */
    private static VisTextButton button(String label, Runnable task) {
        var button = new VisTextButton(label);
        button.addListener(change(task));
        return button;
    }

    /** 只重新扫描目录和说明，不覆盖编辑区。 */
    private void refresh() {
        try { entries = files.scan(); listFiles(); }
        catch (Exception error) { context.alert("目录读取失败", error.toString()); }
    }

    /** 同时匹配路径、用途与代码位置。 */
    private void listFiles() {
        String query = search.getText().toLowerCase(Locale.ROOT);
        index.setItems(entries.stream().filter(e -> (e.path()+e.purpose()+e.usage()).toLowerCase(Locale.ROOT)
            .contains(query)).toArray(Entry[]::new));
        if (doc != null) index.setSelected(doc.entry());
    }

    /** 根据键、值或说明过滤数组和嵌套字段。 */
    private void listFields() {
        String query = filter.getText().toLowerCase(Locale.ROOT);
        fields.setItems(rows.stream().filter(f -> (f.path()+f.value()+f.description()).toLowerCase(Locale.ROOT)
            .contains(query)).toArray(Field[]::new));
    }

    /** 选中实际值以便直接覆盖，编辑后需重新校验位置。 */
    private void select() {
        Field field = fields.getSelected();
        if (field == null) return;
        help.setText(field.path()+"\n"+field.description() + (field.offset() < 0 ? "\n请在右侧原文编辑。" : ""));
        if (!editor.getText().equals(inspected)) { context.toast("内容已修改，请先校验并刷新字段"); return; }
        if (field.offset() >= 0) {
            context.stage().setKeyboardFocus(editor);
            editor.setSelection(field.offset(),field.end());
        }
    }

    /** 只有用户明确允许才放弃未保存的修改。 */
    private void open(String name, boolean create) {
        Runnable action = () -> {
            try {
                var next = files.open(name,create);
                doc = next;
                String text = create && name.toLowerCase(Locale.ROOT).endsWith(".json") ? "{\n}" : doc.text();
                editor.setText(text);
                editor.setDisabled(!editor.getText().equals(text));
                if (editor.isDisabled()) context.alert("只读", "文本含编辑器不能保留的字符，为避免丢失内容已禁用保存。");
                editor.setCursorPosition(0);
                heading.setText(doc.entry().path()+"    "+doc.entry().purpose()+"\n"+doc.entry().usage());
                filter.setText("");
                inspect();
            } catch (Exception error) { context.alert("打开失败",error.toString()); }
        };
        if (doc != null && (doc.original()==null || !editor.getText().equals(doc.text())))
            context.confirm("有未保存的内容","切换文件会放弃当前编辑，是否继续？",action);
        else action.run();
    }

    /** 原文无效时仍允许继续修复，并清空旧索引。 */
    private void inspect() {
        if (doc == null) return;
        inspected = editor.getText();
        try {
            rows = files.inspect(doc.entry().path(),inspected);
            help.setText("语法通过，共 "+rows.size()+" 个值。修改后请刷新字段。");
        } catch (Exception error) {
            rows = List.of();
            help.setText("语法错误");
            context.alert("配置校验失败", error.toString());
        }
        listFields();
    }

    /** 显示实际目标，避免用户通过筛选后误写另一个文件。 */
    private void save() {
        if (doc == null) return;
        if (editor.isDisabled()) return;
        String name = doc.entry().path();
        context.confirm("保存配置","写入 "+name+"？", () -> {
            try {
                doc = files.save(doc,editor.getText());
                refresh();
                inspect();
                context.toast("已保存 "+name);
            } catch (Exception error) { context.alert("保存失败",error.toString()); }
        });
    }
}
