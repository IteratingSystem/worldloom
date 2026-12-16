package org.worldloom.tilepack;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.function.LongUnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * 对 tmx 做文本级编辑：改写 tileset 引用列表，并批量映射图层数据与对象里的 gid。
 * 只替换必要片段，其余内容原样保留，避免重排 Tiled 写出的格式。
 * 支持 base64（无压缩或 zlib）与 csv 图层；其他编码直接报错。LF 与 CRLF 换行都支持，改写时保持原换行。
 */
final class TmxMap {
    /** 一条 tileset 引用：起始 gid 与外部 tsx 文件名。 */
    record Ref(long firstGid, String source) { }

    static final long FLAG_MASK = 0xF0000000L;
    static final long GID_MASK = 0x0FFFFFFFL;

    private static final Pattern TILESET_LINE = Pattern.compile(
        "^([ \\t]*)<tileset firstgid=\"(\\d+)\" source=\"([^\"]+)\"/>[ \\t]*(\\r?\\n)", Pattern.MULTILINE);
    private static final Pattern DATA = Pattern.compile(
        "<data encoding=\"([a-z0-9]+)\"(?: compression=\"([a-z0-9]+)\")?>(.*?)</data>", Pattern.DOTALL);
    private static final Pattern OBJECT_GID = Pattern.compile("(<object\\b[^>]*?\\bgid=\")(\\d+)(\")");

    private TmxMap() { }

    /**
     * 读取 tileset 引用列表；要求全部是外部 tsx 且连续排列。
     *
     * @param text tmx 全文
     * @return 引用列表（文件中的先后顺序）
     */
    static List<Ref> refs(String text) {
        List<Ref> refs = new ArrayList<>();
        Matcher m = TILESET_LINE.matcher(text);
        int expectedStart = -1;
        while (m.find()) {
            if (expectedStart >= 0 && m.start() != expectedStart) {
                throw new IllegalStateException("tileset 引用不连续，无法安全改写");
            }
            expectedStart = m.end();
            refs.add(new Ref(Long.parseLong(m.group(2)), m.group(3)));
        }
        int total = text.split("<tileset ", -1).length - 1;
        if (total != refs.size()) throw new IllegalStateException("存在内嵌或非常规 tileset 写法");
        return refs;
    }

    /**
     * 用新的引用列表替换原来的整段 tileset 行。
     *
     * @param text    tmx 全文
     * @param newRefs 新引用列表
     * @return 改写后的全文
     */
    static String replaceRefs(String text, List<Ref> newRefs) {
        Matcher m = TILESET_LINE.matcher(text);
        if (!m.find()) throw new IllegalStateException("没有 tileset 引用可替换");
        int start = m.start();
        String indent = m.group(1);
        String eol = m.group(4);
        int end = m.end();
        while (m.find()) end = m.end();
        StringBuilder block = new StringBuilder();
        for (Ref r : newRefs) {
            block.append(indent).append("<tileset firstgid=\"").append(r.firstGid())
                .append("\" source=\"").append(r.source()).append("\"/>").append(eol);
        }
        return text.substring(0, start) + block + text.substring(end);
    }

    /**
     * 对图层数据与对象 gid 逐个映射；翻转标志位由 mapper 自行保留。
     *
     * @param text   tmx 全文
     * @param mapper 原始 gid（含翻转位，无符号）到新 gid 的映射，0 应原样返回
     * @return 改写后的全文
     */
    static String mapGids(String text, LongUnaryOperator mapper) {
        if (text.contains("<tile gid=")) throw new IllegalStateException("不支持 XML 编码的图层数据");
        Matcher m = DATA.matcher(text);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String body = m.group(3);
            String core = body.strip();
            int lead = body.indexOf(core);
            String mapped = mapData(m.group(1), m.group(2), core, mapper);
            String replacement = "<data encoding=\"" + m.group(1) + "\""
                + (m.group(2) != null ? " compression=\"" + m.group(2) + "\"" : "") + ">"
                + body.substring(0, lead) + mapped + body.substring(lead + core.length()) + "</data>";
            m.appendReplacement(out, Matcher.quoteReplacement(replacement));
        }
        m.appendTail(out);
        Matcher o = OBJECT_GID.matcher(out.toString());
        StringBuilder result = new StringBuilder();
        while (o.find()) {
            long mapped = mapper.applyAsLong(Long.parseLong(o.group(2)));
            o.appendReplacement(result, Matcher.quoteReplacement(o.group(1) + mapped + o.group(3)));
        }
        o.appendTail(result);
        return result.toString();
    }

    /**
     * 映射单个图层的数据体。
     *
     * @param encoding    encoding 属性
     * @param compression compression 属性，可为 null
     * @param core        去掉首尾空白的数据文本
     * @param mapper      gid 映射
     * @return 映射后的数据文本
     */
    private static String mapData(String encoding, String compression, String core, LongUnaryOperator mapper) {
        if (encoding.equals("csv")) {
            Matcher n = Pattern.compile("\\d+").matcher(core);
            StringBuilder sb = new StringBuilder();
            while (n.find()) {
                n.appendReplacement(sb, Long.toString(mapper.applyAsLong(Long.parseLong(n.group()))));
            }
            n.appendTail(sb);
            return sb.toString();
        }
        if (!encoding.equals("base64") || (compression != null && !compression.equals("zlib"))) {
            throw new IllegalStateException("不支持的图层编码：" + encoding + "/" + compression);
        }
        byte[] raw = Base64.getMimeDecoder().decode(core);
        if (compression != null) raw = inflate(raw);
        ByteBuffer in = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        ByteBuffer out = ByteBuffer.allocate(raw.length).order(ByteOrder.LITTLE_ENDIAN);
        while (in.remaining() >= 4) {
            out.putInt((int) mapper.applyAsLong(Integer.toUnsignedLong(in.getInt())));
        }
        byte[] bytes = out.array();
        if (compression != null) bytes = deflate(bytes);
        return Base64.getEncoder().encodeToString(bytes);
    }

    /**
     * zlib 解压。
     *
     * @param data 压缩数据
     * @return 原始字节
     */
    private static byte[] inflate(byte[] data) {
        Inflater inflater = new Inflater();
        inflater.setInput(data);
        ByteArrayOutputStream out = new ByteArrayOutputStream(data.length * 4);
        byte[] buffer = new byte[8192];
        try {
            while (!inflater.finished()) {
                int n = inflater.inflate(buffer);
                if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) {
                    throw new IllegalStateException("图层 zlib 数据不完整");
                }
                out.write(buffer, 0, n);
            }
        } catch (DataFormatException e) {
            throw new IllegalStateException("图层 zlib 数据损坏", e);
        } finally {
            inflater.end();
        }
        return out.toByteArray();
    }

    /**
     * zlib 压缩。
     *
     * @param data 原始字节
     * @return 压缩数据
     */
    private static byte[] deflate(byte[] data) {
        Deflater deflater = new Deflater();
        deflater.setInput(data);
        deflater.finish();
        ByteArrayOutputStream out = new ByteArrayOutputStream(data.length / 4 + 64);
        byte[] buffer = new byte[8192];
        while (!deflater.finished()) out.write(buffer, 0, deflater.deflate(buffer));
        deflater.end();
        return out.toByteArray();
    }
}
