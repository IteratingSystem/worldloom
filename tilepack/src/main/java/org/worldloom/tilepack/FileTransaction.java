package org.worldloom.tilepack;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 图集一次操作的文件事务：先暂存完整产物与旧文件，写入失败按反序恢复；仅供工具IO线程使用。 */
final class FileTransaction implements AutoCloseable {
    private final Map<Path, Change> changes = new LinkedHashMap<>();
    private final List<Path> createdDirectories = new ArrayList<>();
    private Path sourceDirectory, targetDirectory;
    private boolean preserveRecovery;

    /** 保存单个目标的原文件备份和待替换文件；没有待替换文件表示删除。 */
    private record Change(Path target, Path backup, Path staged) { }

    /** 向临时文件写入内容，失败不得触碰正式目标。 */
    interface Writer {
        /** 写出完整文件；编码/内容检查由调用方负责。 */
        void write(Path staged) throws IOException;
    }

    /** 创建空事务，不读取或修改正式文件。 */
    FileTransaction() { }

    /** 暂存UTF-8文本，沿用现有格式而不另建事务配置文件。 */
    void text(Path target, String text) throws IOException {
        write(target, staged -> Files.writeString(staged, text, StandardCharsets.UTF_8));
    }

    /** 暂存源文件副本，复制失败时原文件保持不变。 */
    void copy(Path source, Path target) throws IOException {
        write(target, staged -> Files.copy(source, staged, StandardCopyOption.REPLACE_EXISTING));
    }

    /** 记录目标和备份后才执行写入，确保写出中途失败也能清理临时文件。 */
    void write(Path target, Writer writer) throws IOException {
        Change change = prepare(target, true);
        writer.write(change.staged());
    }

    /** 将旧零件清理纳入同一事务，失败时恢复PNG/TSX及布局引用。 */
    void delete(Path target) throws IOException {
        Change existing = changes.get(target.toAbsolutePath().normalize());
        if (existing != null && existing.staged() == null) return;
        if (Files.exists(target)) prepare(target, false);
    }

    /** 暂存一次源目录改名，等文件全部替换成功后再执行；失败可反向移动恢复。 */
    void moveDirectory(Path source, Path target) {
        if (sourceDirectory != null) throw new IllegalStateException("Only one directory move is allowed per transaction");
        sourceDirectory = source.toAbsolutePath().normalize();
        targetDirectory = target.toAbsolutePath().normalize();
    }

    /** 为单个目标保留旧内容，拒绝重复目标、目录和符号链接，避免清理误删其它素材。 */
    private Change prepare(Path path, boolean replacement) throws IOException {
        Path target = path.toAbsolutePath().normalize();
        if (changes.containsKey(target)) throw new IOException("Duplicate transaction target: " + target);
        if (Files.isSymbolicLink(target) || (Files.exists(target) && !Files.isRegularFile(target)))
            throw new IOException("Transaction target must be a regular file: " + target);
        createDirectories(target.getParent());
        Path backup = null, staged = null;
        try {
            if (Files.exists(target)) {
                backup = Files.createTempFile(target.getParent(), ".tilepack-", ".bak");
                Files.copy(target, backup, StandardCopyOption.REPLACE_EXISTING);
            }
            if (replacement) staged = Files.createTempFile(target.getParent(), ".tilepack-", ".new");
            Change change = new Change(target, backup, staged);
            changes.put(target, change);
            return change;
        } catch (IOException error) {
            cleanup(staged); cleanup(backup);
            throw error;
        }
    }

    /** 记录本事务新增的空目录，取消后只删除仍为空的目录。 */
    private void createDirectories(Path directory) throws IOException {
        if (Files.isDirectory(directory)) return;
        createDirectories(directory.getParent());
        Files.createDirectory(directory);
        createdDirectories.add(directory);
    }

    /** 先检查全部旧文件未被外部改动，再提交；任一步IO失败反序恢复已经尝试替换的目标。 */
    void commit() throws IOException {
        for (Change change : changes.values()) {
            boolean unchanged = change.backup() == null ? !Files.exists(change.target())
                : !Files.isSymbolicLink(change.target()) && Files.isRegularFile(change.target())
                    && Files.mismatch(change.target(), change.backup()) == -1;
            if (!unchanged) throw new IOException("File changed while preparing TilePack output: " + change.target());
        }
        if (sourceDirectory != null && (!Files.isDirectory(sourceDirectory) || Files.exists(targetDirectory)))
            throw new IOException("Directory rename preconditions changed: " + sourceDirectory + " -> " + targetDirectory);
        List<Change> attempted = new ArrayList<>();
        boolean movedDirectory = false;
        try {
            for (Change change : changes.values()) {
                attempted.add(change);
                if (change.staged() == null) Files.delete(change.target());
                else replace(change.staged(), change.target());
            }
            if (sourceDirectory != null) {
                Files.move(sourceDirectory, targetDirectory);
                movedDirectory = true;
            }
        } catch (IOException | RuntimeException failure) {
            if (movedDirectory) try { Files.move(targetDirectory, sourceDirectory); }
            catch (IOException rollback) { preserveRecovery = true; failure.addSuppressed(rollback); }
            for (int i = attempted.size() - 1; i >= 0; i--) {
                Change change = attempted.get(i);
                try {
                    if (change.backup() == null) Files.deleteIfExists(change.target());
                    else Files.copy(change.backup(), change.target(), StandardCopyOption.REPLACE_EXISTING);
                } catch (IOException rollback) { preserveRecovery = true; failure.addSuppressed(rollback); }
            }
            throw new IOException(preserveRecovery
                ? "TilePack failed and rollback was incomplete; .tilepack-*.bak recovery files were preserved"
                : "TilePack failed; all attempted file changes were rolled back: " + failure.getMessage(), failure);
        }
    }

    /** 单文件优先原子替换；文件系统不支持时使用普通替换，外层仍负责事务回滚。 */
    private static void replace(Path source, Path target) throws IOException {
        try { Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
        catch (AtomicMoveNotSupportedException unsupported) { Files.move(source, target, StandardCopyOption.REPLACE_EXISTING); }
    }

    /** 清理失败只报告残留路径，不把已提交或已回滚的操作误报成另一次事务失败。 */
    private static void cleanup(Path path) {
        if (path == null) return;
        try { Files.deleteIfExists(path); }
        catch (IOException error) { System.err.println("TilePack temporary cleanup failed: " + path + " (" + error.getMessage() + ")"); }
    }

    /** 释放暂存和备份；恢复不完整时保留所有备份，避免破坏人工恢复依据。 */
    @Override public void close() {
        if (preserveRecovery) return;
        for (Change change : changes.values()) { cleanup(change.staged()); cleanup(change.backup()); }
        for (int i = createdDirectories.size() - 1; i >= 0; i--) {
            Path directory = createdDirectories.get(i);
            try (var files = Files.list(directory)) {
                if (files.findAny().isPresent()) continue;
            } catch (IOException ignored) { continue; }
            cleanup(directory);
        }
    }
}
