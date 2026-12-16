package org.worldloom.tilepack;

import org.worldloom.tilepack.PackConfig.Cell;
import org.worldloom.tilepack.TilesetFile.TileBlock;
import org.worldloom.tilepack.TmxMap.Ref;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.LongUnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javax.imageio.ImageIO;

/**
 * 图集打包工具：把 editable-art/tilesets/组名/ 下的零件图按顺序堆叠成一张合并图集和一个 tsx，
 * 并把 assets/tiled 里所有 tmx 的 gid 重映射到新布局。
 * 零件图扩容（加行、加列）或新增零件后重新运行即可；已有格子必须保持在零件内的原行列。
 * 命令行使用默认目录，嵌入时可显式传入项目目录。
 */
public final class TilePack {
    private static final Pattern TEXT_FILE = Pattern.compile("\\.(java|py|json|md|properties)$");
    private static final Pattern TILE_ID = Pattern.compile("<tile id=\"(\\d+)\"");
    private static final Pattern FRAME_TILE_ID = Pattern.compile("tileid=\"(\\d+)\"");
    private static final Pattern WANG_TILE_REFERENCE = Pattern.compile("(\\s(?:tileid|tile)=\")(-?\\d+)(\")");
    private static final String USAGE = """
        用法：
          init <组名> <零件名...>   从 assets/tiled/<零件名>.tsx 取图并建立 editable-art/tilesets/<组名>/
          pack <组名> [--dry]       重新打包并重映射所有 tmx；--dry 只检查不写文件
          remove <组名> <零件名...> [--dry]  删除未被引用的零件，压紧布局并同步地图编号
          rename <旧组名> <新组名>  改组名：移动源图目录、改 tsx/png 名、更新所有 tmx 引用（gid 不变）
          reserve <图集名> <格数> [--dry]  独立角色图集扩容前，为追加格子让出编号并同步地图
        """;

    /** 改组名后默认扫描旧名残留的仓库子目录。 */
    public static final List<String> DEFAULT_SCAN_DIRS = List.of("core/src", "tools", "assets/config", "assets/data", "docs");

    private final Path tiled;
    private final Path art;
    private final Path scanRoot;
    private final List<Path> scanDirs;
    private final PrintStream out;

    /**
     * 创建工具实例，目录按仓库约定从根目录推导。
     *
     * @param root 仓库根目录，其下应有 assets/tiled 与 editable-art/tilesets
     * @param out  进度输出流
     */
    public TilePack(Path root, PrintStream out) {
        this(root.resolve("assets/tiled"), root.resolve("editable-art/tilesets"), root,
            DEFAULT_SCAN_DIRS.stream().map(root::resolve).toList(), out);
    }

    /**
     * 创建工具实例，所有目录显式指定，便于脱离仓库约定使用（如图形界面）。
     *
     * @param tiled    放 tmx/tsx 与 img 子目录的 Tiled 资源目录
     * @param art      放各图集组源图的目录（每组一个子目录）
     * @param scanRoot 改名后列出残留引用时用来显示相对路径的根目录
     * @param scanDirs 改名后需要扫描旧名残留的目录，不存在的会被跳过
     * @param out      进度输出流
     */
    public TilePack(Path tiled, Path art, Path scanRoot, List<Path> scanDirs, PrintStream out) {
        this.tiled = tiled;
        this.art = art;
        this.scanRoot = scanRoot;
        this.scanDirs = List.copyOf(scanDirs);
        this.out = out;
    }

    /**
     * 列出源图目录下所有已初始化的图集组（含 pack.properties 的子目录）。
     *
     * @return 按名称排序的组名
     * @throws IOException 目录遍历失败时抛出
     */
    public List<String> groups() throws IOException {
        if (!Files.isDirectory(art)) return List.of();
        try (Stream<Path> dirs = Files.list(art)) {
            return dirs.filter(d -> Files.exists(d.resolve("pack.properties")))
                .map(d -> d.getFileName().toString()).sorted().toList();
        }
    }

    /**
     * 命令行入口，工作目录必须是仓库根目录。
     *
     * @param args 命令行参数，见 {@link #USAGE}
     */
    public static void main(String[] args) {
        int code;
        try {
            code = new TilePack(Path.of("").toAbsolutePath(), System.out).run(args);
        } catch (IllegalStateException | IOException e) {
            System.err.println("错误：" + e.getMessage());
            code = 1;
        }
        if (code != 0) System.exit(code);
    }

