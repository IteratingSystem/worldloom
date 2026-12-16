package org.worldloom.tilepack;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * 一个图集组的配置与上一次打包的布局记录，保存在 editable-art/tilesets/组名/pack.properties。
 * 布局记录是重映射旧 gid 的依据：零件图扩容后，靠它找出旧编号对应的零件与行列。
 */
public final class PackConfig {
    /** 零件在合并图集中占用的区域：起始行、列数、行数。 */
    public record Part(String name, int row, int cols, int rows) { }

    /** 零件内的一个格子（行列从 0 起）。 */
    public record Cell(String part, int row, int col) { }

    private final int tile;
    private final int tileHeight;
    private final List<String> order;
    private final int columns;
    private final Map<String, Part> layout;

    /**
     * 创建配置。
     *
     * @param tile       瓦片宽度（像素），同组所有零件必须一致
     * @param tileHeight 瓦片高度（像素），同组所有零件必须一致
     * @param order      零件在合并图集中的先后顺序
     * @param columns    合并图集列数；尚未打包过时为 0
     * @param layout     各零件的区域；尚未打包过时为空
     */
    public PackConfig(int tile, int tileHeight, List<String> order, int columns, Map<String, Part> layout) {
        this.tile = tile;
        this.tileHeight = tileHeight;
        this.order = List.copyOf(order);
        this.columns = columns;
        this.layout = new LinkedHashMap<>(layout);
    }

    /**
     * 按各零件的尺寸排出新布局：零件自上而下堆叠，列数取最宽的零件。
     *
     * @param tile       瓦片宽度
     * @param tileHeight 瓦片高度
     * @param order      零件顺序
     * @param sizes      零件名到 {列数, 行数} 的映射
     * @return 带完整布局的新配置
     */
    public static PackConfig plan(int tile, int tileHeight, List<String> order, Map<String, int[]> sizes) {
        int columns = 0;
        int row = 0;
        Map<String, Part> layout = new LinkedHashMap<>();
        for (String name : order) {
            int[] size = sizes.get(name);
            columns = Math.max(columns, size[0]);
            layout.put(name, new Part(name, row, size[0], size[1]));
            row += size[1];
        }
        return new PackConfig(tile, tileHeight, order, columns, layout);
    }

    /**
     * 读取配置文件；tile 为 "16" 表示方形，"16x32" 表示宽 16 高 32。
     *
     * @param file pack.properties 路径
     * @return 解析后的配置
     * @throws IOException 读取失败时抛出
     */
    public static PackConfig load(Path file) throws IOException {
        Properties props = new Properties();
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            props.load(reader);
        }
        List<String> order = new ArrayList<>();
        for (String name : props.getProperty("parts", "").split(",")) {
            if (!name.isBlank()) order.add(name.strip());
        }
        Map<String, Part> layout = new LinkedHashMap<>();
        for (String name : order) {
            String value = props.getProperty("layout." + name);
            if (value == null) continue;
            String[] f = value.split(",");
            layout.put(name, new Part(name, Integer.parseInt(f[0].strip()),
                Integer.parseInt(f[1].strip()), Integer.parseInt(f[2].strip())));
        }
        if (props.getProperty("tile") == null || order.isEmpty()) {
            throw new IllegalStateException(file + " 缺少 tile 或 parts");
        }
        String[] size = props.getProperty("tile").strip().split("x");
        int width = Integer.parseInt(size[0]);
        int height = size.length > 1 ? Integer.parseInt(size[1]) : width;
        return new PackConfig(width, height, order,
            Integer.parseInt(props.getProperty("columns", "0").strip()), layout);
    }

    /**
     * 写出配置文件（UTF-8，字段顺序固定，便于 git 对比）。
     *
     * @param file pack.properties 路径
     * @throws IOException 写入失败时抛出
     */
    public void save(Path file) throws IOException {
        StringBuilder text = new StringBuilder();
        text.append("# 图集组配置与布局记录，由 TilePack 维护。\n");
        text.append("# parts 决定零件在合并图集中的先后；columns 与 layout.* 是上次打包的结果，请勿手改。\n");
        text.append("tile=").append(tile);
        if (tileHeight != tile) text.append('x').append(tileHeight);
        text.append('\n');
        text.append("parts=").append(String.join(",", order)).append('\n');
        text.append("columns=").append(columns).append('\n');
        for (String name : order) {
            Part p = layout.get(name);
            if (p != null) text.append("layout.").append(name).append('=')
                .append(p.row()).append(',').append(p.cols()).append(',').append(p.rows()).append('\n');
        }
        Files.createDirectories(file.getParent());
        Files.writeString(file, text.toString(), StandardCharsets.UTF_8);
    }

    /** 瓦片宽度（像素）。 */
    public int tile() { return tile; }

    /** 瓦片高度（像素）。 */
    public int tileHeight() { return tileHeight; }

    /** 零件顺序（只读）。 */
    public List<String> order() { return order; }

    /** 合并图集列数；未打包过时为 0。 */
    public int columns() { return columns; }

    /** 是否已有打包记录。 */
    public boolean hasLayout() { return !layout.isEmpty(); }

    /** 按名取零件区域，不存在返回 null。 */
    public Part part(String name) { return layout.get(name); }

    /** 合并图集的总行数。 */
    public int totalRows() {
        int rows = 0;
        for (Part p : layout.values()) rows = Math.max(rows, p.row() + p.rows());
        return rows;
    }

    /** 合并图集的瓦片总数（含空格子）。 */
    public int tileCount() { return columns * totalRows(); }

    /**
     * 把合并图集中的瓦片编号换算成零件内的格子。
     *
     * @param id 瓦片编号（tsx 内的本地编号）
     * @return 对应格子；落在零件之外的空位或越界时返回 null
     */
    public Cell cellOf(int id) {
        if (id < 0 || columns == 0) return null;
        int row = id / columns;
        int col = id % columns;
        for (Part p : layout.values()) {
            if (row >= p.row() && row < p.row() + p.rows() && col < p.cols()) {
                return new Cell(p.name(), row - p.row(), col);
            }
        }
        return null;
    }

    /**
     * 把零件内的格子换算成合并图集中的瓦片编号。
     *
     * @param cell 零件内格子
     * @return 瓦片编号；零件不存在或格子超出零件范围时返回 -1
     */
    public int idOf(Cell cell) {
        Part p = layout.get(cell.part());
        if (p == null || cell.row() >= p.rows() || cell.col() >= p.cols()) return -1;
        return (p.row() + cell.row()) * columns + cell.col();
    }
}
