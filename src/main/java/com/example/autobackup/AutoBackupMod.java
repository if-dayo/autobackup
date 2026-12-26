package com.example.autobackup;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import net.minecraft.server.permissions.PermissionCheck;
import net.minecraft.server.permissions.Permissions;

import java.io.IOException;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.util.UUID;
import java.util.concurrent.*;

public final class AutoBackupMod implements ModInitializer {
    static final Logger LOG = LoggerFactory.getLogger("autobackup");
    private final Path configFile = FabricLoader.getInstance().getConfigDir().resolve("autobackup.json");
    private Config config;
    private ExecutorService worker;
    private Future<?> running;
    private long lastStart;

    @Override
    public void onInitialize() {
        config = Config.load(configFile);
        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            worker = Executors.newSingleThreadExecutor(r -> new Thread(r, "autobackup"));
            running = null;
            lastStart = System.nanoTime();
        });
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (config.enabled && System.nanoTime() - lastStart >= TimeUnit.MINUTES.toNanos(config.intervalMinutes))
                backup(server);
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            if (worker == null) return;
            worker.shutdown();
            try {
                while (!worker.awaitTermination(1, TimeUnit.MINUTES)) LOG.info("Waiting for backup to finish...");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        CommandRegistrationCallback.EVENT.register((dispatcher, context, selection) -> dispatcher.register(commands()));
    }

    /** Runs on the server thread, so the world cannot change while it is copied. */
    private boolean backup(MinecraftServer server) {
        if (worker == null || (running != null && !running.isDone())) return false;
        lastStart = System.nanoTime();
        try {
            Path world = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize();
            String name = world.getFileName().toString();
            // flush = true waits for pending chunk/data writes
            if (!server.saveEverything(true, true, true)) throw new IOException("world save failed");
            Path root = FabricLoader.getInstance().getGameDir().resolve("autobackups");
            Path dir = root.resolve(BackupStore.safeName(name) + "-" + worldId(world));
            Path staging = dir.resolve(".staging");
            BackupStore.snapshot(world, staging);
            int max = config.maxBackups;
            LocalDateTime now = LocalDateTime.now();
            running = worker.submit(() -> {
                try {
                    LOG.info("Backup created: {}", BackupStore.publish(staging, dir, name, now, max));
                } catch (Throwable t) {
                    LOG.error("Backup failed", t);
                } finally {
                    try { BackupStore.delete(staging); } catch (IOException e) { LOG.warn("Staging cleanup failed", e); }
                }
            });
            return true;
        } catch (Exception e) {
            LOG.error("Backup failed; existing backups were not touched", e);
            return false;
        }
    }

    /** Keeps a deleted-and-recreated world with the same name from sharing backups. */
    private static String worldId(Path world) throws IOException {
        Path file = world.resolve("autobackup-id.txt");
        if (!Files.exists(file)) Files.writeString(file, UUID.randomUUID().toString().substring(0, 8));
        String id = Files.readString(file).strip();
        if (!id.matches("[0-9a-f]{8}")) throw new IOException("invalid " + file);
        return id;
    }

    private com.mojang.brigadier.builder.LiteralArgumentBuilder<CommandSourceStack> commands() {
        var interval = Commands.literal("interval");
        for (int i = 1; i <= 60; i++) {
            int v = i;
            interval.then(Commands.literal(String.valueOf(v)).executes(c -> {
                config.intervalMinutes = v;
                return saved(c.getSource());
            }));
        }
        var max = Commands.literal("max");
        for (int i = 1; i <= 100; i++) {
            int v = i;
            max.then(Commands.literal(String.valueOf(v)).executes(c -> {
                config.maxBackups = v;
                return saved(c.getSource());
            }));
        }
        return Commands.literal("autobackup")
                .requires(Commands.hasPermission(new PermissionCheck.Require(Permissions.COMMANDS_GAMEMASTER)))
                .executes(c -> status(c.getSource()))
                .then(Commands.literal("on").executes(c -> { config.enabled = true; return saved(c.getSource()); }))
                .then(Commands.literal("off").executes(c -> { config.enabled = false; return saved(c.getSource()); }))
                .then(Commands.literal("now").executes(c -> {
                    boolean ok = backup(c.getSource().getServer());
                    c.getSource().sendSuccess(() -> Component.literal(ok ? "백업 시작" : "백업을 시작하지 못함 (로그 확인)"), false);
                    return ok ? 1 : 0;
                }))
                .then(interval)
                .then(max);
    }

    private int saved(CommandSourceStack source) {
        config.save(configFile);
        return status(source);
    }

    private int status(CommandSourceStack source) {
        source.sendSuccess(() -> Component.literal("자동 백업: " + (config.enabled ? "켜짐" : "꺼짐")
                + " / 간격: " + config.intervalMinutes + "분 / 최대: " + config.maxBackups + "개"), false);
        return 1;
    }
}
