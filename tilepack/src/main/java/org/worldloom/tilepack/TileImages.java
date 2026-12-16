package org.worldloom.tilepack;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.*;
import javax.imageio.ImageIO;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;

/** 单图 TSX 的像素编辑快照。仅写 PNG，格子编号、动画和实体配置始终留在原文件。 */
public final class TileImages {
    public final Path tsx, png;
    public final int width, height, columns, count, margin, spacing;
    private final Path config;
    private final PackConfig layout;
    private final BufferedImage sheet;
    private final Map<Path, byte[]> baseline = new LinkedHashMap<>();

    /** 读取网格并记录文件摘要；art 为 TilePack 源目录，普通单图可以传 null。 */
    public TileImages(Path file, Path art) throws IOException {
        tsx = file.toRealPath();
        String name = tsx.getFileName().toString();
        if (!name.toLowerCase(Locale.ROOT).endsWith(".tsx")) throw new IOException("请选择 TSX 文件");
        byte[] xml = Files.readAllBytes(tsx);
        baseline.put(tsx, digest(xml));
        Element root;
        try {
            var factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            root = factory.newDocumentBuilder().parse(new java.io.ByteArrayInputStream(xml)).getDocumentElement();
        } catch (Exception error) {
            throw new IOException("无法读取 TSX：" + error.getMessage(), error);
        }
        var images = root.getElementsByTagName("image");
        if (!root.getTagName().equals("tileset") || images.getLength() != 1 || images.item(0).getParentNode() != root)
            throw new IOException("请选择单张 PNG 的规则网格图集，不支持图片集合");
        String source = ((Element) images.item(0)).getAttribute("source");
        if (!source.toLowerCase(Locale.ROOT).endsWith(".png")) throw new IOException("图集需要使用 PNG");
        png = tsx.getParent().resolve(source).toRealPath();
        baseline.put(png, digest(Files.readAllBytes(png)));
        sheet = TilePack.readArgb(png);
        width = number(root, "tilewidth", 0);
        height = number(root, "tileheight", 0);
        spacing = number(root, "spacing", 0);
        margin = number(root, "margin", 0);
        if (width < 1 || height < 1 || spacing < 0 || margin < 0) throw new IOException("网格参数无效");
        int cols = (sheet.getWidth() - margin * 2 + spacing) / (width + spacing);
        int rows = (sheet.getHeight() - margin * 2 + spacing) / (height + spacing);
        columns = number(root, "columns", cols);
        count = number(root, "tilecount", cols * rows);
        if (columns != cols || cols <= 0 || count <= 0 || count > cols * rows) throw new IOException("图片与 TSX 网格不匹配");
        config = art == null ? null : art.resolve(name.substring(0, name.length()-4)).resolve("pack.properties");
        if (config != null && Files.exists(config)) {
            baseline.put(config, digest(Files.readAllBytes(config)));
            layout = PackConfig.load(config);
            if (layout.tile() != width || layout.tileHeight() != height || layout.columns() != columns
                || layout.tileCount() != count || spacing != 0 || margin != 0
                || sheet.getHeight() != layout.totalRows()*height || sheet.getWidth() != columns*width)
                throw new IOException("布局已改变，请先重新打包");
        } else layout = null;
    }

    /** 读取 Tiled 的可选整数属性。 */
    private static int number(Element root, String key, int fallback) {
        return root.hasAttribute(key) ? Integer.parseInt(root.getAttribute(key)) : fallback;
    }