    /**
     * 解析并执行命令。
     *
     * @param args 命令行参数
     * @return 进程退出码，0 表示成功
     * @throws IOException 文件读写失败时抛出
     */
    public int run(String[] args) throws IOException {
        if (args.length >= 3 && args[0].equals("init")) {
            init(args[1], List.of(args).subList(2, args.length));
            return 0;
        }
        if (args.length >= 2 && args[0].equals("pack")) {
            pack(args[1], args.length > 2 && args[2].equals("--dry"));
            return 0;
        }
        if (args.length >= 3 && args[0].equals("remove")) {
            boolean dry = args[args.length - 1].equals("--dry");
            remove(args[1], List.of(args).subList(2, args.length - (dry ? 1 : 0)), dry);
            return 0;
        }
        if (args.length == 3 && args[0].equals("rename")) {
            rename(args[1], args[2]);
            return 0;
        }
        if ((args.length == 3 || args.length == 4) && args[0].equals("reserve")) {
            reserve(args[1], Integer.parseInt(args[2]), args.length == 4 && args[3].equals("--dry"));
            return 0;
        }
        out.print(USAGE);
        return 2;
    }

    /**
     * 在独立TSX扩容前预留编号；原有局部编号、像素及翻转位保持不变，仅顺延后续图集。
     * 所有地图先校验再落盘，重复运行不会再次挪动编号；不修改角色图片或TSX。
     * @param name 独立图集名，不含扩展名
     * @param count 目标总格数，不能小于当前TSX的格数
     * @param dryRun 是否仅检查
     * @throws IOException 文件读写失败时抛出
     */
    public void reserve(String name, int count, boolean dryRun) throws IOException {
        checkName(name);
        String source = name + ".tsx";
        if (count < tileCountOf(tiled.resolve(source))) throw new IllegalStateException("Reserved tile count must not shrink the current tileset");
        Map<Path, String> changed = new LinkedHashMap<>();
        try (Stream<Path> paths = Files.list(tiled)) {
            for (Path path : paths.filter(p -> p.toString().endsWith(".tmx")).sorted().toList()) {
                String text = Files.readString(path, StandardCharsets.UTF_8);
                List<Ref> refs = TmxMap.refs(text);
                if (refs.stream().noneMatch(r -> r.source().equals(source))) continue;
                Map<String, Integer> counts = new HashMap<>();
                Map<String, Long> nextFirst = new HashMap<>();
                List<Ref> nextRefs = new ArrayList<>();
                long cursor = 1;
                for (Ref ref : refs) {
                    int oldCount = tileCountOf(tiled.resolve(ref.source()));
                    counts.put(ref.source(), oldCount);
                    long first = Math.max(ref.firstGid(), cursor);
                    nextFirst.put(ref.source(), first);
                    nextRefs.add(new Ref(first, ref.source()));
                    cursor = first + (ref.source().equals(source) ? count : oldCount);
                }
                String mapped = TmxMap.mapGids(text, raw -> {
                    long gid = raw & TmxMap.GID_MASK;
                    if (gid == 0) return raw;
                    for (int i = refs.size() - 1; i >= 0; i--) {
                        Ref ref = refs.get(i);
                        if (gid >= ref.firstGid()) {
                            long local = gid - ref.firstGid();
                            if (local >= counts.get(ref.source())) break;
                            return (nextFirst.get(ref.source()) + local) | (raw & TmxMap.FLAG_MASK);
                        }
                    }
                    throw new IllegalStateException(path + ": gid " + gid + " is outside the old tileset ranges");
                });
                mapped = TmxMap.replaceRefs(mapped, nextRefs);
                if (!mapped.equals(text)) changed.put(path, mapped);
            }
        }
        out.println((dryRun ? "Checked" : "Reserved") + " " + source + " tiles=" + count + ", affected maps=" + changed.size());
        if (!dryRun) {
            try (FileTransaction transaction = new FileTransaction()) {
                for (var entry : changed.entrySet()) transaction.text(entry.getKey(), entry.getValue());
                transaction.commit();
            }
        }
    }

    /**
     * 建立图集组：把现有独立 tsx 的图片（及同名 PSD）复制到 editable-art/tilesets/组名/，并写入初始配置。
     * 不修改任何 tsx/tmx；之后运行 pack 才会合并并重映射。
     *
     * @param group 组名，也是合并后 tsx/图片的文件名
     * @param parts 零件名，按希望的堆叠顺序，每个对应 assets/tiled/零件名.tsx
     * @throws IOException 文件读写失败时抛出
     */
    public void init(String group, List<String> parts) throws IOException {
        checkName(group);
        if (parts.isEmpty() || parts.stream().distinct().count() != parts.size())
            throw new IllegalArgumentException("Parts must be nonempty and unique");
        for (String part : parts) checkName(part);
        Path dir = art.resolve(group);
        Path config = dir.resolve("pack.properties");
        if (Files.exists(config)) throw new IllegalStateException("Group is already initialized: " + config);
        int tile = 0;
        int tileHeight = 0;
        try (FileTransaction transaction = new FileTransaction()) {
            for (String part : parts) {
                TilesetFile file = TilesetFile.read(tiled.resolve(part + ".tsx"));
                if (tile == 0) {
                    tile = file.tileWidth();
                    tileHeight = file.tileHeight();
                } else if (tile != file.tileWidth() || tileHeight != file.tileHeight()) {
                    throw new IllegalStateException("Part tile size differs from the group: " + part);
                }
                Path png = file.imagePath();
                transaction.copy(png, dir.resolve(part + ".png"));
                Path psd = psdOf(png);
                if (Files.exists(psd)) transaction.copy(psd, dir.resolve(part + ".psd"));
                out.println("Prepared part " + part + " (" + file.columns() + " columns, " + file.tileCount() + " tiles)");
            }
            PackConfig layout = new PackConfig(tile, tileHeight, parts, 0, Map.of());
            transaction.write(config, layout::save);
            transaction.commit();
        }
        out.println("Initialized " + dir + "; run pack " + group + " after checking the source files");
    }

