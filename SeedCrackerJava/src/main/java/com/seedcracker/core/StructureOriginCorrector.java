package com.seedcracker.core;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;

/**
 * 用已破解的 48 位结构种子反算真实 jigsaw 起点，并校正世界存档里不可信的结构坐标。
 *
 * <p>默认只生成计划（dry-run）；{@link #apply(CorrectionPlan, boolean)} 才写盘，并在写前备份
 * 整个 region 文件。只修改 structures.starts.*.ChunkX/ChunkZ（兼容 ChunkXPos/ChunkZPos），
 * 不改 Children[].BB —— BB 是真实方块几何，改动会破坏一致性。</p>
 */
public final class StructureOriginCorrector {
    private StructureOriginCorrector() {}

    public record Correction(
            StructureKind kind,
            String id,
            String startKey,
            int oldX, int oldZ,
            int newX, int newZ,
            StructureObservation.Origin origin,
            int distance,
            String confidence,
            Path regionFile,
            int chunkIndex,
            String xField,
            String zField
    ) {}

    public record CorrectionPlan(
            Path worldFolder,
            long structureSeed,
            String version,
            List<Correction> corrections,
            List<String> skipped,
            int chunksTouched,
            int alreadyExact
    ) {
        public String dryRunText() {
            StringBuilder sb = new StringBuilder();
            sb.append("结构起点校正计划（dry-run，未写盘）\n");
            sb.append(String.format(Locale.ROOT, "世界=%s  结构种子=%s (0x%s)  版本=%s%n",
                    worldFolder, Long.toUnsignedString(structureSeed),
                    Long.toHexString(structureSeed), version));
            sb.append(String.format(Locale.ROOT, "待校正 %d 条，坐标已精确跳过 %d 条，其他跳过 %d 条，涉及 chunk %d 个%n",
                    corrections.size(), alreadyExact, skipped.size(), chunksTouched));
            for (Correction c : corrections) {
                sb.append(String.format(Locale.ROOT,
                        "  %s: (%d,%d) → (%d,%d)  来源=%s  距离=%d  置信=%s  [%s#%d]%n",
                        c.kind().displayName(), c.oldX(), c.oldZ(), c.newX(), c.newZ(),
                        c.origin(), c.distance(), c.confidence(),
                        c.regionFile().getFileName(), c.chunkIndex()));
            }
            if (!skipped.isEmpty()) {
                sb.append("跳过明细：\n");
                for (String s : skipped) sb.append("  ").append(s).append('\n');
            }
            if (corrections.isEmpty()) sb.append("（无需校正；加 --apply 也不会写盘）\n");
            else sb.append("确认后加 --apply 才会写盘（默认自动备份 region 文件）。\n");
            return sb.toString();
        }
    }

    public record ApplyReport(int chunksWritten, int filesBackedUp, List<String> failures) {
        public boolean ok() { return failures.isEmpty(); }

        public String summary() {
            return String.format(Locale.ROOT,
                    "写回完成：chunk %d 个已改，备份 %d 个 region 文件，失败 %d 项。",
                    chunksWritten, filesBackedUp, failures.size());
        }
    }

    /** 待校正来源集合的解析（CLI 用）。 */
    public static Set<StructureObservation.Origin> parseOrigins(String text) {
        Set<StructureObservation.Origin> out = new TreeSet<>();
        if (text == null || text.isBlank()) {
            out.add(StructureObservation.Origin.PROXY_ESTIMATE);
            out.add(StructureObservation.Origin.PROXY_CENTER);
            out.add(StructureObservation.Origin.UNKNOWN);
            return out;
        }
        for (String part : text.split(",")) {
            String p = part.trim().toUpperCase(Locale.ROOT);
            switch (p) {
                case "ESTIMATE", "PROXY_ESTIMATE" -> out.add(StructureObservation.Origin.PROXY_ESTIMATE);
                case "CENTER", "PROXY_CENTER" -> out.add(StructureObservation.Origin.PROXY_CENTER);
                case "UNKNOWN" -> out.add(StructureObservation.Origin.UNKNOWN);
                case "EXACT", "VANILLA_EXACT" -> out.add(StructureObservation.Origin.VANILLA_EXACT);
                default -> throw new IllegalArgumentException("未知来源：" + part);
            }
        }
        return out;
    }

    /** Java 向零截断的 region 坐标（与 StructureData 一致）。 */
    public static int regionOf(int chunk, int spacing) {
        int x = chunk < 0 ? chunk - spacing + 1 : chunk;
        return x / spacing;
    }

