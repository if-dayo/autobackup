package com.example.autobackup;

import java.io.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.*;

/** Minecraft-independent file logic. */
public final class BackupStore {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss");

    public static String safeName(String name) {
        String s = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").replaceAll("[. ]+$", "").strip();
        if (s.length() > 60) s = s.substring(0, 60).strip();
        return s.isEmpty() ? "world" : s;
    }

    /** Copies the world into an empty staging directory. Any error aborts the backup. */
    public static void snapshot(Path world, Path staging) throws IOException {
        delete(staging);
        Files.createDirectories(staging);
        Files.walkFileTree(world, new SimpleFileVisitor<>() {
            @Override public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes a) throws IOException {
                Files.createDirectories(staging.resolve(world.relativize(d)));
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult visitFile(Path f, BasicFileAttributes a) throws IOException {
                if (!f.getFileName().toString().equals("session.lock"))
                    Files.copy(f, staging.resolve(world.relativize(f)));
                return FileVisitResult.CONTINUE;
            }
        });
    }

    /** temp zip -> verify -> atomic rename -> only then prune old backups. */
    public static Path publish(Path staging, Path dir, String worldName, LocalDateTime now, int max) throws IOException {
        Files.createDirectories(dir);
        String prefix = safeName(worldName) + "_";
        String base = prefix + TIME.format(now);
        Path target = dir.resolve(base + ".zip");
        for (int i = 2; Files.exists(target); i++) target = dir.resolve(base + "_" + i + ".zip");
        Path tmp = dir.resolve(base + ".zip.tmp");
        try {
            Map<String, long[]> expected = new HashMap<>();
            List<Path> files;
            try (Stream<Path> s = Files.walk(staging)) { files = s.filter(Files::isRegularFile).toList(); }
            if (files.isEmpty()) throw new IOException("nothing to back up");
            try (ZipOutputStream zip = new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(tmp)))) {
                zip.setLevel(Deflater.BEST_SPEED);
                byte[] buf = new byte[65536];
                for (Path f : files) {
                    String entry = staging.relativize(f).toString().replace('\\', '/');
                    zip.putNextEntry(new ZipEntry(entry));
                    CRC32 crc = new CRC32();
                    long size = 0;
                    try (InputStream in = Files.newInputStream(f)) {
                        for (int n; (n = in.read(buf)) > 0; ) { zip.write(buf, 0, n); crc.update(buf, 0, n); size += n; }
                    }
                    zip.closeEntry();
                    expected.put(entry, new long[] { size, crc.getValue() });
                }
            }
            verify(tmp, expected);
            try (FileChannel c = FileChannel.open(tmp, StandardOpenOption.WRITE)) { c.force(true); }
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(tmp);
        }
        prune(dir, prefix, max, target);
        return target;
    }

    static void verify(Path zip, Map<String, long[]> expected) throws IOException {
        try (ZipFile z = new ZipFile(zip.toFile())) {
            if (z.size() != expected.size()) throw new IOException("entry count mismatch");
            byte[] buf = new byte[65536];
            for (var e : expected.entrySet()) {
                ZipEntry entry = z.getEntry(e.getKey());
                if (entry == null) throw new IOException("missing " + e.getKey());
                CRC32 crc = new CRC32();
                long size = 0;
                try (InputStream in = z.getInputStream(entry)) {
                    for (int n; (n = in.read(buf)) > 0; ) { crc.update(buf, 0, n); size += n; }
                }
                if (size != e.getValue()[0] || crc.getValue() != e.getValue()[1])
                    throw new IOException("corrupt entry " + e.getKey());
            }
        }
    }

    /** Deletes only files matching this mod's naming pattern; never the one just made. */
    static void prune(Path dir, String prefix, int max, Path keep) throws IOException {
        Pattern p = Pattern.compile(Pattern.quote(prefix) + "\\d{4}-\\d\\d-\\d\\d_\\d\\d-\\d\\d-\\d\\d(_\\d+)?\\.zip");
        List<Path> old;
        try (Stream<Path> s = Files.list(dir)) {
            old = new ArrayList<>(s.filter(f -> !f.equals(keep) && p.matcher(f.getFileName().toString()).matches())
                    .sorted(Comparator.comparing(f -> f.getFileName().toString())).toList());
        }
        for (int i = 0; i < old.size() - (Math.max(1, max) - 1); i++) Files.delete(old.get(i));
    }

    public static void delete(Path root) throws IOException {
        if (!Files.exists(root)) return;
        try (Stream<Path> s = Files.walk(root)) {
            for (Path p : s.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);
        }
    }
}