    /** 防止选择后另一工具保存的修改被覆盖。 */
    private static byte[] digest(byte[] bytes) {
        try { return MessageDigest.getInstance("SHA-256").digest(bytes); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    /** 返回预览图的独立字节，供渲染线程创建纹理。 */
    public byte[] preview() throws IOException {
        var bytes = new java.io.ByteArrayOutputStream();
        ImageIO.write(sheet, "png", bytes);
        return bytes.toByteArray();
    }

    /** 是否需要同步源零件。 */
    public boolean packed() { return layout != null; }

    /** 排除网格末尾和短行补白。 */
    public boolean editable(int id) {
        return id >= 0 && id < count && (layout == null || layout.cellOf(id) != null);
    }

    /** 按左上角原图像素命中，留白与间隔不属于任何格子。 */
    public int hit(int x, int y) {
        x -= margin;
        y -= margin;
        if (x < 0 || y < 0 || x % (width + spacing) >= width || y % (height + spacing) >= height) return -1;
        int col = x / (width + spacing);
        int id = y / (height + spacing) * columns + col;
        return col < columns && editable(id) ? id : -1;
    }

    /** 取得本地编号对应的左侧像素。 */
    public int x(int id) { return margin + id % columns * (width + spacing); }
    /** 取得本地编号对应的顶部像素。 */
    public int y(int id) { return margin + id / columns * (height + spacing); }

    /** 从另一格复制，swap 为真时交换两格。 */
    public void replace(int target, int source, boolean swap) throws IOException {
        if (!editable(source) || !editable(target) || target == source) throw new IOException("请选择两个不同的有效格子");
        Map<Integer, int[]> changes = new LinkedHashMap<>();
        changes.put(target, pixels(source));
        if (swap) changes.put(source, pixels(target));
        save(changes);
    }

    /** 取一格原始 ARGB，包含透明像素。 */
    private int[] pixels(int id) { return sheet.getRGB(x(id), y(id), width, height, null, 0, width); }

    /** 导入单格 PNG，禁止缩放及裁切。 */
    public void replace(int target, Path file) throws IOException {
        if (!editable(target)) throw new IOException("请选择有效目标格");
        try (var stream = Files.newInputStream(file)) {
            if (!Arrays.equals(stream.readNBytes(8), HexFormat.of().parseHex("89504e470d0a1a0a")))
                throw new IOException("仅支持 PNG");
        }
        BufferedImage input = TilePack.readArgb(file);
        if (input.getWidth() != width || input.getHeight() != height)
            throw new IOException("需要 " + width + " × " + height + " 像素的 PNG，未写入");
        save(Map.of(target, input.getRGB(0, 0, width, height, null, 0, width)));
    }

    /** 在独立工作图上完成变更，源零件与重合成的整图使用同一文件事务。 */
    private void save(Map<Integer, int[]> changes) throws IOException {
        for (var e : baseline.entrySet())
            if (!Arrays.equals(e.getValue(), digest(Files.readAllBytes(e.getKey()))))
                throw new IOException("文件已变更，请重新载入：" + e.getKey());
        if (layout == null && config != null && Files.exists(config)) throw new IOException("发现新布局，请重新载入");
        Map<Path, BufferedImage> files = new LinkedHashMap<>();
        BufferedImage result;
        if (layout == null) {
            result = TilePack.readArgb(png);
            changes.forEach((id, rgba) -> result.setRGB(x(id), y(id), width, height, rgba, 0, width));
        } else {
            Map<String, BufferedImage> parts = new LinkedHashMap<>();
            Path dir = config.getParent().toRealPath();
            int row = 0;
            for (String name : layout.order()) {
                Path path = dir.resolve(name + ".png").toRealPath();
                if (!dir.equals(path.getParent()) || path.equals(png)) throw new IOException("零件路径无效：" + name);
                BufferedImage part = TilePack.readArgb(path);
                var region = layout.part(name);
                if (region == null || region.row() != row || part.getWidth() != region.cols()*width
                    || part.getHeight() != region.rows()*height || region.cols() > columns)
                    throw new IOException("零件布局已变化，请先打包：" + name);
                parts.put(name, part);
                row += region.rows();
            }
            BufferedImage composed = TilePack.compose(layout, parts);
            for (int y = 0; y < sheet.getHeight(); y++) for (int x = 0; x < sheet.getWidth(); x++)
                if (sheet.getRGB(x,y) != composed.getRGB(x,y)) throw new IOException("源图与合成图不一致，请先打包再换图");
            changes.forEach((id, rgba) -> {
                var cell = layout.cellOf(id);
                BufferedImage part = parts.get(cell.part());
                part.setRGB(cell.col()*width, cell.row()*height, width, height, rgba, 0, width);
                files.put(dir.resolve(cell.part()+".png"), part);
            });
            result = TilePack.compose(layout, parts);
        }
        files.put(png, result);
        try (var tx = new FileTransaction()) {
            for (var entry : files.entrySet()) tx.write(entry.getKey(), path -> {
                if (!ImageIO.write(entry.getValue(), "png", path.toFile())) throw new IOException("PNG 写入失败");
            });
            tx.commit();
        }
    }
}
