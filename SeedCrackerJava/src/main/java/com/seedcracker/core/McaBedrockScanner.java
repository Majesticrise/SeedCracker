package com.seedcracker.core;

import java.io.ByteArrayInputStream;
import java.io.IOException;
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
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;

/**
 * 从 Java 版 Anvil region 文件的 block_states 中提取下界基岩样本。
 * 面向基岩破解器：只关心 y<=127 的 minecraft:bedrock 与其紧邻的非基岩（OTHER）方块。
 */
public final class McaBedrockScanner {
    private static final int MAX_DECOMPRESSED_BYTES = 256 * 1024 * 1024;
    /** 单个样本上限；Rust 参考实现也限制 200 个。 */
    public static final int MAX_BLOCKS = 200;
    /** 混合样本里 OTHER 的预留比例：避免 200 个样本全是 BEDROCK、丢失 OTHER 过滤能力。 */
    private static final double OTHER_RESERVE_RATIO = 0.25;

    public record ScanResult(
            Path regionDirectory,
            int regionFiles,
            int chunksRead,
            int bedrockFound,
            List<BedrockSolver.Block> blocks,
            List<String> notes,
            long elapsedNanos
    ) {
        public long elapsedMillis() { return elapsedNanos / 1_000_000L; }

        public long bedrockSamples() {
            return blocks.stream().filter(BedrockSolver.Block::bedrock).count();
        }

        public long otherSamples() {
            return blocks.size() - bedrockSamples();
        }
    }

    private McaBedrockScanner() {}