    /**
     * 给图集组改名：移动源图目录，重命名合并出的 tsx 与 png（含 tsx 内的 name 与 image 路径），
     * 并把所有 tmx 里的 tileset 引用改成新名。瓦片编号和 firstgid 不变，所以 gid 无需重映射。
     * 先校验再动文件；改名后会列出代码、脚本、配置、文档里仍含旧名的位置，需手动改。
     *
     * @param from 旧组名，须已打包过（存在 tsx 与 png）
     * @param to   新组名，不能已存在
     * @return 仍含旧名的文件（相对 scanRoot），需手动修改；没有则为空
     * @throws IOException 文件读写失败时抛出
     */
    public List<String> rename(String from, String to) throws IOException {
        checkName(from); checkName(to);
        Path oldDir = art.resolve(from);
        Path newDir = art.resolve(to);
        Path oldTsx = tiled.resolve(from + ".tsx");
        Path oldPng = tiled.resolve("img/" + from + ".png");
        if (!Files.exists(oldDir.resolve("pack.properties"))) throw new IllegalStateException("Tileset group was not found: " + oldDir);
        if (!Files.exists(oldTsx) || !Files.exists(oldPng)) {
            throw new IllegalStateException("Pack the source group before renaming: " + from + " (missing TSX or PNG)");
        }
        if (Files.exists(newDir) || Files.exists(tiled.resolve(to + ".tsx")) || Files.exists(tiled.resolve("img/" + to + ".png"))) {
            throw new IllegalStateException("Target group already exists: " + to);
        }
        String tsx = Files.readString(oldTsx, StandardCharsets.UTF_8)
            .replace("name=\"" + from + "\"", "name=\"" + to + "\"")
            .replace("source=\"img/" + from + ".png\"", "source=\"img/" + to + ".png\"");
        Map<Path, String> maps = new LinkedHashMap<>();
        try (Stream<Path> files = Files.list(tiled)) {
            for (Path tmx : files.filter(p -> p.toString().endsWith(".tmx")).sorted().toList()) {
                String text = Files.readString(tmx, StandardCharsets.UTF_8);
                String changed = text.replace("source=\"" + from + ".tsx\"", "source=\"" + to + ".tsx\"");
                if (!changed.equals(text)) maps.put(tmx, changed);
            }
        }
        List<String> hits = listOldNameHits(from);
        try (FileTransaction transaction = new FileTransaction()) {
            transaction.text(tiled.resolve(to + ".tsx"), tsx);
            transaction.copy(oldPng, tiled.resolve("img/" + to + ".png"));
            for (Map.Entry<Path, String> e : maps.entrySet()) transaction.text(e.getKey(), e.getValue());
            transaction.delete(oldTsx);
            transaction.delete(oldPng);
            transaction.moveDirectory(oldDir, newDir);
            transaction.commit();
        }
        out.println("Renamed " + from + " -> " + to + ", updated " + maps.size() + " maps; reload them in Tiled");
        if (!hits.isEmpty()) out.println("Check remaining text references to " + from + ":\n  " + String.join("\n  ", hits));
        return hits;
    }

    /**
     * 列出代码、脚本、配置、文档中仍引用旧 tsx/png/源图目录名的文件。
     *
     * @param from 旧组名
     * @return 命中文件的路径（相对 scanRoot，不在其下则为绝对路径）
     * @throws IOException 遍历失败时抛出
     */
    private List<String> listOldNameHits(String from) throws IOException {
        List<String> needles = List.of(from + ".tsx", "img/" + from + ".png", "tilesets/" + from);
        List<String> hits = new ArrayList<>();
        for (Path base : scanDirs) {
            if (!Files.isDirectory(base)) continue;
            try (Stream<Path> files = Files.walk(base)) {
                for (Path f : files.filter(Files::isRegularFile).filter(p -> !p.toString().contains("build"))
                    .filter(p -> TEXT_FILE.matcher(p.toString()).find()).toList()) {
                    String text = Files.readString(f, StandardCharsets.UTF_8);
                    if (needles.stream().anyMatch(text::contains)) {
                        hits.add((f.startsWith(scanRoot) ? scanRoot.relativize(f) : f).toString());
                    }
                }
            }
        }
        return hits;
    }

