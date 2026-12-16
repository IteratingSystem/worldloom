package org.worldloom.devtools.i18n;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 一组 .properties 多语言文件（如默认、中文、英文）的内存模型，按 key 对齐，不依赖任何界面类。
 * 值保持文件里的原样文本（含字面量 \n、{0} 占位符），不做转义解析；key 里的 "." 表示分组层级。
 * 载入时记录一份基线，用来按 key 做“类似 git”的新增/修改/删除对比，并支持保存前预览变更。
 */
public final class BundleSet {
    /** 单个 key 在某个语言上的变更类型。 */
    public enum Kind { ADDED, MODIFIED, DELETED }

    /**
     * 一条变更：某个 key 在某个语言文件里相对基线的变化。
     *
     * @param key    完整 key
     * @param kind   变更类型
     * @param locale 语言下标（对应 {@link #locales()}）
     * @param before 基线值，新增时为 null
     * @param after  当前值，删除时为 null
     */
    public record Diff(String key, Kind kind, int locale, String before, String after) { }

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\d+\\}");

    private final List<Path> files;
    private final List<TreeMap<String, String>> values = new ArrayList<>();
    private final List<Map<String, String>> baseline = new ArrayList<>();
    private final Map<String, String> groupTitles = new LinkedHashMap<>();
    private final List<String> warnings = new ArrayList<>();
    private String header = "";
    private String lineBreak = "\r\n";

    /**
     * 私有构造，使用 {@link #load(List)} 创建。
     *
     * @param files 语言文件，第一个作为默认/参照语言
     */
    private BundleSet(List<Path> files) {
        this.files = List.copyOf(files);
    }

    /**
     * 读取一组语言文件。第一行 # 注释保留为文件头，空行后的 "# 标题" 注释记为紧随其后 key 所在分组的标题。
     * 格式不合规的行（没有等号）与重复 key 记入 {@link #warnings()}，重复时以后出现的为准。
     *
     * @param files 语言文件路径，第一个作为参照语言（占位符对比、分组标题以它为准）
     * @return 已载入的模型，基线等于文件当前内容
     * @throws IOException 读取失败时抛出
     */
    public static BundleSet load(List<Path> files) throws IOException {
        BundleSet set = new BundleSet(files);
        for (int i = 0; i < files.size(); i++) {
            set.parse(i, Files.readString(files.get(i), StandardCharsets.UTF_8));
        }
        for (TreeMap<String, String> map : set.values) set.baseline.add(new TreeMap<>(map));
        return set;
    }

    /**
     * 解析一个文件的文本到第 index 个语言。
     *
     * @param index 语言下标
     * @param text  文件全文
     */
    private void parse(int index, String text) {
        if (index == 0) lineBreak = text.contains("\r\n") ? "\r\n" : "\n";
        TreeMap<String, String> map = new TreeMap<>();
        values.add(map);
        String name = files.get(index).getFileName().toString();
        String pendingTitle = null;
        boolean first = true;
        int number = 0;
        for (String line : text.split("\r?\n", -1)) {
            number++;
            if (first) {
                first = false;
                if (line.startsWith("#")) {
                    if (index == 0) header = line;
                    continue;
                }
            }
            if (line.isBlank()) continue;
            if (line.startsWith("#")) {
                pendingTitle = line.substring(1).strip();
                continue;
            }
            int eq = line.indexOf('=');
            if (eq <= 0) {
                warnings.add(name + ":" + number + " 无法识别的行，已忽略：" + line);
                continue;
            }
            String key = line.substring(0, eq);
            if (map.containsKey(key)) warnings.add(name + ":" + number + " 重复键，以后者为准：" + key);
            map.put(key, line.substring(eq + 1));
            if (pendingTitle != null) {
                groupTitles.putIfAbsent(groupOf(key), pendingTitle);
                pendingTitle = null;
            }
        }
    }

    /**
     * 取 key 所属分组，即第一个 "." 之前的部分；没有 "." 时分组就是 key 本身。
     *
     * @param key 完整 key
     * @return 顶层分组名
     */
    public static String groupOf(String key) {
        int dot = key.indexOf('.');
        return dot < 0 ? key : key.substring(0, dot);
    }

    /**
     * 各语言文件的文件名，顺序即列顺序。
     *
     * @return 文件名列表
     */
    public List<String> locales() {
        return files.stream().map(p -> p.getFileName().toString()).toList();
    }

    /**
     * 载入时发现的格式问题（无法识别的行、重复键）。
     *
     * @return 警告文本，只读
     */
    public List<String> warnings() {
        return List.copyOf(warnings);
    }

    /**
     * 当前所有语言 key 的并集，按字典序。
     *
     * @return 新的有序集合
     */
    public TreeSet<String> keys() {
        TreeSet<String> all = new TreeSet<>();
        for (TreeMap<String, String> map : values) all.addAll(map.keySet());
        return all;
    }

    /**
     * 当前与基线 key 的并集，即包含已删除但尚未保存的 key，用来在界面里展示删除项。
     *
     * @return 新的有序集合
     */
    public TreeSet<String> allKeys() {
        TreeSet<String> all = keys();
        for (Map<String, String> map : baseline) all.addAll(map.keySet());
        return all;
    }

    /**
     * 列出 prefix 本身及其所有子 key（含已删除未保存的）。
     *
     * @param prefix key 或分组前缀
     * @return 有序列表
     */
    public List<String> keysUnder(String prefix) {
        return allKeys().stream().filter(k -> k.equals(prefix) || k.startsWith(prefix + ".")).toList();
    }

    /**
     * 当前存在的顶层分组名。
     *
     * @return 有序集合
     */
    public TreeSet<String> groups() {
        TreeSet<String> groups = new TreeSet<>();
        for (String key : keys()) groups.add(groupOf(key));
        return groups;
    }

    /**
     * 读取某语言下的值。
     *
     * @param key    完整 key
     * @param locale 语言下标
     * @return 值；该语言没有此 key 时为 null
     */
    public String get(String key, int locale) {
        return values.get(locale).get(key);
    }

    /**
     * 设置某语言下的值。
     *
     * @param key    完整 key
     * @param locale 语言下标
     * @param value  新值；null 表示从该语言删除此 key
     */
    public void set(String key, int locale, String value) {
        if (value == null) values.get(locale).remove(key);
        else values.get(locale).put(key, value);
    }

    /**
     * 同步新增一个 key：每个语言都写入对应值（缺省空串），保证各语言键集一致。
     *
     * @param key       完整 key，不能已存在
     * @param perLocale 各语言的值，不足的语言补空串
     * @throws IllegalStateException key 已存在时抛出
     */
    public void addKey(String key, String... perLocale) {
        if (keys().contains(key)) throw new IllegalStateException("键已存在：" + key);
        for (int i = 0; i < values.size(); i++) set(key, i, i < perLocale.length && perLocale[i] != null ? perLocale[i] : "");
    }

    /**
     * 同步删除一个 key（所有语言）。
     *
     * @param key 完整 key
     */
    public void removeKey(String key) {
        for (int i = 0; i < values.size(); i++) set(key, i, null);
    }

    /**
     * 同步重命名：把 from 本身及所有以 "from." 开头的子 key 一起改成 to 前缀，所有语言同时生效。
     * 因此既能改单个叶子，也能整体改分组名。
     *
     * @param from 旧 key 或分组前缀
     * @param to   新 key 或分组前缀，改名后不能与现有 key 冲突
     * @return 被改名的 key 个数
     * @throws IllegalStateException 找不到 from，或改名后会覆盖已有 key 时抛出
     */
    public int renamePrefix(String from, String to) {
        Set<String> moved = new LinkedHashSet<>();
        for (String key : keys()) if (key.equals(from) || key.startsWith(from + ".")) moved.add(key);
        if (moved.isEmpty()) throw new IllegalStateException("找不到键或分组：" + from);
        Set<String> rest = keys();
        rest.removeAll(moved);
        for (String key : moved) {
            String target = to + key.substring(from.length());
            if (rest.contains(target)) throw new IllegalStateException("改名后会覆盖已有键：" + target);
        }
        for (String key : moved) {
            String target = to + key.substring(from.length());
            for (int i = 0; i < values.size(); i++) {
                String value = get(key, i);
                set(key, i, null);
                if (value != null) set(target, i, value);
            }
        }
        return moved.size();
    }

    /**
     * 分组标题：沿用载入时文件里的注释，没有则用分组名本身。
     *
     * @param group 顶层分组名
     * @return 写入文件的 # 标题文本
     */
    public String titleOf(String group) {
        return groupTitles.getOrDefault(group, group);
    }

    /**
     * 判断分组是否在载入的文件里已有标题注释（用来识别新建分组）。
     *
     * @param group 顶层分组名
     * @return 已登记返回 true
     */
    public boolean hasTitle(String group) {
        return groupTitles.containsKey(group);
    }

    /**
     * 设置分组标题，保存时写入该分组上方的 # 注释。
     *
     * @param group 顶层分组名
     * @param title 标题文本
     */
    public void setTitle(String group, String title) {
        groupTitles.put(group, title);
    }

    /**
     * 单个 key 相对基线的整体状态。
     *
     * @param key 完整 key
     * @return ADDED（基线所有语言都没有）、DELETED（现在所有语言都没有）、MODIFIED（任一语言有差异）；无变化为 null
     */
    public Kind status(String key) {
        boolean wasPresent = false;
        boolean isPresent = false;
        boolean changed = false;
        for (int i = 0; i < values.size(); i++) {
            String before = baseline.get(i).get(key);
            String after = values.get(i).get(key);
            wasPresent |= before != null;
            isPresent |= after != null;
            changed |= !java.util.Objects.equals(before, after);
        }
        if (!changed) return null;
        if (!wasPresent) return Kind.ADDED;
        if (!isPresent) return Kind.DELETED;
        return Kind.MODIFIED;
    }

    /**
     * 列出相对基线的全部变更，按 key、语言排序。
     *
     * @return 变更列表，没有变更为空
     */
    public List<Diff> diff() {
        TreeSet<String> all = allKeys();
        List<Diff> diffs = new ArrayList<>();
        for (String key : all) {
            for (int i = 0; i < values.size(); i++) {
                String before = baseline.get(i).get(key);
                String after = values.get(i).get(key);
                if (java.util.Objects.equals(before, after)) continue;
                Kind kind = before == null ? Kind.ADDED : after == null ? Kind.DELETED : Kind.MODIFIED;
                diffs.add(new Diff(key, kind, i, before, after));
            }
        }
        return diffs;
    }

    /**
     * 是否存在未保存的变更。
     *
     * @return 有变更返回 true
     */
    public boolean dirty() {
        return !diff().isEmpty();
    }

    /**
     * 把单个 key（及其所有语言的值）还原到基线，相当于 git checkout 单个键。
     *
     * @param key 完整 key
     */
    public void revert(String key) {
        for (int i = 0; i < values.size(); i++) set(key, i, baseline.get(i).get(key));
    }

    /**
     * 检查单个 key 的一致性问题：缺少某语言、空翻译、占位符与参照语言不一致。
     *
     * @param key 完整 key
     * @return 问题描述列表，没有问题为空
     */
    public List<String> issues(String key) {
        List<String> issues = new ArrayList<>();
        List<String> names = locales();
        String reference = get(key, 0);
        for (int i = 0; i < values.size(); i++) {
            String value = get(key, i);
            if (value == null) {
                issues.add("缺少 " + names.get(i));
            } else if (value.isBlank()) {
                issues.add("空翻译 " + names.get(i));
            } else if (i > 0 && reference != null && !placeholders(value).equals(placeholders(reference))) {
                issues.add("占位符与 " + names.get(0) + " 不一致：" + names.get(i));
            }
        }
        return issues;
    }

    /**
     * 提取并排序文本里的 {0} 式占位符，用于比较。
     *
     * @param text 文本
     * @return 排序后的占位符列表
     */
    private static List<String> placeholders(String text) {
        List<String> found = new ArrayList<>();
        Matcher m = PLACEHOLDER.matcher(text);
        while (m.find()) found.add(m.group());
        found.sort(null);
        return found;
    }

    /**
     * 按项目排版把某个语言渲染成文件文本：文件头、按顶层分组（字典序）输出 "# 标题" 与该组 key=value。
     *
     * @param locale   语言下标
     * @param keyOrder 组内 key 的排序规则
     * @return 完整文件文本，行尾沿用载入时的风格并以换行结束
     */
    public String render(int locale, Comparator<String> keyOrder) {
        TreeMap<String, String> entries = values.get(locale);
        List<String> lines = new ArrayList<>();
        if (!header.isEmpty()) lines.add(header);
        for (String group : groups()) {
            lines.add("");
            lines.add("# " + titleOf(group));
            entries.keySet().stream().filter(k -> groupOf(k).equals(group)).sorted(keyOrder)
                .forEach(k -> lines.add(k + "=" + entries.get(k)));
        }
        return String.join(lineBreak, lines) + lineBreak;
    }

    /**
     * 把当前内容写回所有语言文件（UTF-8），并把基线更新为当前内容。
     *
     * @param keyOrder 组内 key 的排序规则
     * @throws IOException 写入失败时抛出
     */
    public void save(Comparator<String> keyOrder) throws IOException {
        for (int i = 0; i < files.size(); i++) {
            Files.write(files.get(i), render(i, keyOrder).getBytes(StandardCharsets.UTF_8));
        }
        for (int i = 0; i < values.size(); i++) baseline.set(i, new TreeMap<>(values.get(i)));
    }
}
