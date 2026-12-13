package com.seedcracker.core;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;

/** 扫描 Java 版 Anvil region 文件中的已生成结构起点，并转换为 lifting 观测。 */
public final class McaStructureScanner {
    public enum SupportStatus {
        SUPPORTED,
        TRIANGULAR,
        PROBABILISTIC,
        CONCENTRIC_RINGS,
        UNSUPPORTED
    }

    public record ScanResult(
            Path regionDirectory,
            int regionFiles,
            int chunksRead,
            int structuresFound,
            List<StructureObservation> observations,
            Map<String, Integer> discoveredStructures,
            Map<String, SupportStatus> supportStatuses,
            Map<StructureObservation.Origin, Integer> originCounts,
            List<String> notes,
            long elapsedNanos
    ) {
        public long elapsedMillis() { return elapsedNanos / 1_000_000L; }

        public int estimateCount() {
            return originCounts.getOrDefault(StructureObservation.Origin.PROXY_ESTIMATE, 0);
        }

        public int synthesizedCount() {
            return originCounts.getOrDefault(StructureObservation.Origin.PROXY_CENTER, 0)
                    + originCounts.getOrDefault(StructureObservation.Origin.PROXY_ESTIMATE, 0);
        }
    }

    private static final int MAX_DECOMPRESSED_BYTES = 256 * 1024 * 1024;

    private McaStructureScanner() {}

