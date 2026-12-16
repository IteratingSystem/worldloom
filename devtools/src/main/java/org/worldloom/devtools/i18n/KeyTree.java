package org.worldloom.devtools.i18n;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.scenes.scene2d.ui.Tree;
import com.kotcrab.vis.ui.widget.VisLabel;
import com.kotcrab.vis.ui.widget.VisTree;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * 以 key 中的 "." 作为层级的树控件：每个前缀一个节点，节点值是完整前缀，
 * 颜色表示相对基线的状态（新增绿、修改黄、删除红、有问题橙）。只负责展示，不修改模型。
 */
final class KeyTree extends VisTree<KeyTree.Node, String> {
    private static final Color ADDED = new Color(0.55f, 0.9f, 0.55f, 1f);
    private static final Color MODIFIED = new Color(1f, 0.9f, 0.4f, 1f);
    private static final Color DELETED = new Color(1f, 0.45f, 0.45f, 1f);
    private static final Color PROBLEM = new Color(1f, 0.65f, 0.3f, 1f);
    private static final Color CHANGED_PARENT = new Color(0.85f, 0.8f, 0.55f, 1f);

    /** 树节点，值为完整前缀（叶子是完整 key），文字只显示最后一段。 */
    static final class Node extends Tree.Node<Node, String, VisLabel> {
        /**
         * 创建节点。
         *
         * @param prefix  完整前缀
         * @param segment 显示的最后一段
         */
        Node(String prefix, String segment) {
            super(new VisLabel(segment));
            setValue(prefix);
        }
    }

    private final Map<String, Node> nodes = new HashMap<>();

    /**
     * 按过滤条件重建整棵树，尽量保持原有的展开状态。
     *
     * @param set       模型
     * @param filter    key 是否显示
     * @param expandAll 为 true 时全部展开（过滤时便于看到命中项）
     */
    void rebuild(BundleSet set, Predicate<String> filter, boolean expandAll) {
        Set<String> expanded = new HashSet<>();
        nodes.forEach((prefix, node) -> {
            if (node.isExpanded()) expanded.add(prefix);
        });
        String selected = selectedPrefix();
        clearChildren();
        nodes.clear();
        for (String key : set.allKeys()) {
            if (!filter.test(key)) continue;
            String[] parts = key.split("\\.");
            Node parent = null;
            StringBuilder prefix = new StringBuilder();
            for (int i = 0; i < parts.length; i++) {
                if (i > 0) prefix.append('.');
                prefix.append(parts[i]);
                String path = prefix.toString();
                Node node = nodes.get(path);
                if (node == null) {
                    node = new Node(path, parts[i]);
                    nodes.put(path, node);
                    if (parent == null) add(node);
                    else parent.add(node);
                }
                parent = node;
            }
        }
        nodes.forEach((prefix, node) -> node.setExpanded(expandAll || expanded.contains(prefix)));
        recolor(set);
        if (selected != null) select(selected);
    }

    /**
     * 按当前模型状态重新着色，不改变树结构。
     *
     * @param set 模型
     */
    void recolor(BundleSet set) {
        Map<String, Color> colors = new HashMap<>();
        for (String key : set.allKeys()) {
            BundleSet.Kind kind = set.status(key);
            Color own = null;
            if (kind != null) {
                own = kind == BundleSet.Kind.ADDED ? ADDED : kind == BundleSet.Kind.DELETED ? DELETED : MODIFIED;
            } else if (!set.issues(key).isEmpty()) {
                own = PROBLEM;
            }
            if (own == null) continue;
            colors.put(key, own);
            for (int dot = key.lastIndexOf('.'); dot > 0; dot = key.lastIndexOf('.', dot - 1)) {
                colors.putIfAbsent(key.substring(0, dot), kind != null ? CHANGED_PARENT : PROBLEM);
            }
        }
        nodes.forEach((prefix, node) -> node.getActor().setColor(colors.getOrDefault(prefix, Color.WHITE)));
    }

    /**
     * 当前选中节点的完整前缀。
     *
     * @return 前缀；没有选中时为 null
     */
    String selectedPrefix() {
        Node node = getSelection().getLastSelected();
        return node == null ? null : node.getValue();
    }

    /**
     * 选中并展开到指定前缀；节点不存在时清空选择。
     *
     * @param prefix 完整前缀
     */
    void select(String prefix) {
        Node node = nodes.get(prefix);
        if (node == null) {
            getSelection().clear();
            return;
        }
        node.expandTo();
        getSelection().set(node);
    }
}
