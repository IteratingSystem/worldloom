package org.worldloom.devtools.framework;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.BitmapFont;
import com.badlogic.gdx.graphics.g2d.TextureAtlas;
import com.badlogic.gdx.graphics.g2d.freetype.FreeTypeFontGenerator;
import com.badlogic.gdx.graphics.g2d.freetype.FreeTypeFontGenerator.FreeTypeBitmapFontData;
import com.badlogic.gdx.graphics.g2d.freetype.FreeTypeFontGenerator.FreeTypeFontParameter;
import com.badlogic.gdx.scenes.scene2d.ui.Skin;
import com.badlogic.gdx.utils.Json;
import com.badlogic.gdx.utils.JsonValue;
import com.badlogic.gdx.utils.Json.ReadOnlySerializer;

/**
 * 构造支持中文的 VisUI 皮肤：沿用 VisUI 自带的 x1 皮肤样式，但把所有位图字体换成按需生成字形的 FreeType 字体。
 * VisUI 自带字体没有中日韩字形，不替换会显示方块。
 */
public final class CjkSkin extends Skin {
    private static final String ATLAS = "com/kotcrab/vis/ui/skin/x1/uiskin.atlas";
    private static final String JSON = "com/kotcrab/vis/ui/skin/x1/uiskin.json";
    /** 候选字体，靠前优先；最后回退到项目传入的字体文件。 */
    private static final String[] FONTS = {
        "C:/Windows/Fonts/msyh.ttc", "C:/Windows/Fonts/simhei.ttf", "C:/Windows/Fonts/simsun.ttc",
        "/System/Library/Fonts/PingFang.ttc", "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc",
    };


    private final FreeTypeBitmapFontData data = new FreeTypeBitmapFontData();
    private FreeTypeFontGenerator generator;
    private BitmapFont font;
    private boolean disposed;

    /** 由 Skin 持有图集，关闭时一并回收图集纹理。 */
    private CjkSkin(TextureAtlas atlas) {
        super(atlas);
    }

    /**
     * 创建皮肤。必须在 libGDX 已初始化（OpenGL 上下文可用）后调用。
     *
     * @param fontSize 字号（像素）
     * @return 可直接交给 {@code VisUI.load(Skin)} 的皮肤
     * @throws IllegalStateException 找不到任何可用的中文字体时抛出
     */
    public static Skin create(int fontSize, java.nio.file.Path fallback) {
        FileHandle fontFile = findFont(fallback);
        FreeTypeFontParameter parameter = new FreeTypeFontParameter();
        parameter.size = fontSize;
        parameter.incremental = true;
        parameter.minFilter = Texture.TextureFilter.Linear;
        parameter.magFilter = Texture.TextureFilter.Linear;
        CjkSkin skin = new CjkSkin(new TextureAtlas(Gdx.files.classpath(ATLAS)));
        try {
            skin.generator = new FreeTypeFontGenerator(fontFile);
            skin.font = skin.generator.generateFont(parameter, skin.data);
            skin.load(Gdx.files.classpath(JSON));
            return skin;
        } catch (RuntimeException | Error failure) {
            skin.dispose();
            throw failure;
        }
    }

    /** Skin 按名称逐份释放资源，先移除共享字体的所有别名，再统一回收字形页和增量生成器。 */
    @Override
    public void dispose() {
        if (disposed) return;
        disposed = true;
        var fonts = getAll(BitmapFont.class);
        if (fonts != null) {
            var entries = fonts.entries();
            while (entries.hasNext()) {
                if (entries.next().value == font) entries.remove();
            }
        }
        if (font != null) font.dispose();
        data.dispose();
        if (generator != null) generator.dispose();
        super.dispose();
    }

    /**
     * 按候选顺序找第一个存在的字体文件。
     *
     * @return 字体文件句柄
     * @throws IllegalStateException 都不存在时抛出
     */
    private static FileHandle findFont(java.nio.file.Path fallback) {
        for (String path : FONTS) {
            FileHandle file = Gdx.files.absolute(path);
            if (file.exists()) return file;
        }
        if (fallback != null && java.nio.file.Files.isRegularFile(fallback)) return new FileHandle(fallback.toFile());
        throw new IllegalStateException("找不到可用的中文字体，请设置工具字体路径");
    }

    /**
     * 重写皮肤 JSON 读取器：任何位图字体条目都直接返回已生成的中文字体，忽略 JSON 里的 .fnt 文件。
     *
     * @param skinFile 皮肤 JSON 文件
     * @return 带字体替换的读取器
     */
    @Override
    protected Json getJsonLoader(FileHandle skinFile) {
        Json json = super.getJsonLoader(skinFile);
        json.setSerializer(BitmapFont.class, new ReadOnlySerializer<BitmapFont>() {
            /**
             * 忽略条目内容，返回共享的中文字体。
             *
             * @param json     JSON 读取器
             * @param jsonData 字体条目
             * @param type     目标类型
             * @return 共享字体
             */
            @Override
            public BitmapFont read(Json json, JsonValue jsonData, Class type) {
                return font;
            }
        });
        return json;
    }
}