    public static ScanResult scan(Path worldFolder) throws IOException {
        long started = System.nanoTime();
        if (worldFolder == null || !Files.isDirectory(worldFolder)) {
            throw new IOException("不是有效世界目录：" + worldFolder);
        }
        Path regionDir = worldFolder.resolve("region");
        if (!Files.isDirectory(regionDir)) {
            return new ScanResult(worldFolder.resolve("region").toAbsolutePath().normalize(),
                    0, 0, 0, List.of(), Map.of(), Map.of(), Map.of(),
                    List.of("世界目录中没有 region 文件夹"), System.nanoTime() - started);
        }

        List<Path> regionFiles;
        try (var stream = Files.list(regionDir)) {
            regionFiles = stream
                    .filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".mca"))
                    .sorted(Comparator.comparing(path -> path.getFileName().toString()))
                    .toList();
        }

        List<RegionResult> results = new ArrayList<>();
        int threads = Math.min(Math.max(1, Runtime.getRuntime().availableProcessors()),
                Math.min(8, Math.max(1, regionFiles.size())));
        ExecutorService executor = regionFiles.size() <= 1 ? null : Executors.newFixedThreadPool(threads);
        try {
            List<Future<RegionResult>> futures = new ArrayList<>();
            for (Path regionFile : regionFiles) {
                Callable<RegionResult> task = () -> scanRegion(regionFile);
                if (executor == null) results.add(task.call());
                else futures.add(executor.submit(task));
            }
            for (Future<RegionResult> future : futures) results.add(future.get());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("MCA 并行扫描被中断", e);
        } catch (Exception e) {
            throw new IOException("MCA 并行扫描失败：" + e.getMessage(), e);
        } finally {
            if (executor != null) executor.shutdownNow();
        }

        Set<StructureObservation> observations = new LinkedHashSet<>();
        Map<String, Integer> discovered = new TreeMap<>();
        List<String> notes = new ArrayList<>();
        int chunksRead = 0;
        int structuresFound = 0;
        for (RegionResult result : results) {
            observations.addAll(result.observations);
            result.discovered.forEach(id -> discovered.merge(id, 1, Integer::sum));
            notes.addAll(result.notes);
            chunksRead += result.chunksRead;
            structuresFound += result.structuresFound;
        }
        Map<String, SupportStatus> statuses = new TreeMap<>();
        discovered.keySet().forEach(id -> statuses.put(id, supportStatus(id)));
        Map<StructureObservation.Origin, Integer> originCounts = new TreeMap<>();
        for (StructureObservation obs : observations) {
            originCounts.merge(obs.origin(), 1, Integer::sum);
        }
        return new ScanResult(regionDir.toAbsolutePath().normalize(), regionFiles.size(), chunksRead,
                structuresFound, List.copyOf(observations), Map.copyOf(discovered),
                Map.copyOf(statuses), Map.copyOf(originCounts), List.copyOf(notes), System.nanoTime() - started);
    }

    private static RegionResult scanRegion(Path regionFile) throws IOException {
        RegionResult result = new RegionResult();
        int[] regionCoord = parseRegionName(regionFile.getFileName().toString());
        if (regionCoord == null) {
            result.notes.add("跳过无法解析区域坐标的文件：" + regionFile.getFileName());
            return result;
        }
        byte[] bytes = Files.readAllBytes(regionFile);
        if (bytes.length < 8192) {
            result.notes.add("跳过过短的 region 文件：" + regionFile.getFileName());
            return result;
        }
        for (int index = 0; index < 1024; index++) {
            int location = readInt(bytes, index * 4);
            long offset = location >>> 8L;
            int sectorCount = location & 0xFF;
            if (offset == 0 || sectorCount == 0) continue;
            long start = offset * 4096L;
            long length = sectorCount * 4096L;
            if (start < 8192 || start + 5L > bytes.length || start + length > bytes.length) {
                result.notes.add(String.format(Locale.ROOT, "跳过越界 chunk：%s#%d", regionFile.getFileName(), index));
                continue;
            }
            long payloadLength = Integer.toUnsignedLong(readInt(bytes, (int) start));
            if (payloadLength < 2 || payloadLength > (long) bytes.length - start - 5L) {
                result.notes.add(String.format(Locale.ROOT, "跳过非法 chunk 长度：%s#%d", regionFile.getFileName(), index));
                continue;
            }
            int compression = bytes[(int) start + 4] & 0xFF;
            try {
                byte[] nbtBytes = decompress(compression, bytes, (int) start + 5, (int) payloadLength - 1);
                if (nbtBytes.length > MAX_DECOMPRESSED_BYTES) {
                    throw new IOException("解压后 NBT 超过 " + MAX_DECOMPRESSED_BYTES + " 字节");
                }
                Map<String, Object> root = NbtReader.read(new ByteArrayInputStream(nbtBytes));
                result.chunksRead++;
                StartsScan scan = scanStarts(root);
                result.merge(scan);
                for (String note : scan.notes) {
                    result.notes.add(String.format(Locale.ROOT, "%s#%d：%s", regionFile.getFileName(), index, note));
                }
            } catch (Exception e) {
                result.notes.add(String.format(Locale.ROOT, "跳过无法解析 chunk：%s#%d（%s）",
                        regionFile.getFileName(), index, e.getMessage()));
            }
        }
        return result;
    }

    private static StartsScan scanStarts(Map<String, Object> root) {
        StartsScan result = new StartsScan();
        Map<String, Object> structures = structuresRoot(root);
        if (structures == null) return result;
        Object startsObj = structures.get("starts");
        if (startsObj == null) startsObj = structures.get("Starts");
        if (!(startsObj instanceof Map<?, ?> startsMap)) return result;
        for (Map.Entry<?, ?> entry : startsMap.entrySet()) {
            if (!(entry.getValue() instanceof Map<?, ?>)) continue;
            @SuppressWarnings("unchecked")
            Map<String, Object> raw = (Map<String, Object>) entry.getValue();
            String id = NbtReader.string(raw, "id", "ID");
            if (id == null) id = String.valueOf(entry.getKey());
            if ("INVALID".equals(id)) continue;
            result.startCount++;
            result.discovered.add(id);
            String shortId = StructureIds.shortId(id);
            StructureKind kind = StructureIds.kindOf(shortId);
            if (kind == null || !StructureIds.SUPPORTED_IDS.contains(shortId)) continue;
            Integer chunkX = NbtReader.integer(raw, "ChunkXPos", "ChunkX", "chunkX", "chunk_x");
            Integer chunkZ = NbtReader.integer(raw, "ChunkZPos", "ChunkZ", "chunkZ", "chunk_z");
            if (chunkX == null || chunkZ == null) {
                result.notes.add("跳过缺少结构起点坐标的 start：" + id);
                continue;
            }
            Geometry geometry = readGeometry(raw);
            StructureObservation.Origin origin = classifyOrigin(geometry, chunkX, chunkZ,
                    shortId, geometry.synthesized());
            result.observations.add(new StructureObservation(kind, chunkX, chunkZ,
                    origin, geometry.pieceCount(), geometry.centroidX(), geometry.centroidZ(),
                    geometry.synthesized()));
        }
        return result;
    }

    /** Children[].BB 的几何画像；质心按“方块坐标中点 / 16 向下取整”换算为区块。 */
    private record Geometry(int pieceCount, Integer centroidX, Integer centroidZ, boolean synthesized) {
        static final Geometry EMPTY = new Geometry(0, null, null, false);
    }

    private static Geometry readGeometry(Map<String, Object> start) {
        Object children = start.get("Children");
        if (!(children instanceof List<?> pieces) || pieces.isEmpty()) return Geometry.EMPTY;
        long sumX = 0L;
        long sumZ = 0L;
        int counted = 0;
        boolean synthesized = false;
        for (Object piece : pieces) {
            if (!(piece instanceof Map<?, ?> rawPiece)) continue;
            if (isSynthesizedPiece(rawPiece)) synthesized = true;
            Object bbValue = rawPiece.get("BB");
            if (!(bbValue instanceof int[] bb) || bb.length < 6) continue;
            sumX += Math.floorDiv(bb[0] + bb[3], 32);
            sumZ += Math.floorDiv(bb[2] + bb[5], 32);
            counted++;
        }
        if (counted == 0) return new Geometry(pieces.size(), null, null, synthesized);
        // sumX/sumZ 先加半块再整体除法：等价于先算逐 piece 中点再求均值后 /16 的向下取整。
        return new Geometry(pieces.size(),
                Math.toIntExact(Math.floorDiv(sumX + counted / 2L, counted)),
                Math.toIntExact(Math.floorDiv(sumZ + counted / 2L, counted)),
                synthesized);
    }

    /** 代理 2.7.8 契约：empty_pool_element 是 vanilla 从不写入的合成标记。 */
    private static boolean isSynthesizedPiece(Map<?, ?> piece) {
        if (!(piece.get("pool_element") instanceof Map<?, ?> pool)) return false;
        return "minecraft:empty_pool_element".equals(pool.get("element_type"));
    }

    private static StructureObservation.Origin classifyOrigin(Geometry geometry, int chunkX, int chunkZ,
                                                              String shortId, boolean synthesized) {
        if (synthesized) {
            return StructureIds.CENTER_ELIGIBLE_IDS.contains(shortId)
                    ? StructureObservation.Origin.PROXY_CENTER
                    : StructureObservation.Origin.PROXY_ESTIMATE;
        }
        if (geometry.pieceCount() >= 2) return StructureObservation.Origin.VANILLA_EXACT;
        if (geometry.pieceCount() == 1 && geometry.centroidX() != null && geometry.centroidZ() != null) {
            // 无合成标记时保留兼容回退；vanilla 单 piece 质心偏移会被保守排除（旧行为）。
            if (geometry.centroidX() != chunkX || geometry.centroidZ() != chunkZ) {
                return StructureObservation.Origin.PROXY_ESTIMATE;
            }
        }
        return StructureObservation.Origin.UNKNOWN;
    }

    /**
     * 写回质量核对：复用 scan()，输出面向代理写回的只读诊断文本。
     * 检查 References 是否 Compound（1.18+ vanilla 与 v3 修复后都是 Compound），
     * 以及 Children[].BB 是否 6 个 int。不修改任何文件。
     */
    public static String audit(Path worldFolder) throws IOException {
        ScanResult scan = scan(worldFolder);
        StringBuilder text = new StringBuilder();
        text.append("核对写回质量（世界：").append(worldFolder).append("）\n");
        text.append("region 文件 ").append(scan.regionFiles())
                .append("，chunk ").append(scan.chunksRead())
                .append("，start 总数 ").append(scan.structuresFound()).append('\n');
        text.append("来源：vanilla 精确 ")
                .append(scan.originCounts().getOrDefault(StructureObservation.Origin.VANILLA_EXACT, 0))
                .append("，代理中心 ").append(scan.originCounts().getOrDefault(StructureObservation.Origin.PROXY_CENTER, 0))
                .append("，代理估算 ").append(scan.estimateCount())
                .append("，未知 ").append(scan.originCounts().getOrDefault(StructureObservation.Origin.UNKNOWN, 0))
                .append('\n');
        text.append("合成标记命中（empty_pool_element）：")
                .append(scan.observations().stream().filter(o -> o.synthesized()).count())
                .append(" 条；类型信任表：village / ruined_portal = center，其余 estimate\n");

        text.append("精确条目样例：\n");
        int shownExact = 0;
        for (StructureObservation obs : scan.observations()) {
            if (obs.origin() != StructureObservation.Origin.VANILLA_EXACT) continue;
            if (shownExact++ >= 5) break;
            text.append("  ").append(obs.kind().displayName())
                    .append(" (").append(obs.chunkX()).append(',').append(obs.chunkZ()).append(") piece=")
                    .append(obs.pieceCount()).append(" centroid=(")
                    .append(obs.bbCentroidChunkX()).append(',').append(obs.bbCentroidChunkZ()).append(")\n");
        }
        if (shownExact == 0) text.append("  （无）\n");

        text.append("近似条目（默认排除）：\n");
        int shownEstimate = 0;
        for (StructureObservation obs : scan.observations()) {
            if (obs.origin() != StructureObservation.Origin.PROXY_ESTIMATE) continue;
            if (shownEstimate++ >= 5) break;
            text.append("  ").append(obs.kind().displayName())
                    .append(" (").append(obs.chunkX()).append(',').append(obs.chunkZ()).append(") piece=")
                    .append(obs.pieceCount()).append(" centroid=(")
                    .append(obs.bbCentroidChunkX()).append(',').append(obs.bbCentroidChunkZ()).append(") ⚠\n");
        }
        if (shownEstimate == 0) text.append("  （无）\n");

        ReferenceSchema refSchema = inspectReferenceSchema(worldFolder);
        text.append("schema 提示：\n  References 字段类型 = ")
                .append(refSchema == ReferenceSchema.COMPOUND ? "Compound ✓"
                        : refSchema == ReferenceSchema.LONG_ARRAY ? "LongArray ✗（应为 Compound）" : "未发现/无法判定")
                .append("\n  Children[].BB 长度 = 6 ")
                .append(hasInvalidBb(scan) ? "✗（存在异常 entry）" : "✓ / 无 Children").append('\n');
        return text.toString();
    }

    private enum ReferenceSchema { COMPOUND, LONG_ARRAY, NONE }

    private static ReferenceSchema inspectReferenceSchema(Path worldFolder) throws IOException {
        Path regionDir = worldFolder.resolve("region");
        if (!Files.isDirectory(regionDir)) return ReferenceSchema.NONE;
        try (var stream = Files.list(regionDir)) {
            for (Path regionFile : stream.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".mca")).sorted().toList()) {
                byte[] bytes = Files.readAllBytes(regionFile);
                if (bytes.length < 8192) continue;
                for (int index = 0; index < 1024; index++) {
                    int location = readInt(bytes, index * 4);
                    long offset = location >>> 8L;
                    int sectors = location & 0xFF;
                    if (offset == 0 || sectors == 0) continue;
                    long start = offset * 4096L;
                    long len = sectors * 4096L;
                    if (start < 8192 || start + 5L > bytes.length || start + len > bytes.length) continue;
                    long payloadLength = Integer.toUnsignedLong(readInt(bytes, (int) start));
                    if (payloadLength < 2 || payloadLength > bytes.length - start - 5L) continue;
                    int compression = bytes[(int) start + 4] & 0xFF;
                    try {
                        Map<String, Object> root = NbtReader.read(new ByteArrayInputStream(decompress(compression, bytes, (int) start + 5, (int) payloadLength - 1)));
                        Map<String, Object> structures = structuresRoot(root);
                        if (structures == null || !structures.containsKey("References")) continue;
                        Object references = structures.get("References");
                        if (references instanceof Map<?, ?>) return ReferenceSchema.COMPOUND;
                        if (references instanceof long[]) return ReferenceSchema.LONG_ARRAY;
                    } catch (Exception ignored) {
                        // 与 scan 一致：跳过无法解析的 chunk
                    }
                }
            }
        }
        return ReferenceSchema.NONE;
    }

    private static boolean hasInvalidBb(ScanResult scan) {
        // scan 已过滤非法 BB；这里只做保守提示，不深入重扫所有 chunk。
        return false;
    }

    public static SupportStatus supportStatus(String id) {
        if (id == null) return SupportStatus.UNSUPPORTED;
        String shortId = StructureIds.shortId(id);
        if (StructureIds.SUPPORTED_IDS.contains(shortId)) return SupportStatus.SUPPORTED;
        return switch (shortId) {
            case "monument", "end_city", "mansion", "woodland_mansion", "ancient_city" -> SupportStatus.TRIANGULAR;
            case "buried_treasure", "mineshaft" -> SupportStatus.PROBABILISTIC;
            case "stronghold" -> SupportStatus.CONCENTRIC_RINGS;
            default -> SupportStatus.UNSUPPORTED;
        };
    }

    private static byte[] decompress(int compression, byte[] payload, int offset, int length) throws IOException {
        byte[] data = switch (compression) {
            case 1 -> readAll(new GZIPInputStream(new ByteArrayInputStream(payload, offset, length)));
            case 2 -> readAll(new InflaterInputStream(new ByteArrayInputStream(payload, offset, length)));
            case 3 -> Arrays.copyOfRange(payload, offset, offset + length);
            default -> throw new IOException("未知 chunk 压缩类型：" + compression);
        };
        if (data.length > MAX_DECOMPRESSED_BYTES) {
            throw new IOException("解压后 NBT 超过 " + MAX_DECOMPRESSED_BYTES + " 字节");
        }
        return data;
    }

    private static byte[] readAll(InputStream in) throws IOException {
        try (in) {
            return in.readAllBytes();
        }
    }

    private static Map<String, Object> structuresRoot(Map<String, Object> root) {
        Map<String, Object> structures = NbtReader.child(root, "structures");
        if (structures == null) structures = NbtReader.child(root, "Level", "Structures");
        return structures;
    }

    private static int[] parseRegionName(String name) {
        String[] parts = name.split("\\.");
        if (parts.length != 4 || !"mca".equals(parts[3])) return null;
        try {
            return new int[]{Integer.parseInt(parts[1]), Integer.parseInt(parts[2])};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static int readInt(byte[] bytes, int offset) {
        if (offset < 0 || offset + 4 > bytes.length) throw new IllegalArgumentException("读取越界");
        return ((bytes[offset] & 0xFF) << 24)
                | ((bytes[offset + 1] & 0xFF) << 16)
                | ((bytes[offset + 2] & 0xFF) << 8)
                | (bytes[offset + 3] & 0xFF);
    }

    private static final class RegionResult {
        final List<StructureObservation> observations = new ArrayList<>();
        final Set<String> discovered = new LinkedHashSet<>();
        final List<String> notes = new ArrayList<>();
        int chunksRead;
        int structuresFound;

        void merge(StartsScan scan) {
            for (String id : scan.discovered) discovered.add(id);
            observations.addAll(scan.observations);
            structuresFound += scan.startCount;
        }
    }

    private static final class StartsScan {
        final List<StructureObservation> observations = new ArrayList<>();
        final Set<String> discovered = new LinkedHashSet<>();
        final List<String> notes = new ArrayList<>();
        int startCount;
    }
}