    /**
     * 重新打包一个图集组并重映射所有引用它（或其旧独立零件 tsx）的 tmx。
     * 先在内存里完成全部计算与校验，任何错误都不会写入文件。
     *
     * @param group 组名
     * @param dry   为 true 时只检查不写文件
     * @throws IOException 文件读写失败时抛出
     */
    public void pack(String group, boolean dry) throws IOException {
        pack(group, dry, List.of());
    }

    /** 删除显式指定且未被地图或保留动画引用的零件；先完成打包预检，再删除源PNG，PSD不动。 */
    public void remove(String group, List<String> parts, boolean dry) throws IOException {
        if (parts.isEmpty()) throw new IllegalStateException("至少指定一个待删除零件");
        pack(group, dry, List.copyOf(parts));
    }

    /** 使用旧布局完成删除或普通打包；删除瓦片仍被引用时在任何写入前拒绝。 */
    private void pack(String group, boolean dry, List<String> removed) throws IOException {
        checkName(group);
        Path dir = art.resolve(group);
        PackConfig saved = PackConfig.load(dir.resolve("pack.properties"));
        for (String name : removed) {
            if (!saved.order().contains(name)) throw new IllegalStateException("Part to remove does not belong to this group: " + name);
        }
        List<String> parts = new ArrayList<>(saved.order());
        parts.removeAll(removed);
        List<String> found = new ArrayList<>();
        try (Stream<Path> files = Files.list(dir)) {
            files.map(p -> p.getFileName().toString()).filter(n -> n.endsWith(".png"))
                .map(n -> n.substring(0, n.length() - 4)).sorted().forEach(found::add);
        }
        for (String name : found) {
            if (!parts.contains(name) && !removed.contains(name)) {
                parts.add(name);
                out.println("Appending new source part: " + name);
            }
        }
        if (parts.isEmpty()) throw new IllegalStateException("Cannot remove every part from a group");
        int tile = saved.tile();
        int tileHeight = saved.tileHeight();
        Map<String, BufferedImage> images = new LinkedHashMap<>();
        Map<String, int[]> sizes = new LinkedHashMap<>();
        for (String name : parts) {
            Path png = dir.resolve(name + ".png");
            if (!Files.exists(png)) throw new IllegalStateException("Configured source image is missing: " + png);
            BufferedImage image = readArgb(png);
            if (image.getWidth() % tile != 0 || image.getHeight() % tileHeight != 0) {
                throw new IllegalStateException(name + ".png dimensions " + image.getWidth() + "x" + image.getHeight()
                    + " must be multiples of " + tile + "x" + tileHeight);
            }
            images.put(name, image);
            sizes.put(name, new int[] {image.getWidth() / tile, image.getHeight() / tileHeight});
        }
        PackConfig next = PackConfig.plan(tile, tileHeight, parts, sizes);
        BufferedImage merged = compose(next, images);
        Map<String, OldSet> olds = loadOldSets(group, parts, saved);

        Map<Integer, List<String>> newTiles = remapTileBlocks(olds, next, removed);
        List<String> newWangSets = remapWangSets(olds, next);
        Report report = new Report();
        Map<Path, String> newMaps = new LinkedHashMap<>();
        int remappedGids = 0;
        try (Stream<Path> maps = Files.list(tiled)) {
            for (Path tmx : maps.filter(p -> p.toString().endsWith(".tmx")).sorted().toList()) {
                String text = Files.readString(tmx, StandardCharsets.UTF_8);
                if (olds.keySet().stream().noneMatch(source -> text.contains("source=\"" + source + "\""))) continue;
                try {
                    Map<Long, Long> memo = new HashMap<>();
                    newMaps.put(tmx, remapMap(text, group + ".tsx", olds, next, merged, report, memo));
                    remappedGids += memo.size();
                } catch (IllegalStateException e) {
                    throw new IllegalStateException(tmx.getFileName() + ": " + e.getMessage(), e);
                }
            }
        }
        printSummary(next, merged, newMaps.size(), remappedGids, report);
        if (!report.errors.isEmpty()) {
            throw new IllegalStateException("Found " + report.errors.size() + " errors; no files were written");
        }
        if (dry) {
            out.println("--dry: no files were written");
            return;
        }
        write(group, dir, next, merged, newTiles, newWangSets, newMaps, olds, removed);
    }

