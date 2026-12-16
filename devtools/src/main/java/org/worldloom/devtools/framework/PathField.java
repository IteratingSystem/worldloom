package org.worldloom.devtools.framework;

import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.utils.Array;
import com.kotcrab.vis.ui.widget.VisLabel;
import com.kotcrab.vis.ui.widget.VisTable;
import com.kotcrab.vis.ui.widget.VisTextButton;
import com.kotcrab.vis.ui.widget.VisTextField;
import com.kotcrab.vis.ui.widget.file.FileChooser;
import com.kotcrab.vis.ui.widget.file.FileChooserAdapter;
import java.nio.file.Path;

/** “标签 + 路径输入框 + 浏览按钮”的一行路径选择控件，默认值由调用方给出。 */
public final class PathField extends VisTable {
    private final VisTextField field = new VisTextField();

    /**
     * 创建路径行。
     *
     * @param context   框架上下文，用来挂载文件选择器
     * @param label     行标签
     * @param directory 为 true 时选择目录，否则选择文件
     * @param value     默认路径
     */
    public PathField(DevToolContext context, String label, boolean directory, Path value) {
        field.setOnlyFontChars(false);
        field.setText(value == null ? "" : value.toString());
        VisTextButton browse = new VisTextButton("浏览…");
        browse.addListener(new com.badlogic.gdx.scenes.scene2d.utils.ChangeListener() {
            /**
             * 点击浏览时打开文件选择器，选中后回填输入框。
             *
             * @param event 事件
             * @param actor 触发控件
             */
            @Override
            public void changed(ChangeEvent event, com.badlogic.gdx.scenes.scene2d.Actor actor) {
                FileChooser chooser = new FileChooser(FileChooser.Mode.OPEN);
                try {
                    Path start = path().toAbsolutePath();
                    if (!java.nio.file.Files.isDirectory(start)) start = start.getParent();
                    if (start != null && java.nio.file.Files.isDirectory(start))
                        chooser.setDirectory(new FileHandle(start.toFile()));
                } catch (java.nio.file.InvalidPathException ignored) { /* 允许用户用浏览器纠正输入。 */ }
                chooser.setSelectionMode(directory ? FileChooser.SelectionMode.DIRECTORIES : FileChooser.SelectionMode.FILES);
                chooser.setListener(new FileChooserAdapter() {
                    /**
                     * 选中后写回路径。
                     *
                     * @param files 选中的文件
                     */
                    @Override
                    public void selected(Array<FileHandle> files) {
                        field.setText(files.first().file().getAbsolutePath());
                    }
                });
                context.stage().addActor(chooser.fadeIn());
            }
        });
        add(new VisLabel(label)).width(140).left();
        add(field).growX().padRight(6);
        add(browse);
    }

    /**
     * 当前输入的路径。
     *
     * @return 路径；输入为空时返回空路径
     */
    public Path path() {
        return Path.of(field.getText().strip());
    }
}
