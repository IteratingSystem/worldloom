package org.worldloom.devtools.packaging;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.zip.*;

/** 可独立调用的 Windows 打包任务，传入 JDK 根目录，返回日志与产物路径。 */
@FunctionalInterface
public interface WindowsPackage {
    /** 仅构建和验证，绝不启动生成的程序。 */
    String build(Path jdk) throws IOException;

    /** 使用项目已有的 PowerShell 打包脚本，保留项目专用构建、资源检查和发布说明。 */
    static WindowsPackage script(Path root, Path script) {
        Path path = root.resolve(script).toAbsolutePath().normalize();
        return jdk -> {
            checkJdk(jdk);
            if (!Files.isRegularFile(path)) throw new IOException("找不到打包脚本：" + path);
            return execute(root, List.of("powershell.exe", "-NoProfile", "-NonInteractive", "-ExecutionPolicy",
                "Bypass", "-File", path.toString(), "-JdkPath", jdk.toAbsolutePath().toString()));
        };
    }

    /** 直接处理自带依赖和 Main-Class 的可执行 JAR，无需项目脚本。 */
    static WindowsPackage jar(Path jar, String name, String version, Path output, Path icon) {
        if (!name.matches("[\\p{L}\\p{N}_ -]+") || name.isBlank()) throw new IllegalArgumentException("Invalid application name");
        return jdk -> {
            checkJdk(jdk);
            if (!Files.isRegularFile(jar)) throw new IOException("找不到可执行 JAR：" + jar);
            String stamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS").format(LocalDateTime.now());
            Path destination = Files.createDirectories(output.toAbsolutePath());
            Path job = Files.createDirectory(destination.resolve(stamp));
            Path input = Files.createDirectory(job.resolve("input"));
            Files.copy(jar, input.resolve(jar.getFileName()));
            var command = new ArrayList<>(List.of(jdk.toAbsolutePath().resolve("bin/jpackage.exe").toString(),
                "--type", "app-image", "--input", input.toString(), "--dest", "output",
                "--name", name, "--app-version", version, "--main-jar", jar.getFileName().toString(),
                "--add-modules", "ALL-MODULE-PATH", "--java-options", "-Dfile.encoding=UTF-8"));
            if (icon != null) command.addAll(List.of("--icon", icon.toAbsolutePath().toString()));
            String log = execute(job, command);
            Path root = job.resolve("output"), app = root.resolve(name), exe = app.resolve(name + ".exe");
            if (!Files.isRegularFile(exe) || !Files.isRegularFile(app.resolve("runtime/release")))
                throw new IOException("便携包缺少 EXE 或运行时");
            Path zip = destination.resolve(name + "-win-x64-" + stamp + ".zip");
            MessageDigest sha;
            try { sha = MessageDigest.getInstance("SHA-256"); }
            catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
            Path part = job.resolve("archive.partial");
            try (var out = new ZipOutputStream(new DigestOutputStream(Files.newOutputStream(part), sha));
                 var paths = Files.walk(app)) {
                for (Path file : paths.filter(Files::isRegularFile).toList()) {
                    out.putNextEntry(new ZipEntry(root.relativize(file).toString().replace('\\', '/')));
                    Files.copy(file, out);
                    out.closeEntry();
                }
            }
            Files.move(part, zip);
            return log + "\nEXE: " + exe + "\nZIP: " + zip + "\nSHA256: " + HexFormat.of().formatHex(sha.digest());
        };
    }

    /** 在创建输出目录前验证当前平台、架构和打包工具。 */
    private static void checkJdk(Path jdk) throws IOException {
        Properties properties = new Properties();
        try (var in = Files.newInputStream(jdk.resolve("release"))) { properties.load(in); }
        String version = properties.getProperty("JAVA_VERSION", "").replace("\"", "");
        if (!properties.getProperty("OS_NAME","").contains("Windows")
            || !properties.getProperty("OS_ARCH","").matches("\"?(amd64|x86_64)\"?")
            || Runtime.Version.parse(version).feature() < 21 || !Files.isRegularFile(jdk.resolve("bin/jpackage.exe")))
            throw new IOException("请选择包含 jpackage.exe 的 Windows x64 JDK 21 或更新版本");
    }

    /** 直接传参数列表并合并错误输出，失败保留完整诊断。 */
    private static String execute(Path root, List<String> command) throws IOException {
        Process process = new ProcessBuilder(command).directory(root.toFile()).redirectErrorStream(true).start();
        try {
            String text;
            try (var stream = process.getInputStream()) { text = new String(stream.readAllBytes(), StandardCharsets.UTF_8); }
            if (process.waitFor() != 0) throw new IOException(text);
            return text;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("打包等待被中断", interrupted);
        }
    }
}