    /**
     * 读取需要被替换的旧图集：仍存在的独立零件 tsx（旧版）和上次合并出的 group.tsx。
     *
     * @param group 组名
     * @param parts 零件名列表
     * @param saved 上次打包的配置与布局
     * @return 旧 tsx 文件名到旧图集的映射
     * @throws IOException 读取失败时抛出
     */
    private Map<String, OldSet> loadOldSets(String group, List<String> parts, PackConfig saved) throws IOException {
        Map<String, OldSet> olds = new LinkedHashMap<>();
        for (String part : parts) {
            Path tsx = tiled.resolve(part + ".tsx");
            if (!Files.exists(tsx)) continue;
            if (saved.part(part) != null) {
                throw new IllegalStateException(part + ".tsx 与已合并记录并存，请确认后删除旧的独立 tsx");
            }
            TilesetFile file = TilesetFile.read(tsx);
            checkTileSize(file, saved);
            olds.put(part + ".tsx", new OldSet(file, readArgb(file.imagePath()), part, null));
        }
        Path mergedTsx = tiled.resolve(group + ".tsx");
        if (Files.exists(mergedTsx)) {
            if (!saved.hasLayout()) throw new IllegalStateException(mergedTsx.getFileName() + " 存在但 pack.properties 没有布局记录");
            TilesetFile file = TilesetFile.read(mergedTsx);
            checkTileSize(file, saved);
            if (file.tileCount() != saved.tileCount() || file.columns() != saved.columns()) {
                throw new IllegalStateException(mergedTsx.getFileName() + " 与 pack.properties 的布局记录不一致");
            }
            olds.put(group + ".tsx", new OldSet(file, readArgb(file.imagePath()), null, saved));
        }
        return olds;
    }

    /**
     * 只读取 tsx 头部的 tilecount，用于不参与打包的 tileset（允许含任意结构）。
     *
     * @param tsx tsx 路径
     * @return 瓦片总数
     * @throws IOException 读取失败时抛出
     */
    private static int tileCountOf(Path tsx) throws IOException {
        for (String line : Files.readAllLines(tsx, StandardCharsets.UTF_8)) {
            if (line.startsWith("<tileset ")) return Integer.parseInt(TilesetFile.attr(line, "tilecount"));
        }
        throw new IllegalStateException(tsx.getFileName() + " 缺少 tileset 头");
    }

    /**
     * 校验 tsx 的瓦片尺寸与配置一致。
     *
     * @param file 待检查的 tsx
     * @param config 提供瓦片宽高的配置
     */
    private static void checkTileSize(TilesetFile file, PackConfig config) {
        if (file.tileWidth() != config.tile() || file.tileHeight() != config.tileHeight()) {
            throw new IllegalStateException(file.path().getFileName() + " 的瓦片尺寸不是 "
                + config.tile() + "x" + config.tileHeight());
        }
    }

    /**
     * 把旧 tsx 里带数据的瓦片块（碰撞体、动画、属性）搬到新编号上。
     *
     * @param olds 旧图集
     * @param next 新布局
     * @return 新编号到瓦片块文本行的有序映射
     */
    private static Map<Integer, List<String>> remapTileBlocks(Map<String, OldSet> olds, PackConfig next, List<String> removed) {
        Map<Integer, List<String>> result = new TreeMap<>();
        for (OldSet set : olds.values()) {
            for (TileBlock block : set.file().tiles()) {
                Cell cell = set.cellOf(block.id());
                if (cell != null && removed.contains(cell.part())) continue;
                int newId = newId(set, block.id(), next);
                List<String> lines = new ArrayList<>();
                for (int i = 0; i < block.lines().size(); i++) {
                    String line = block.lines().get(i);
                    if (i == 0) line = TILE_ID.matcher(line).replaceFirst(m -> "<tile id=\"" + newId + "\"");
                    line = FRAME_TILE_ID.matcher(line).replaceAll(
                        m -> "tileid=\"" + newId(set, Integer.parseInt(m.group(1)), next) + "\"");
                    lines.add(line);
                }
                if (set.part() != null) addAnimationGroup(lines, set.part());
                if (result.put(newId, lines) != null) {
                    throw new IllegalStateException("两个旧瓦片被映射到同一新编号 " + newId);
                }
            }
        }
        return result;
    }

    /** 迁移笔刷条目和地形集、颜色的代表瓦片，保留角线颜色索引与 -1 哨兵。 */
    private static List<String> remapWangSets(Map<String, OldSet> olds, PackConfig next) {
        List<String> result = new ArrayList<>();
        for (OldSet set : olds.values()) {
            for (String line : set.file().wangSets()) {
                String tag = line.stripLeading();
                if (tag.startsWith("<wangtile ") || tag.startsWith("<wangcolor ") || tag.startsWith("<wangset ")) {
                    line = WANG_TILE_REFERENCE.matcher(line).replaceAll(match -> {
                        int oldId = Integer.parseInt(match.group(2));
                        if (oldId == -1) return match.group();
                        return match.group(1) + newId(set, oldId, next) + match.group(3);
                    });
                }
                result.add(line);
            }
        }
        return result;
    }

