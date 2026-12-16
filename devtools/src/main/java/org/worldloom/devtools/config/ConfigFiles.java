package org.worldloom.devtools.config;

import com.badlogic.gdx.utils.JsonReader;
import com.badlogic.gdx.utils.JsonWriter;
import com.fasterxml.jackson.core.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/** 项目自选的配置目录及说明索引。只读写文本，保留未修改的缩进、注释和数值字面量。 */
public final class ConfigFiles {
    private static final JsonFactory JSON = JsonFactory.builder()
        .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();
    private final Path root;
    private final List<String> folders;
    private final Path guide;
    private final Properties notes = new Properties();

    /** 目录均相对 root，说明表单独放在工具目录，避免随游戏发布。 */
    public ConfigFiles(Path root, List<String> folders, Path guide) {
        this.root = root.toAbsolutePath().normalize();
        this.folders = List.copyOf(folders);
        this.guide = this.root.resolve(guide).normalize();
    }

    /** 文件名、用途和读取位置。 */
    public record Entry(String path, String purpose, String usage) {
        /** 供文件选择列表显示。 */
        @Override public String toString() { return path; }
    }
    /** 原始内容快照，写前用于检测外部改动。 */
    public record Document(Entry entry, String original) {
        /** 编辑区统一按 LF 显示，写回恢复原换行。 */
        public String text() { return original == null ? "" : original.replace("\r\n", "\n"); }
    }
    /** 字段路径、实际值、说明与文本位置。 */
    public record Field(String path, String value, String description, int offset, int end) {
        /** 显示值摘要，长值在原文中编辑。 */
        @Override public String toString() {
            String s = path + " = " + value.replace('\n',' ');
            return s.length() > 90 ? s.substring(0,87)+"..." : s;
        }
    }

