package org.worldloom.tilepack;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 读取 Tiled 的图集尺寸、单张图片、瓦片元数据及地形笔刷。元数据保留原始文本，重排时更新瓦片编号。
 * 遇到本工具不会搬运的结构（tileoffset、tileset 级属性等）直接报错，避免静默丢数据。
 */
public record TilesetFile(Path path, String name, int tileWidth, int tileHeight, int tileCount,
                          int columns, String imageSource, List<TileBlock> tiles, List<String> wangSets) {
    /** 一个 {@code <tile>} 元素的原始文本行（含子元素），id 为本地编号。 */
    public record TileBlock(int id, List<String> lines) { }

    private static final Pattern TILE_ID = Pattern.compile("<tile id=\"(\\d+)\"");

    /**
     * 读取并解析 tsx。
     *
     * @param path tsx 文件路径
     * @return 解析结果
     * @throws IOException 读取失败时抛出
     */
    public static TilesetFile read(Path path) throws IOException {
        List<String> lines = Files.readAllLines(path, StandardCharsets.UTF_8);
        String header = null;
        String image = null;
        List<TileBlock> tiles = new ArrayList<>();
        List<String> wangSets = null;
        List<String> current = null;
        int currentId = -1;
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            boolean topLevel = line.startsWith(" <") && !line.startsWith("  ") && !line.startsWith(" </");
            boolean isTilesetEnd = line.startsWith("</tileset");
            if (current != null && (topLevel || isTilesetEnd)) {
                tiles.add(new TileBlock(currentId, current));
                current = null;
            }
            if (line.startsWith("<tileset ")) {
                header = line;
            } else if (topLevel && line.startsWith(" <image ")) {
                if (!line.endsWith("/>")) throw unsupported(path, "带子元素的 image");
                image = attr(line, "source");
            } else if (topLevel && line.startsWith(" <tile ")) {
                Matcher m = TILE_ID.matcher(line);
                if (!m.find()) throw unsupported(path, "无 id 的 tile");
                currentId = Integer.parseInt(m.group(1));
                current = new ArrayList<>();
                current.add(line);
            } else if (line.stripTrailing().equals(" <wangsets>")) {
                if (wangSets != null) throw unsupported(path, "Duplicate <wangsets>");
                int start = i + 1;
                int end = start;
                while (end < lines.size() && !lines.get(end).stripTrailing().equals(" </wangsets>")) end++;
                if (end == lines.size()) throw unsupported(path, "Unclosed <wangsets>");
                wangSets = List.copyOf(lines.subList(start, end));
                i = end;
            } else if (topLevel) {
                throw unsupported(path, line.strip());
            } else if (current != null) {
                current.add(line);
            }
        }
        if (header == null || image == null) throw unsupported(path, "缺少 tileset 头或 image");
        String columns = attr(header, "columns");
        if (columns == null) throw unsupported(path, "图片集合型 tileset");
        return new TilesetFile(path, attr(header, "name"), Integer.parseInt(attr(header, "tilewidth")),
            Integer.parseInt(attr(header, "tileheight")), Integer.parseInt(attr(header, "tilecount")),
            Integer.parseInt(columns), image, List.copyOf(tiles), wangSets == null ? List.of() : wangSets);
    }

    /** 图片的实际路径（相对 tsx 所在目录解析）。 */
    public Path imagePath() {
        return path.resolveSibling(imageSource).normalize();
    }

    /**
     * 取一行里的属性值。
     *
     * @param line 含属性的文本行
     * @param name 属性名
     * @return 属性值；不存在返回 null
     */
    static String attr(String line, String name) {
        Matcher m = Pattern.compile("\\b" + name + "=\"([^\"]*)\"").matcher(line);
        return m.find() ? m.group(1) : null;
    }

    /**
     * 构造“不支持的结构”异常。
     *
     * @param path tsx 路径
     * @param what 不支持的内容描述
     * @return 带文件名的异常
     */
    private static IllegalStateException unsupported(Path path, String what) {
        return new IllegalStateException(path.getFileName() + " 含本工具不支持的结构：" + what);
    }
}