    public static ScanResult scan(Path worldFolder) throws IOException {
        long started = System.nanoTime();
        if (worldFolder == null || !Files.isDirectory(worldFolder)) {
            throw new IOException("不是有效世界目录：" + worldFolder);
        }
        Path regionDir = worldFolder.resolve("region");
        if (!Files.isDirectory(regionDir)) {
            return new ScanResult(regionDir.toAbsolutePath().normalize(), 0, 0, 0, List.of(),
                    List.of("世界目录中没有 region 文件夹"), System.nanoTime() - started);
        }
        List<Path> regionFiles;
        try (var stream = Files.list(regionDir)) {
            regionFiles = stream.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".mca"))
                    .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                    .toList();
        }
        List<RegionResult> results = new ArrayList<>();
        int threads = Math.min(Math.max(1, Runtime.getRuntime().availableProcessors()),
                Math.min(8, Math.max(1, regionFiles.size())));
        ExecutorService executor = regionFiles.size() <= 1 ? null : Executors.newFixedThreadPool(threads);
        try {
            List<Future<RegionResult>> futures = new ArrayList<>();
            for (Path f : regionFiles) {
                Callable<RegionResult> task = () -> scanRegion(f);
                if (executor == null) results.add(task.call()); else futures.add(executor.submit(task));
            }
            for (Future<RegionResult> f : futures) results.add(f.get());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("基岩 MCA 扫描被中断", e);
        } catch (Exception e) {
            throw new IOException("基岩 MCA 扫描失败：" + e.getMessage(), e);
        } finally {
            if (executor != null) executor.shutdownNow();
        }

        // Keep a mixed sample set: reserve part of the cap for OTHER blocks so the solver gets
        // constraints from both sides. Bedrock still gets priority for the remaining quota.
        List<BedrockSolver.Block> bedrockBlocks = new ArrayList<>();
        List<BedrockSolver.Block> otherBlocks = new ArrayList<>();
        Set<BedrockSolver.Block> seen = new java.util.HashSet<>();
        List<String> notes = new ArrayList<>();
        int chunksRead = 0, bedrockFound = 0;
        for (RegionResult r : results) {
            chunksRead += r.chunksRead;
            bedrockFound += r.bedrockFound;
            notes.addAll(r.notes);
            for (BedrockSolver.Block b : r.blocks) {
                if (!seen.add(b)) continue;
                if (b.bedrock()) bedrockBlocks.add(b); else otherBlocks.add(b);
            }
        }
        int otherReserve = (int) Math.round(MAX_BLOCKS * OTHER_RESERVE_RATIO);
        int bedrockCap = MAX_BLOCKS - otherReserve;
        List<BedrockSolver.Block> blocks = selectMixedSamples(bedrockBlocks, otherBlocks, bedrockCap, otherReserve);
        if (bedrockBlocks.size() + otherBlocks.size() > MAX_BLOCKS) {
            notes.add(String.format(Locale.ROOT,
                    "基岩相关样本超过 %d 个，按混合配额保留 %d 个基岩 + %d 个其它方块。",
                    MAX_BLOCKS, bedrockCap, otherReserve));
        }
        return new ScanResult(regionDir.toAbsolutePath().normalize(), regionFiles.size(), chunksRead,
                bedrockFound, List.copyOf(blocks), List.copyOf(notes), System.nanoTime() - started);
    }

    /**
     * Round-robin across region/space buckets so samples are not all taken from one chunk.
     * Each kind is sampled up to its cap; unused quota is handed to the other kind.
     */
    public static List<BedrockSolver.Block> selectMixedSamples(List<BedrockSolver.Block> bedrock,
                                                        List<BedrockSolver.Block> other,
                                                        int bedrockCap, int otherCap) {
        List<BedrockSolver.Block> result = new ArrayList<>(Math.min(MAX_BLOCKS, bedrock.size() + other.size()));
        List<BedrockSolver.Block> pickedBedrock = spreadSample(bedrock, Math.min(bedrockCap, bedrock.size()));
        List<BedrockSolver.Block> pickedOther = spreadSample(other, Math.min(otherCap, other.size()));
        result.addAll(pickedBedrock);
        result.addAll(pickedOther);
        int spare = MAX_BLOCKS - result.size();
        if (spare <= 0) return result;
        // Give unused quota to whichever kind still has blocks, keeping the same spread order.
        if (pickedBedrock.size() < bedrock.size()) {
            result.addAll(spreadRemainder(bedrock, pickedBedrock, Math.min(spare, bedrock.size() - pickedBedrock.size())));
        }
        if (result.size() >= MAX_BLOCKS) return result;
        spare = MAX_BLOCKS - result.size();
        if (pickedOther.size() < other.size()) {
            result.addAll(spreadRemainder(other, pickedOther, Math.min(spare, other.size() - pickedOther.size())));
        }
        return result;
    }

    /** Pick {@code count} items spread evenly over the list (deterministic, no RNG). */
    private static List<BedrockSolver.Block> spreadSample(List<BedrockSolver.Block> source, int count) {
        if (count <= 0 || source.isEmpty()) return List.of();
        if (count >= source.size()) return new ArrayList<>(source);
        List<BedrockSolver.Block> picked = new ArrayList<>(count);
        long step = source.size() / (long) count;
        long offset = source.size() / (long) (count + 1);
        for (int i = 0; i < count; i++) {
            long index = i * step + offset;
            if (index >= source.size()) index = source.size() - 1;
            picked.add(source.get((int) index));
        }
        return picked;
    }

    /** Continue an even spread with items not already picked. */
    private static List<BedrockSolver.Block> spreadRemainder(List<BedrockSolver.Block> source,
                                                              List<BedrockSolver.Block> picked,
                                                              int count) {
        if (count <= 0) return List.of();
        Set<BedrockSolver.Block> taken = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        taken.addAll(picked);
        List<BedrockSolver.Block> rest = new ArrayList<>();
        for (BedrockSolver.Block b : source) if (!taken.contains(b)) rest.add(b);
        return spreadSample(rest, Math.min(count, rest.size()));
    }

    private static RegionResult scanRegion(Path regionFile) throws IOException {
        RegionResult result = new RegionResult();
        int[] coord = parseRegionName(regionFile.getFileName().toString());
        if (coord == null) {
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
            int sectors = location & 0xFF;
            if (offset == 0 || sectors == 0) continue;
            long start = offset * 4096L;
            long len = sectors * 4096L;
            if (start < 8192 || start + 5L > bytes.length || start + len > bytes.length) continue;
            long payloadLength = Integer.toUnsignedLong(readInt(bytes, (int) start));
            if (payloadLength < 2 || payloadLength > (long) bytes.length - start - 5L) continue;
            int compression = bytes[(int) start + 4] & 0xFF;
            try {
                byte[] nbtBytes = decompress(compression, bytes, (int) start + 5, (int) payloadLength - 1);
                if (nbtBytes.length > MAX_DECOMPRESSED_BYTES) {
                    throw new IOException("解压后 NBT 超过 " + MAX_DECOMPRESSED_BYTES + " 字节");
                }
                Map<String, Object> root = NbtReader.read(new ByteArrayInputStream(nbtBytes));
                result.chunksRead++;
                scanChunk(root, coord[0], coord[1], index, result);
            } catch (Exception e) {
                result.notes.add(String.format(Locale.ROOT, "跳过无法解析 chunk：%s#%d（%s）",
                        regionFile.getFileName(), index, e.getMessage()));
            }
        }
        return result;
    }

    /**
     * Find bedrock observations in the layers that the cracker's {@code bounds()} models:
     * floor y=1..4 and roof y=123..126 (y=0/5/122/127 are degenerate — see BlockFilter.bounds).
     * For every such position in every chunk column we emit the <i>actual</i> block type from the
     * palette (bedrock vs other), so no neighbour type is assumed.
     */
    private static void scanChunk(Map<String, Object> root, int regionX, int regionZ, int index, RegionResult result) {
        Map<String, Object> level = NbtReader.child(root, "Level");
        Map<String, Object> chunk = level != null ? level : root;
        Object sectionsObj = chunk.get("Sections");
        if (!(sectionsObj instanceof List<?>)) sectionsObj = chunk.get("sections");
        if (!(sectionsObj instanceof List<?> sections)) return;
        Integer chunkX = NbtReader.integer(chunk, "xPos", "x", "chunkX");
        Integer chunkZ = NbtReader.integer(chunk, "zPos", "z", "chunkZ");
        if (chunkX == null || chunkZ == null) {
            chunkX = regionX * 32 + (index % 32);
            chunkZ = regionZ * 32 + (index / 32);
        }
        for (Object sectionObj : sections) {
            if (!(sectionObj instanceof Map<?, ?> rawSection)) continue;
            @SuppressWarnings("unchecked")
            Map<String, Object> section = (Map<String, Object>) rawSection;
            Number yNum = section.get("Y") instanceof Number n ? n : null;
            if (yNum == null) yNum = section.get("y") instanceof Number n ? n : null;
            if (yNum == null) continue;
            int sectionY = yNum.intValue();
            // Nether bedrock layers live only in sections 0 and 7.
            if (sectionY != 0 && sectionY != 7) continue;
            Map<String, Object> states = NbtReader.child(section, "block_states");
            if (states == null) continue;
            List<?> palette = NbtReader.list(states, "palette");
            if (palette == null || palette.isEmpty()) continue;
            long[] packed = readPackedArray(states.get("data"));
            if (packed == null) continue;
            int bits = Math.max(4, ceilLog2(palette.size()));
            int mask = (1 << bits) - 1;
            int perLong = 64 / bits;
            boolean[] bedrockPalette = new boolean[palette.size()];
            for (int p = 0; p < palette.size(); p++) {
                Object entry = palette.get(p);
                String name = entry instanceof Map<?, ?> m ? NbtReader.string(
                        downcast(m), "Name", "name") : null;
                bedrockPalette[p] = name != null && (name.endsWith(":bedrock") || "bedrock".equals(name));
            }
            for (int i = 0; i < 4096; i++) {
                // Minecraft packs palette index = y*256 + z*16 + x.
                int lx = i & 15;
                int lz = (i >> 4) & 15;
                int localY = (i >> 8) & 15;
                int worldY = sectionY * 16 + localY;
                if (!isBedrockLayer(worldY)) continue;
                int paletteIndex = (int) ((packed[i / perLong] >>> ((i % perLong) * bits)) & mask);
                if (paletteIndex >= palette.size()) continue;
                boolean isBedrock = bedrockPalette[paletteIndex];
                result.blocks.add(new BedrockSolver.Block(chunkX * 16 + lx, worldY,
                        chunkZ * 16 + lz, isBedrock));
                if (isBedrock) result.bedrockFound++;
            }
        }
    }

    private static boolean isBedrockLayer(int y) {
        return (y >= 1 && y <= 4) || (y >= 123 && y <= 126);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> downcast(Map<?, ?> m) {
        return (Map<String, Object>) m;
    }

    private static long[] readPackedArray(Object data) {
        if (data instanceof long[] longs) return longs;
        return null;
    }

    private static int ceilLog2(int n) {
        int bits = 0;
        while ((1 << bits) < n) bits++;
        return bits;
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

    private static byte[] readAll(java.io.InputStream in) throws IOException {
        try (in) { return in.readAllBytes(); }
    }

    private static int[] parseRegionName(String name) {
        String[] parts = name.split("\\.");
        if (parts.length != 4 || !"mca".equals(parts[3])) return null;
        try { return new int[]{Integer.parseInt(parts[1]), Integer.parseInt(parts[2])}; }
        catch (NumberFormatException e) { return null; }
    }

    private static int readInt(byte[] bytes, int offset) {
        if (offset < 0 || offset + 4 > bytes.length) throw new IllegalArgumentException("读取越界");
        return ((bytes[offset] & 0xFF) << 24) | ((bytes[offset + 1] & 0xFF) << 16)
                | ((bytes[offset + 2] & 0xFF) << 8) | (bytes[offset + 3] & 0xFF);
    }

    private static final class RegionResult {
        final List<BedrockSolver.Block> blocks = new ArrayList<>();
        final List<String> notes = new ArrayList<>();
        int chunksRead;
        int bedrockFound;
    }
}
