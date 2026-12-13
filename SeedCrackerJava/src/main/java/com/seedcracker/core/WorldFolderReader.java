package com.seedcracker.core;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Properties;

public final class WorldFolderReader {
    public record WorldInfo(
            Path folder,
            String worldName,
            String mcVersion,
            long worldSeed,
            long hashedSeed,
            SeedSource seedSource,
            String seedText,
            String seedDetail
    ) {}

    private WorldFolderReader() {}

    public static WorldInfo read(Path folder) throws IOException {
        if (folder == null || !Files.isDirectory(folder)) {
            throw new IOException("不是有效目录：" + folder);
        }

        Optional<ServerProps> props = readServerProperties(folder)
                .or(() -> folder.getParent() == null ? Optional.empty() : readServerProperties(folder.getParent()));
        List<String> warnings = new ArrayList<>();
        Optional<LevelDatReader.LevelInfo> levelDat = readLevelDat(folder, warnings);

        String worldName = levelDat.map(LevelDatReader.LevelInfo::levelName)
                .or(() -> props.map(ServerProps::levelName))
                .orElseGet(() -> folder.getFileName().toString());
        String mcVersion = levelDat.map(LevelDatReader.LevelInfo::mcVersion)
                .or(() -> props.map(ServerProps::versionGuess))
                .orElse("1.21.4");

        Long worldSeed = levelDat.map(LevelDatReader.LevelInfo::worldSeed).orElse(null);
        String seedText = props.map(ServerProps::seedText).orElse("");
        String seedDetail;

        if (worldSeed != null) {
            String field = levelDat.map(LevelDatReader.LevelInfo::seedField).orElse("RandomSeed");
            seedDetail = "来自 level.dat 的 " + field;
        } else if (!seedText.isEmpty()) {
            worldSeed = MinecraftSeeds.fromString(seedText);
            seedDetail = "来自 server.properties 的 level-seed（按 Java 文本种子规则）";
        } else {
            String detail = warnings.isEmpty() ? "" : "；level.dat 警告：" + String.join(" / ", warnings);
            throw new IOException("世界文件夹中没有找到种子：level.dat 缺少 Data.RandomSeed / Data.WorldGenSettings.seed，server.properties 也没有可用的 level-seed" + detail);
        }

        return new WorldInfo(
                folder.toAbsolutePath().normalize(),
                worldName,
                mcVersion,
                worldSeed,
                HashedSeeds.toHash(worldSeed),
                SeedSource.WORLD_FOLDER,
                seedText,
                seedDetail + (warnings.isEmpty() ? "" : "；警告：" + String.join(" / ", warnings))
        );
    }

    private static Optional<LevelDatReader.LevelInfo> readLevelDat(Path folder, List<String> warnings) {
        Path file = folder.resolve("level.dat");
        if (!Files.isRegularFile(file)) return Optional.empty();
        try (InputStream in = Files.newInputStream(file)) {
            return Optional.ofNullable(LevelDatReader.read(in));
        } catch (Exception e) {
            warnings.add("无法读取 level.dat：" + rootMessage(e));
            return Optional.empty();
        }
    }

    private static String rootMessage(Throwable error) {
        Throwable current = error;
        while (current.getCause() != null && current.getCause() != current) current = current.getCause();
        String message = current.getMessage();
        return message == null || message.isBlank() ? current.getClass().getSimpleName() : message;
    }

    private static Optional<ServerProps> readServerProperties(Path folder) {
        Path file = folder.resolve("server.properties");
        if (!Files.isRegularFile(file)) return Optional.empty();
        try (var reader = Files.newBufferedReader(file)) {
            Properties properties = new Properties();
            properties.load(reader);
            String levelName = trimToNull(properties.getProperty("level-name"));
            String seedText = trimToNull(properties.getProperty("level-seed"));
            String versionGuess = guessVersion(folder, properties);
            return Optional.of(new ServerProps(levelName, seedText, versionGuess));
        } catch (Exception ignored) {
            return Optional.empty();
        }
    }

    private static String guessVersion(Path folder, Properties properties) {
        String version = trimToNull(properties.getProperty("minecraft-version"));
        if (version != null) return version;
        Path versionFile = folder.resolve("version.dat"); // 第三方兼容标记；原版版本来自 level.dat Data.Version.Name
        if (Files.isRegularFile(versionFile)) {
            try {
                String text = Files.readString(versionFile).trim();
                if (!text.isEmpty()) return text;
            } catch (IOException ignored) {
            }
        }
        return "1.21.4";
    }

    private static String trimToNull(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private record ServerProps(String levelName, String seedText, String versionGuess) {}
}