    /**
     * 给来自独立零件 tsx 的瓦片块里的 TileAnimation 属性补上 group（取零件名），
     * 让多个角色合进同一 tsx 后引擎仍能分清各自的动画和碰撞；已有 group 的不改。
     *
     * @param lines 瓦片块文本行，原地修改
     * @param part  零件名，作为分组名
     */
    static void addAnimationGroup(List<String> lines, String part) {
        for (int i = 0; i < lines.size(); i++) {
            if (!lines.get(i).contains("<property name=\"TileAnimation\"")) continue;
            int open = i + 1;
            while (open < lines.size() && !lines.get(open).strip().equals("<properties>")) open++;
            if (open + 1 >= lines.size()) return;
            boolean hasGroup = false;
            for (int j = open + 1; j < lines.size() && !lines.get(j).strip().equals("</properties>"); j++) {
                hasGroup |= lines.get(j).contains("name=\"group\"");
            }
            if (hasGroup) continue;
            String next = lines.get(open + 1);
            String indent = next.substring(0, next.length() - next.stripLeading().length());
            lines.add(open + 1, indent + "<property name=\"group\" value=\"" + part + "\" />");
        }
    }

    /**
     * 计算旧图集里某个本地编号在新布局中的编号。
     *
     * @param set   旧图集
     * @param oldId 旧本地编号
     * @param next  新布局
     * @return 新本地编号
     */
    private static int newId(OldSet set, int oldId, PackConfig next) {
        Cell cell = set.cellOf(oldId);
        String from = set.file().path().getFileName().toString();
        if (cell == null) throw new IllegalStateException(from + " 的瓦片 " + oldId + " 不在任何零件格子内");
        int id = next.idOf(cell);
        if (id < 0) {
            throw new IllegalStateException("零件 " + cell.part() + " 已不含第 " + (cell.row() + 1) + " 行第 "
                + (cell.col() + 1) + " 列（来自 " + from + " 的瓦片 " + oldId + "），不能缩小已使用的格子");
        }
        return id;
    }

    /**
     * 重映射一张 tmx：重排 tileset 引用并翻译所有 gid，同时逐格核对像素。
     *
     * @param text        tmx 全文
     * @param groupSource 合并后的 tsx 文件名
     * @param olds        旧图集
     * @param next        新布局
     * @param merged      新合并图
     * @param report      错误与警告收集器
     * @param memo        原始 gid 到新 gid 的缓存，同时用于统计
     * @return 改写后的 tmx 全文
     * @throws IOException 读取其他 tsx 失败时抛出
     */
    private String remapMap(String text, String groupSource, Map<String, OldSet> olds, PackConfig next,
                            BufferedImage merged, Report report, Map<Long, Long> memo) throws IOException {
        List<Ref> refs = TmxMap.refs(text);
        Map<String, Integer> counts = new HashMap<>();
        for (Ref ref : refs) {
            OldSet set = olds.get(ref.source());
            counts.put(ref.source(), set != null ? set.file().tileCount()
                : tileCountOf(tiled.resolve(ref.source())));
        }
        List<Ref> newRefs = new ArrayList<>();
        Map<String, Long> newFirst = new HashMap<>();
        long cursor = refs.get(0).firstGid();
        for (Ref ref : refs) {
            boolean grouped = olds.containsKey(ref.source());
            String source = grouped ? groupSource : ref.source();
            if (grouped && newFirst.containsKey(groupSource)) continue;
            if (newFirst.put(source, cursor) != null) throw new IllegalStateException("重复引用 " + source);
            newRefs.add(new Ref(cursor, source));
            cursor += grouped ? next.tileCount() : counts.get(ref.source());
        }
        LongUnaryOperator mapper = raw -> {
            long gid = raw & TmxMap.GID_MASK;
            if (gid == 0) return raw;
            Long cached = memo.get(raw);
            if (cached != null) return cached;
            Ref old = null;
            for (Ref ref : refs) {
                if (gid >= ref.firstGid() && gid < ref.firstGid() + counts.get(ref.source())) {
                    old = ref;
                    break;
                }
            }
            if (old == null) throw new IllegalStateException("gid " + gid + " 不在任何 tileset 范围内");
            int local = (int) (gid - old.firstGid());
            OldSet set = olds.get(old.source());
            long result;
            if (set == null) {
                result = newFirst.get(old.source()) + local;
            } else {
                int newId = newId(set, local, next);
                result = newFirst.get(groupSource) + newId;
                checkPixels(set, local, merged, newId, next, report);
            }
            result |= raw & TmxMap.FLAG_MASK;
            memo.put(raw, result);
            return result;
        };
        return TmxMap.replaceRefs(TmxMap.mapGids(text, mapper), newRefs);
    }

