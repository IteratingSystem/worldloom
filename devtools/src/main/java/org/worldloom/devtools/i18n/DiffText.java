package org.worldloom.devtools.i18n;

import java.util.List;

/** 把 {@link BundleSet} 的变更渲染成类似 git diff 的文本，按 key 分块，同一个 key 的各语言放在一起。 */
public final class DiffText {
    private DiffText() { }

    /**
     * 渲染变更。格式：每个 key 一行 "+ 新增 / ~ 修改 / - 删除 key"，其下缩进列出各语言的前后值。
     *
     * @param set 已有变更的模型
     * @return 多行文本；没有变更时为空串
     */
    public static String format(BundleSet set) {
        List<String> names = set.locales();
        StringBuilder sb = new StringBuilder();
        String current = null;
        for (BundleSet.Diff d : set.diff()) {
            if (!d.key().equals(current)) {
                current = d.key();
                BundleSet.Kind kind = set.status(current);
                String mark = kind == BundleSet.Kind.ADDED ? "+" : kind == BundleSet.Kind.DELETED ? "-" : "~";
                sb.append(mark).append(' ').append(current).append('\n');
            }
            String name = names.get(d.locale());
            switch (d.kind()) {
                case ADDED -> sb.append("    ").append(name).append("  + ").append(d.after()).append('\n');
                case DELETED -> sb.append("    ").append(name).append("  - ").append(d.before()).append('\n');
                case MODIFIED -> sb.append("    ").append(name).append("  ").append(d.before()).append("  =>  ").append(d.after()).append('\n');
            }
        }
        return sb.toString();
    }
}