    /**
     * 反算给定 region 内该结构种子下唯一的精确起点。返回 {chunkX, chunkZ}。
     * 与 {@link StructureData#canStart} 的正向公式严格对称。
     */
    public static int[] exactStartForRegion(StructureKind kind, int rx, int rz,
                                            String version, long structureSeed) {
        StructureConfig cfg = StructureConfig.forStructure(kind, version);
        int offset = cfg.offset();
        long base = JavaRandom.regionSeed(0L, rx, rz, cfg.salt);
        JavaRandom random = new JavaRandom(base + structureSeed);
        int ox = random.nextInt(offset);
        int oz = random.nextInt(offset);
        return new int[]{rx * cfg.spacing + ox, rz * cfg.spacing + oz};
    }

    /** 只读生成校正计划，不修改任何文件。 */
    public static CorrectionPlan plan(Path world, long structureSeed, String version,
                                      Set<StructureObservation.Origin> origins, int radius) throws IOException {
        Map<String, StructureObservation.Origin> originByKey = new HashMap<>();
        for (StructureObservation obs : McaStructureScanner.scan(world).observations()) {
            originByKey.putIfAbsent(key(obs.kind(), obs.chunkX(), obs.chunkZ()), obs.origin());
        }
        List<Correction> corrections = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        Set<Integer> touchedChunks = new TreeSet<>();
        int[] alreadyExact = {0};
        List<Path> regionFiles = regionFiles(world);

        for (Path regionFile : regionFiles) {
            byte[] bytes = Files.readAllBytes(regionFile);
            if (bytes.length < 8192) continue; // 空/损坏 region 文件（McaStructureScanner 同样跳过）
            for (int idx = 0; idx < 1024; idx++) {
                int location = readInt(bytes, idx * 4);
                int sectorOffset = location >>> 8;
                int sectorCount = location & 0xFF;
                if (sectorOffset == 0 || sectorCount == 0) continue;
                long start = sectorOffset * 4096L;
                long length = sectorCount * 4096L;
                if (start < 8192 || start + 5L > bytes.length || start + length > bytes.length) continue;
                long payloadLength = Integer.toUnsignedLong(readInt(bytes, (int) start));
                if (payloadLength < 2 || payloadLength > bytes.length - start - 5L) continue;
                int compression = bytes[(int) start + 4] & 0xFF;
                Map<String, Object> root;
                try {
                    byte[] nbt = decompress(bytes, (int) start + 5, (int) payloadLength - 1, compression);
                    root = NbtReader.read(new ByteArrayInputStream(nbt));
                } catch (Exception e) {
                    skipped.add(regionFile.getFileName() + "#" + idx + "：chunk 解析失败（" + e.getMessage() + "）");
                    continue;
                }
                Map<String, Object> starts = startsRoot(root);
                if (starts == null) continue;
                for (Map.Entry<String, Object> entry : starts.entrySet()) {
                    if (!(entry.getValue() instanceof Map<?, ?> rawView)) continue;
                    @SuppressWarnings("unchecked")
                    Map<String, Object> raw = (Map<String, Object>) rawView;
                    String id = NbtReader.string(raw, "id", "ID");
                    if (id == null) id = entry.getKey();
                    if ("INVALID".equals(id)) continue;
                    String shortId = StructureIds.shortId(id);
                    StructureKind kind = StructureIds.kindOf(shortId);
                    if (kind == null || !StructureIds.SUPPORTED_IDS.contains(shortId)) continue;

                    String xField = intField(raw, "ChunkXPos", "ChunkX", "chunkX", "chunk_x");
                    String zField = intField(raw, "ChunkZPos", "ChunkZ", "chunkZ", "chunk_z");
                    if (xField == null || zField == null) continue;
                    int oldX = ((Number) raw.get(xField)).intValue();
                    int oldZ = ((Number) raw.get(zField)).intValue();

                    StructureObservation.Origin origin = originByKey.get(key(kind, oldX, oldZ));
                    if (origin == null) origin = StructureObservation.Origin.UNKNOWN;
                    if (!origins.contains(origin)) continue;

                    StructureConfig cfg;
                    try {
                        cfg = StructureConfig.forStructure(kind, version);
                    } catch (Exception e) {
                        skipped.add(regionFile.getFileName() + "#" + idx + "：" + id
                                + " 版本不支持（" + e.getMessage() + "）");
                        continue;
                    }
                    Correction best = null;
                    int searchRadius = Math.max(radius, origin == StructureObservation.Origin.PROXY_CENTER ? 2 : 1);
                    int crx = regionOf(oldX, cfg.spacing);
                    int crz = regionOf(oldZ, cfg.spacing);
                    int threshold = cfg.spacing * (origin == StructureObservation.Origin.PROXY_CENTER ? 2 : 1);
                    for (int drx = -searchRadius; drx <= searchRadius; drx++) {
                        for (int drz = -searchRadius; drz <= searchRadius; drz++) {
                            int[] precise = exactStartForRegion(kind, crx + drx, crz + drz, version, structureSeed);
                            int distance = Math.abs(precise[0] - oldX) + Math.abs(precise[1] - oldZ);
                            if (distance > threshold) continue;
                            String confidence = distance == 0 ? "EXACT"
                                    : (distance <= cfg.offset() ? "HIGH" : "MEDIUM");
                            Correction candidate = new Correction(kind, id, entry.getKey(), oldX, oldZ,
                                    precise[0], precise[1], origin, distance, confidence,
                                    regionFile, idx, xField, zField);
                            if (best == null || distance < best.distance()
                                    || (distance == best.distance() && candidate.newX() < best.newX())) {
                                best = candidate;
                            }
                        }
                    }
                    if (best == null) {
                        skipped.add(regionFile.getFileName() + "#" + idx + "：" + id
                                + " (" + oldX + "," + oldZ + ") 在阈值 " + threshold + " 内无匹配精确起点");
                    } else if (best.distance() == 0) {
                        // 坐标已精确（vanilla 世界），无需写盘，避免制造无变化的备份。
                        alreadyExact[0]++;
                    } else {
                        corrections.add(best);
                        touchedChunks.add(idx);
                    }
                }
            }
        }
        return new CorrectionPlan(world.toAbsolutePath().normalize(), structureSeed, version,
                List.copyOf(corrections), List.copyOf(skipped), touchedChunks.size(), alreadyExact[0]);
    }