    /** 更新文件清单，子目录不跟随链接。 */
    public List<Entry> scan() throws IOException {
        notes.clear();
        if (Files.isRegularFile(guide)) try (Reader in = Files.newBufferedReader(guide)) { notes.load(in); }
        Set<String> names = new TreeSet<>();
        for (String folder : folders) {
            Path dir = root.resolve(folder).normalize();
            if (!dir.startsWith(root) || !Files.isDirectory(dir)) continue;
            try (var files = Files.walk(dir)) {
                files.filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS) && supported(p))
                    .forEach(p -> names.add(root.relativize(p).toString().replace('\\','/')));
            }
        }
        return names.stream().map(this::entry).toList();
    }

    /** 根据项目索引查用途，未登记的文件明确显示状态。 */
    public Entry entry(String name) {
        if ("@guide.properties".equals(name)) return new Entry(name, "配置说明表。路径=用途，路径@=读取位置，路径#字段=说明，*#字段=通用说明。", guide.toString());
        return new Entry(name, notes.getProperty(name,"用途未登记"), notes.getProperty(name+"@","读取位置未登记"));
    }

    /** 只允许明确支持的文本类型。 */
    private static boolean supported(Path file) {
        return file.getFileName().toString().matches("(?i).+\\.(json|properties|prop)");
    }

    /** 限定目录和真实父路径，防止新建文件逃出配置范围。 */
    private Path resolve(String name) throws IOException {
        if ("@guide.properties".equals(name)) {
            if (Files.isSymbolicLink(guide)) throw new IOException("说明文件不能是符号链接");
            return guide;
        }
        Path file = root.resolve(name).normalize();
        if (!file.startsWith(root) || !supported(file) || Files.isSymbolicLink(file))
            throw new IOException("路径或文件类型无效，请使用 .json、.prop 或 .properties");
        for (String folder : folders) {
            Path dir = root.resolve(folder).normalize();
            if (dir.startsWith(root) && file.startsWith(dir) && Files.isDirectory(dir)
                && Files.isDirectory(file.getParent()) && file.getParent().toRealPath().startsWith(dir.toRealPath())
                && dir.toRealPath().startsWith(root.toRealPath())) return file;
        }
        throw new IOException("请选择已登记目录下的现有文件夹：" + folders);
    }

    /** 读取既有文档或创建尚未落盘的草稿。 */
    public Document open(String name, boolean create) throws IOException {
        Path file = resolve(name);
        if (create && Files.exists(file)) throw new IOException("文件已存在");
        return new Document(file.equals(guide) ? entry("@guide.properties") : entry(root.relativize(file).toString().replace('\\','/')), create ? null : Files.readString(file));
    }

    /** 为数组字段去掉下标，优先使用本文件说明，再查通用键。 */
    private String note(String file, String path) {
        String key = path.replaceAll("\\[\\d+]", "[]");
        String prefix = file + "#";
        String exact = notes.getProperty(prefix + key);
        if (exact != null) return exact;
        if (!file.toLowerCase(Locale.ROOT).endsWith(".json"))
            return notes.getProperty("*#" + key, notes.getProperty(prefix + "*", ""));
        int split = key.lastIndexOf('.') + 1;
        String leaf = key.substring(split);
        String group = notes.getProperty(prefix + key.substring(0, split) + "*");
        if (group != null) return group;
        return notes.getProperty(prefix + leaf, notes.getProperty("*#" + leaf, ""));
    }

    // 只对能确认位置的单行赋值建立索引。转义键、跨行值仍由 Properties 完整解析。
    private static final java.util.regex.Pattern ASSIGNMENT = java.util.regex.Pattern.compile(
        "[ \\t\\f]*([^#! \\t\\f:=\\\\][^ \\t\\f:=\\\\]*)(?:[ \\t\\f]*[=:]|[ \\t\\f]+)[ \\t\\f]*(.*)");

    /** 匹配完整键，跳过注释和续行，避免选到更长键或其它字段值中的同名片段。 */
    private static Map<String, int[]> positions(String text) {
        Map<String, int[]> positions = new HashMap<>();
        boolean continuation = false;
        int start = 0;
        while (start < text.length()) {
            int end = text.indexOf('\n', start);
            if (end == -1) end = text.length();
            int limit = end > start && text.charAt(end - 1) == '\r' ? end - 1 : end;
            String line = text.substring(start, limit);
            String trimmed = line.stripLeading();
            boolean skip = continuation || trimmed.startsWith("#") || trimmed.startsWith("!");
            if (continuation || !skip) {
                int last = limit;
                while (last > start && text.charAt(last - 1) == '\\') last--;
                continuation = (limit - last) % 2 == 1;
            }
            if (!skip && !continuation) {
                var match = ASSIGNMENT.matcher(line);
                if (match.matches()) positions.put(match.group(1), new int[]{start + match.start(2), limit});
            }
            start = end + 1;
        }
        return positions;
    }

    /** 校验整个文本并枚举叶子值，严格 JSON 用原始字符位置，简写格式保留原文。 */
    public List<Field> inspect(String file, String text) throws IOException {
        List<Field> result = new ArrayList<>();
        if (!file.toLowerCase(Locale.ROOT).endsWith(".json")) {
            Properties props = new Properties() {
                /** 拒绝静默覆盖同名属性。 */
                @Override public synchronized Object put(Object key, Object value) {
                    if (containsKey(key)) throw new IllegalArgumentException("重复键：" + key);
                    return super.put(key, value);
                }
            };
            props.load(new StringReader(text));
            var offsets = positions(text);
            for (String key : new TreeSet<>(props.stringPropertyNames())) {
                int[] range = offsets.get(key);
                result.add(new Field(key, props.getProperty(key), note(file,key),
                    range == null ? -1 : range[0], range == null ? -1 : range[1]));
            }
            return result;
        }
        boolean compact = "libgdx".equals(notes.getProperty(file+"!"));
        String json = compact ? new JsonReader().parse(text).toJson(JsonWriter.OutputType.json) : text;
        try (JsonParser parser = JSON.createParser(json)) {
            if (parser.nextToken() == null) throw new IOException("JSON 不能为空");
            readValue(parser, file, "", result, compact);
            if (parser.nextToken() != null) throw new IOException("只允许一个 JSON 根节点");
        }
        return result;
    }

    /** 递归访问键值和数组，使用解析器位置定位，不对原文件重新序列化。 */
    private void readValue(JsonParser p, String file, String path, List<Field> result, boolean compact) throws IOException {
        if (p.currentToken() == JsonToken.START_OBJECT) {
            while (p.nextToken() != JsonToken.END_OBJECT) {
                String child = path.isEmpty() ? p.currentName() : path+"."+p.currentName();
                p.nextToken();
                readValue(p,file,child,result,compact);
            }
        } else if (p.currentToken() == JsonToken.START_ARRAY) {
            int index = 0;
            while (p.nextToken() != JsonToken.END_ARRAY) readValue(p,file,path+"["+(index++)+"]",result,compact);
        } else {
            int start = compact ? -1 : (int)p.currentTokenLocation().getCharOffset();
            String value = p.getText();
            result.add(new Field(path,value,note(file,path),start,(int)p.currentLocation().getCharOffset()));
        }
    }

    /** 校验后暂存并替换；只在内容仍与打开时一致时提交。 */
    public Document save(Document doc, String text) throws IOException {
        String name = doc.entry().path();
        Path file = resolve(name);
        inspect(name,text);
        if (doc.original() != null && doc.original().contains("\r\n")) text = text.replace("\r\n","\n").replace("\n","\r\n");
        Path tmp = Files.createTempFile(file.getParent(), ".config-", ".tmp");
        try {
            Files.writeString(tmp,text);
            if (doc.original() == null) Files.move(tmp,file);
            else {
                if (!Files.readString(file).equals(doc.original())) throw new IOException("文件已在外部修改，请先重新载入");
                Files.move(tmp,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            }
            return new Document(entry(name),text);
        } finally { Files.deleteIfExists(tmp); }
    }
}