    /**
     * 核对旧格子与新格子的像素一致：旧独立零件必须完全一致（报错），旧合并图允许一致性变化（警告，可能是重画）。
     *
     * @param set    旧图集
     * @param oldId  旧本地编号
     * @param merged 新合并图
     * @param newId  新本地编号
     * @param next   新布局
     * @param report 错误与警告收集器
     */
    private static void checkPixels(OldSet set, int oldId, BufferedImage merged, int newId,
                                    PackConfig next, Report report) {
        int tile = next.tile();
        int th = next.tileHeight();
        int columns = set.file().columns();
        int ox = oldId % columns * tile;
        int oy = oldId / columns * th;
        String label = set.file().path().getFileName() + "#" + oldId;
        if (ox + tile > set.image().getWidth() || oy + th > set.image().getHeight()) {
            report.errors.add(label + " 超出其图片范围");
            return;
        }
        if (!sameTile(set.image(), ox, oy, merged, newId % next.columns() * tile, newId / next.columns() * th, tile, th)) {
            String message = label + " 的像素与新图集中的格子不同";
            if (set.part() != null) report.errors.add(message);
            else report.warnings.add(message + "（若是你重画过该格子则属正常）");
        }
    }

    /**
     * 比较两张图中各一个方块的像素；全透明像素不比较 RGB。
     *
     * @param a  图 A
     * @param ax A 中方块左上角 x
     * @param ay A 中方块左上角 y
     * @param b  图 B
     * @param bx B 中方块左上角 x
     * @param by B 中方块左上角 y
     * @param w  方块宽度
     * @param h  方块高度
     * @return 完全一致返回 true
     */
    private static boolean sameTile(BufferedImage a, int ax, int ay, BufferedImage b, int bx, int by, int w, int h) {
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int pa = a.getRGB(ax + x, ay + y);
                int pb = b.getRGB(bx + x, by + y);
                if (pa != pb && !((pa >>> 24) == 0 && (pb >>> 24) == 0)) return false;
            }
        }
        return true;
    }

    /**
     * 把各零件图按布局拼成合并图。
     *
     * @param layout 新布局
     * @param images 零件名到零件图的映射
     * @return 合并后的 ARGB 图
     */
    static BufferedImage compose(PackConfig layout, Map<String, BufferedImage> images) {
        int tile = layout.tile();
        int th = layout.tileHeight();
        BufferedImage merged = new BufferedImage(layout.columns() * tile, layout.totalRows() * th,
            BufferedImage.TYPE_INT_ARGB);
        for (String name : layout.order()) {
            BufferedImage image = images.get(name);
            int w = image.getWidth();
            int h = image.getHeight();
            merged.setRGB(0, layout.part(name).row() * th, w, h, image.getRGB(0, 0, w, h, null, 0, w), 0, w);
        }
        return merged;
    }

    /**
     * 读取 PNG 并转成 ARGB，便于逐像素比较与拼接。
     *
     * @param file PNG 路径
     * @return ARGB 图
     * @throws IOException 读取失败时抛出
     */
    static BufferedImage readArgb(Path file) throws IOException {
        BufferedImage source = ImageIO.read(file.toFile());
        if (source == null) throw new IllegalStateException("无法读取图片：" + file);
        int w = source.getWidth();
        int h = source.getHeight();
        BufferedImage argb = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        argb.setRGB(0, 0, w, h, source.getRGB(0, 0, w, h, null, 0, w), 0, w);
        return argb;
    }

    /**
     * 输出布局与统计摘要，以及全部警告和前 20 条错误。
     *
     * @param next      新布局
     * @param merged    新合并图
     * @param mapCount  需要改写的地图数
     * @param gidCount  被映射的不同 gid 数
     * @param report    错误与警告
     */
    private void printSummary(PackConfig next, BufferedImage merged, int mapCount, int gidCount, Report report) {
        out.println("布局（" + next.columns() + " 列，" + next.totalRows() + " 行，" + next.tileCount() + " 格，图 "
            + merged.getWidth() + "x" + merged.getHeight() + "）：");
        for (String name : next.order()) {
            PackConfig.Part p = next.part(name);
            out.println("  " + name + "：第 " + p.row() + " 行起，" + p.cols() + " 列 x " + p.rows() + " 行");
        }
        out.println("将改写 " + mapCount + " 张地图，映射 " + gidCount + " 种 gid");
        report.warnings.forEach(w -> out.println("警告：" + w));
        report.errors.stream().limit(20).forEach(e -> out.println("错误：" + e));
    }

    /**
     * 全部产物和清理操作统一暂存，提交失败反序回滚；先确定清理名单再修改TSX，避免扫描到中间状态。
     *
     * @param group    组名
     * @param dir      源图文件夹
     * @param next     新布局
     * @param merged   新合并图
     * @param newTiles 新编号到瓦片块文本行
     * @param newWangSets 已同步代表瓦片和笔刷编号的地形集
     * @param newMaps  地图路径到新全文
     * @param olds     旧图集
     * @param removed  删除的源零件名，PSD保留
     * @throws IOException 写入失败时抛出
     */
    private void write(String group, Path dir, PackConfig next, BufferedImage merged,
                       Map<Integer, List<String>> newTiles, List<String> newWangSets, Map<Path, String> newMaps,
                       Map<String, OldSet> olds, List<String> removed) throws IOException {
        StringBuilder tsx = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        tsx.append("<tileset version=\"1.10\" tiledversion=\"1.12.2\" name=\"").append(group)
            .append("\" tilewidth=\"").append(next.tile()).append("\" tileheight=\"").append(next.tileHeight())
            .append("\" tilecount=\"").append(next.tileCount()).append("\" columns=\"").append(next.columns())
            .append("\">\n <image source=\"img/").append(group).append(".png\" width=\"").append(merged.getWidth())
            .append("\" height=\"").append(merged.getHeight()).append("\"/>\n");
        newTiles.values().forEach(lines -> lines.forEach(line -> tsx.append(line).append('\n')));
        if (!newWangSets.isEmpty()) {
            tsx.append(" <wangsets>\n");
            newWangSets.forEach(line -> tsx.append(line).append('\n'));
            tsx.append(" </wangsets>\n");
        }
        tsx.append("</tileset>\n");
        try (FileTransaction transaction = new FileTransaction()) {
            transaction.text(tiled.resolve(group + ".tsx"), tsx.toString());
            transaction.write(tiled.resolve("img/" + group + ".png"), staged -> {
                if (!ImageIO.write(merged, "png", staged.toFile())) throw new IOException("PNG writer is unavailable");
            });
            transaction.write(dir.resolve("pack.properties"), next::save);
            for (Map.Entry<Path, String> map : newMaps.entrySet()) {
                transaction.text(map.getKey(), map.getValue());
            }
            for (OldSet set : olds.values()) {
                if (set.part() == null) continue;
                transaction.delete(set.file().path());
            }
            for (OldSet set : olds.values()) {
                if (set.part() == null) continue;
                Path png = set.file().imagePath();
                if (!Files.exists(dir.resolve(set.part() + ".png")) || imageInUse(png, olds)) continue;
                transaction.delete(png);
                if (Files.exists(dir.resolve(set.part() + ".psd"))) transaction.delete(psdOf(png));
            }
            for (String name : removed) transaction.delete(dir.resolve(name + ".png"));
            transaction.commit();
        }
        out.println("Committed " + group + ".tsx, img/" + group + ".png, pack.properties and " + newMaps.size()
            + " maps; merged source cleanup and " + removed.size() + " part removals completed; reload in Tiled");
    }

    /**
     * 判断某张图片是否仍被保留的TSX引用，忽略本次即将删除的独立TSX。
     *
     * @param image 图片路径
     * @param olds 本次将合并的旧图集，用于排除待删除TSX
     * @return 仍被引用返回 true
     * @throws IOException 读取失败时抛出
     */
    private boolean imageInUse(Path image, Map<String, OldSet> olds) throws IOException {
        try (Stream<Path> files = Files.list(tiled)) {
            for (Path tsx : files.filter(p -> p.toString().endsWith(".tsx")).toList()) {
                if (olds.values().stream().anyMatch(set -> set.part() != null && set.file().path().equals(tsx))) continue;
                Matcher m = Pattern.compile("<image source=\"([^\"]+)\"").matcher(Files.readString(tsx, StandardCharsets.UTF_8));
                if (m.find() && tsx.resolveSibling(m.group(1)).normalize().equals(image)) return true;
            }
        }
        return false;
    }

    /**
     * 与 PNG 同名的 PSD 路径。
     *
     * @param png PNG 路径
     * @return 同目录同名的 .psd 路径
     */
    private static Path psdOf(Path png) {
        String name = png.getFileName().toString();
        return png.resolveSibling(name.substring(0, name.length() - 4) + ".psd");
    }

    /** 图集与零件名仅允许单层文件名，避免输入越过用户选择的素材目录。 */
    private static void checkName(String name) {
        if (name == null || !name.matches("[a-zA-Z0-9_-]+"))
            throw new IllegalArgumentException("Invalid tileset or part name: " + name);
    }

    /** 收集校验阶段的错误（阻止写入）与警告（仅提示）。 */
    private static final class Report {
        final List<String> errors = new ArrayList<>();
        final List<String> warnings = new ArrayList<>();
    }

    /**
     * 一个将被替换的旧图集：旧独立零件（part 非空，用于严格像素核对）或上次合并出的图集（layout 非空）。
     *
     * @param file   旧 tsx
     * @param image  旧图片
     * @param part   独立零件名；合并图集时为 null
     * @param layout 合并图集的布局记录；独立零件时为 null
     */
    private record OldSet(TilesetFile file, BufferedImage image, String part, PackConfig layout) {
        /**
         * 旧本地编号对应的零件格子。
         *
         * @param id 旧本地编号
         * @return 格子；不属于任何零件时返回 null
         */
        Cell cellOf(int id) {
            if (part != null) {
                if (id < 0 || id >= file.tileCount()) return null;
                return new Cell(part, id / file.columns(), id % file.columns());
            }
            return layout.cellOf(id);
        }
    }
}