    /** 执行写回；返回备份/改写统计与失败项。任何失败都不会写入对应 region 文件。 */
    public static ApplyReport apply(CorrectionPlan plan, boolean backup) throws IOException {
        Map<Path, Map<Integer, List<Correction>>> byFile = new LinkedHashMap<>();
        for (Correction c : plan.corrections()) {
            byFile.computeIfAbsent(c.regionFile(), p -> new LinkedHashMap<>())
                    .computeIfAbsent(c.chunkIndex(), i -> new ArrayList<>()).add(c);
        }
        int chunksWritten = 0;
        int filesBackedUp = 0;
        List<String> failures = new ArrayList<>();
        String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss"));

        for (Map.Entry<Path, Map<Integer, List<Correction>>> fileEntry : byFile.entrySet()) {
            Path file = fileEntry.getKey();
            byte[] original = Files.readAllBytes(file);
            byte[] work = original.clone();
            boolean fileFailed = false;
            int fileChunks = 0;

            for (Map.Entry<Integer, List<Correction>> chunkEntry : fileEntry.getValue().entrySet()) {
                int idx = chunkEntry.getKey();
                int location = readInt(original, idx * 4);
                int sectorOffset = location >>> 8;
                int sectorCount = location & 0xFF;
                if (sectorOffset == 0 || sectorCount == 0) {
                    failures.add(file.getFileName() + "#" + idx + "：chunk 已被删除，跳过");
                    fileFailed = true;
                    continue;
                }
                long start = sectorOffset * 4096L;
                long capacity = sectorCount * 4096L;
                int payloadLength = (int) Integer.toUnsignedLong(readInt(original, (int) start));
                int compression = original[(int) start + 4] & 0xFF;
                try {
                    byte[] nbtBytes = decompress(original, (int) start + 5, payloadLength - 1, compression);
                    Map<String, Object> root = NbtReader.read(new ByteArrayInputStream(nbtBytes));
                    Map<String, Object> starts = startsRoot(root);
                    if (starts == null) {
                        failures.add(file.getFileName() + "#" + idx + "：没有 starts 节点");
                        fileFailed = true;
                        continue;
                    }
                    int applied = 0;
                    for (Correction c : chunkEntry.getValue()) {
                        Object startObj = starts.get(c.startKey());
                        if (!(startObj instanceof Map<?, ?> rawView)) {
                            failures.add(file.getFileName() + "#" + idx + "：找不到 start " + c.startKey());
                            fileFailed = true;
                            continue;
                        }
                        @SuppressWarnings("unchecked")
                        Map<String, Object> raw = (Map<String, Object>) rawView;
                        raw.put(c.xField(), c.newX());
                        raw.put(c.zField(), c.newZ());
                        applied++;
                    }
                    if (applied == 0) continue;
                    byte[] rewritten = NbtWriter.write(root);
                    byte[] compressed = NbtWriter.compress(rewritten, compression);
                    int needed = 5 + compressed.length;
                    if (needed > capacity) {
                        failures.add(String.format(Locale.ROOT,
                                "%s#%d：写回后 %d 字节超过原容量 %d 字节，跳过（未改盘）",
                                file.getFileName(), idx, needed, (int) capacity));
                        fileFailed = true;
                        continue;
                    }
                    // 覆盖原槽位：4 字节长度（含压缩类型字节）+ 压缩类型 + payload。
                    writeInt(work, (int) start, compressed.length + 1);
                    work[(int) start + 4] = (byte) compression;
                    System.arraycopy(compressed, 0, work, (int) start + 5, compressed.length);
                    // 清空本槽位剩余的旧数据，避免尾部残留干扰解析。
                    java.util.Arrays.fill(work, (int) start + 5 + compressed.length,
                            (int) (start + capacity), (byte) 0);
                    fileChunks += applied;
                } catch (Exception e) {
                    failures.add(file.getFileName() + "#" + idx + "：写回失败（" + e.getMessage() + "）");
                    fileFailed = true;
                }
            }
            if (fileFailed) continue;
            if (backup) {
                Path bak = file.resolveSibling(file.getFileName() + ".bak-" + stamp);
                Files.copy(file, bak, StandardCopyOption.REPLACE_EXISTING);
                filesBackedUp++;
            }
            Files.write(file, work);
            chunksWritten += fileChunks;
        }
        return new ApplyReport(chunksWritten, filesBackedUp, List.copyOf(failures));
    }

