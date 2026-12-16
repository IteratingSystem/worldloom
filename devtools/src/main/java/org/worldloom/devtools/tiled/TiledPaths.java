package org.worldloom.devtools.tiled;

import java.nio.file.Path;

/**
 * 图集工具用到的三个路径，作为各页面输入框的默认值。
 *
 * @param tiled    含 tmx/tsx/img 的 Tiled 目录
 * @param art      图集源图根目录（其下每个子目录是一个图集组）
 * @param scanRoot 改组名后扫描旧名残留的根目录，其下的预设子目录会被扫描
 */
public record TiledPaths(Path tiled, Path art, Path scanRoot, java.util.List<String> scanDirs) {
    /** 不提供扫描列表时采用通用项目结构。 */
    public TiledPaths(Path tiled, Path art, Path scanRoot) {
        this(tiled, art, scanRoot, org.worldloom.tilepack.TilePack.DEFAULT_SCAN_DIRS);
    }
}
