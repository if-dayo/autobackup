import com.example.autobackup.BackupStore;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.util.zip.ZipFile;

public class BackupStoreTest {
    static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
        System.out.println("PASS " + what);
    }
    static long zips(Path d) throws Exception {
        try (var s = Files.list(d)) { return s.filter(p -> p.toString().endsWith(".zip")).count(); }
    }
    public static void main(String[] args) throws Exception {
        Path t = Files.createTempDirectory("bk"), w = t.resolve("w"), st = t.resolve("st");
        Files.createDirectories(w.resolve("region"));
        Files.writeString(w.resolve("level.dat"), "level");
        Files.write(w.resolve("region/r.0.0.mca"), new byte[200_000]);
        Files.writeString(w.resolve("session.lock"), "x");
        Path a = t.resolve("a"), b = t.resolve("b");
        var time = LocalDateTime.of(2026, 12, 26, 12, 30);
        BackupStore.snapshot(w, st);
        for (int i = 0; i < 5; i++) BackupStore.publish(st, b, "B", time.plusMinutes(i), 5);
        for (int i = 0; i < 7; i++) BackupStore.publish(st, a, "A", time.plusMinutes(i), 5);
        check(zips(a) == 5, "limit of 5");
        check(!Files.exists(a.resolve("A_2026-12-26_12-30-00.zip")) && !Files.exists(a.resolve("A_2026-12-26_12-31-00.zip"))
                && Files.exists(a.resolve("A_2026-12-26_12-32-00.zip")), "oldest deleted first");
        check(zips(b) == 5, "other world untouched");
        try (var z = new ZipFile(a.resolve("A_2026-12-26_12-36-00.zip").toFile())) {
            check(z.getEntry("region/r.0.0.mca").getSize() == 200_000 && z.getEntry("session.lock") == null, "zip contents");
        }
        boolean failed = false;
        try { BackupStore.publish(t.resolve("missing"), a, "A", time.plusHours(1), 1); }
        catch (Exception e) { failed = true; }
        check(failed && zips(a) == 5, "failure keeps old backups");
        try (var s = Files.list(a)) { check(s.noneMatch(p -> p.toString().endsWith(".tmp")), "no temp left"); }
        Files.writeString(a.resolve("my-manual-save.zip"), "keep");
        BackupStore.publish(st, a, "A", time.plusHours(2), 1);
        check(zips(a) == 2 && Files.exists(a.resolve("my-manual-save.zip")), "unrelated files kept");
        check(BackupStore.safeName("a/b:c*?").equals("a_b_c__"), "safe file name");
    }
}