    // ---------- 私有工具 ----------

    private static String key(StructureKind kind, int x, int z) {
        return (kind == null ? "?" : kind.name()) + ":" + x + ":" + z;
    }

    private static Map<String, Object> startsRoot(Map<String, Object> root) {
        Map<String, Object> structures = NbtReader.child(root, "structures");
        if (structures == null) structures = NbtReader.child(root, "Structures");
        if (structures == null) return null;
        Object starts = structures.get("starts");
        if (starts == null) starts = structures.get("Starts");
        return starts instanceof Map<?, ?> m ? castMap(m) : null;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> castMap(Map<?, ?> m) {
        return (Map<String, Object>) m;
    }

    private static String intField(Map<String, Object> raw, String... keys) {
        for (String key : keys) {
            Object value = raw.get(key);
            if (value instanceof Integer || value instanceof Long) return key;
        }
        return null;
    }

    private static List<Path> regionFiles(Path world) throws IOException {
        Path regionDir = world.resolve("region");
        if (!Files.isDirectory(regionDir)) return List.of();
        try (var stream = Files.list(regionDir)) {
            return stream.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".mca"))
                    .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                    .toList();
        }
    }

    private static int readInt(byte[] bytes, int offset) {
        return ((bytes[offset] & 0xFF) << 24)
                | ((bytes[offset + 1] & 0xFF) << 16)
                | ((bytes[offset + 2] & 0xFF) << 8)
                | (bytes[offset + 3] & 0xFF);
    }

    private static void writeInt(byte[] bytes, int offset, int value) {
        bytes[offset] = (byte) (value >>> 24);
        bytes[offset + 1] = (byte) (value >>> 16);
        bytes[offset + 2] = (byte) (value >>> 8);
        bytes[offset + 3] = (byte) value;
    }

    private static byte[] decompress(byte[] bytes, int offset, int length, int compression) throws IOException {
        InputStream in = new ByteArrayInputStream(bytes, offset, length);
        if (compression == 1) in = new GZIPInputStream(in);
        else if (compression == 2) in = new InflaterInputStream(in);
        else if (compression != 0 && compression != 3) throw new IOException("不支持的压缩类型：" + compression);
        return in.readAllBytes();
    }

    /** CLI：默认 dry-run；--apply 才写盘。 */
    public static void main(String[] args) throws Exception {
        String world = null;
        String seedText = null;
        String version = null;
        String origins = null;
        int radius = 1;
        boolean apply = false;
        boolean backup = true;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--world" -> world = args[++i];
                case "--structure-seed" -> seedText = args[++i];
                case "--version" -> version = args[++i];
                case "--origins" -> origins = args[++i];
                case "--radius" -> radius = Integer.parseInt(args[++i]);
                case "--apply" -> apply = true;
                case "--no-backup" -> backup = false;
                default -> throw new IllegalArgumentException("未知参数：" + args[i]);
            }
        }
        if (world == null || seedText == null || version == null) {
            System.out.println("用法: StructureOriginCorrector --world <dir> --structure-seed <十进制或0x十六进制> "
                    + "--version <mcVersion> [--origins ESTIMATE,CENTER,UNKNOWN] [--radius N] [--apply] [--no-backup]");
            return;
        }
        long seed = seedText.toLowerCase(Locale.ROOT).startsWith("0x")
                ? Long.parseUnsignedLong(seedText.substring(2), 16)
                : Long.parseUnsignedLong(seedText);
        seed &= HashedSeeds.MASK48;
        CorrectionPlan plan = plan(Path.of(world), seed, version, parseOrigins(origins), radius);
        System.out.print(plan.dryRunText());
        if (apply) {
            ApplyReport report = apply(plan, backup);
            System.out.println(report.summary());
            for (String failure : report.failures()) System.out.println("  ✗ " + failure);
        }
    }
}
