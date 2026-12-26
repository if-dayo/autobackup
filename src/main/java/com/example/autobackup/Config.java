package com.example.autobackup;

import com.google.gson.GsonBuilder;
import java.io.IOException;
import java.nio.file.*;

public final class Config {
    public boolean enabled = true;
    public int intervalMinutes = 1;
    public int maxBackups = 5;

    static Config load(Path file) {
        if (!Files.exists(file)) { Config c = new Config(); c.save(file); return c; }
        try {
            Config c = new GsonBuilder().create().fromJson(Files.readString(file), Config.class);
            if (c == null) throw new IOException("empty config");
            c.intervalMinutes = Math.clamp(c.intervalMinutes, 1, 60);
            c.maxBackups = Math.clamp(c.maxBackups, 1, 100);
            return c;
        } catch (Exception e) {
            // A broken config must not silently lower the limit and delete backups.
            AutoBackupMod.LOG.error("Bad config; auto backup disabled until fixed: {}", file, e);
            Config c = new Config();
            c.enabled = false;
            return c;
        }
    }

    void save(Path file) {
        try {
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(tmp, new GsonBuilder().setPrettyPrinting().create().toJson(this));
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            AutoBackupMod.LOG.error("Could not save config", e);
        }
    }
}
