package com.seedcracker;

import com.seedcracker.core.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** 用种子反算并校正结构起点：反算往返、NBT 保真、plan 过滤、apply 写回与安全边界。 */
class StructureOriginCorrectorTests {
    private static final String V = "1.21.10";
    private static final long SEED = 114514191980L & HashedSeeds.MASK48;

    @Test
    void exactStartPassesForwardCanStart() {
        // 反算出的起点必须通过正向 canStart —— 证明正反公式严格对称。
        for (int[] rc : new int[][]{{0, 0}, {1, 2}, {-1, -2}, {-3, 5}, {7, -1}}) {
            int[] start = StructureOriginCorrector.exactStartForRegion(
                    StructureKind.IGLOO, rc[0], rc[1], V, SEED);
            StructureConfig cfg = StructureConfig.forStructure(StructureKind.IGLOO, V);
            StructureData data = new StructureData(
                    new StructureObservation(StructureKind.IGLOO, start[0], start[1]), cfg);
            assertTrue(data.canStart(SEED),
                    "region(" + rc[0] + "," + rc[1] + ") 反算起点 (" + start[0] + "," + start[1]
                            + ") 应通过正向 canStart");
            assertEquals(rc[0], StructureOriginCorrector.regionOf(start[0], cfg.spacing));
            assertEquals(rc[1], StructureOriginCorrector.regionOf(start[1], cfg.spacing));
        }
    }

    @Test
    void nbtWriterRoundTripPreservesTypes() throws Exception {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("byte", (byte) -3);
        root.put("short", (short) 300);
        root.put("int", 123456);
        root.put("long", 9_876_543_210L);
        root.put("float", 1.5f);
        root.put("double", 2.25d);
        root.put("string", "minecraft:igloo");
        root.put("bytes", new byte[]{1, 2, 3});
        root.put("ints", new int[]{10, 20, 30});
        root.put("longs", new long[]{100L, 200L});
        root.put("emptyList", List.of());
        Map<String, Object> child = new LinkedHashMap<>();
        child.put("nested", 42);
        child.put("flag", (byte) 1);
        root.put("compound", child);

        byte[] serialized = NbtWriter.write(root);
        Map<String, Object> read = NbtReader.read(new ByteArrayInputStream(serialized));

        // Map.equals 对数组按引用比较，逐字段断言（数组用 content equals）。
        for (Map.Entry<String, Object> entry : root.entrySet()) {
            Object expected = entry.getValue();
            Object actual = read.get(entry.getKey());
            if (expected instanceof int[] a) assertArrayEquals(a, (int[]) actual, entry.getKey());
            else if (expected instanceof byte[] a) assertArrayEquals(a, (byte[]) actual, entry.getKey());
            else if (expected instanceof long[] a) assertArrayEquals(a, (long[]) actual, entry.getKey());
            else assertEquals(expected, actual, entry.getKey());
        }
    }

    @Test
    void planOnlyCorrectsUntrustedOrigins(@TempDir Path world) throws Exception {
        StructureConfig cfg = StructureConfig.forStructure(StructureKind.IGLOO, V);
        int rx = 0, rz = 0;
        int[] precise = StructureOriginCorrector.exactStartForRegion(
                StructureKind.IGLOO, rx, rz, V, SEED);
        // 估算坐标轻微偏离真实起点；BB 质心远离起点 → scanner 判 PROXY_ESTIMATE。
        int estimateX = precise[0] + 3;
        int estimateZ = precise[1] + 3;
        byte[] estimateChunk = startBytes("minecraft:igloo", estimateX, estimateZ,
                List.of(bb(200, 0, 200, 216, 10, 216))); // 质心 chunk≈6，远离

        Path region = Files.createDirectories(world.resolve("region"));
        Files.write(region.resolve("r.0.0.mca"), regionFile(List.of(payloadWithLength(3, estimateChunk))));

        StructureOriginCorrector.CorrectionPlan plan = StructureOriginCorrector.plan(
                world, SEED, V,
                Set.of(StructureObservation.Origin.PROXY_ESTIMATE,
                        StructureObservation.Origin.PROXY_CENTER,
                        StructureObservation.Origin.UNKNOWN),
                1);
        assertEquals(1, plan.corrections().size(),
                "只应校正 1 条 proxy 估算观测，实测：" + plan.dryRunText());
        StructureOriginCorrector.Correction c = plan.corrections().get(0);
        assertEquals(estimateX, c.oldX());
        assertEquals(estimateZ, c.oldZ());
        assertEquals(StructureObservation.Origin.PROXY_ESTIMATE, c.origin());
        assertEquals(precise[0], c.newX(), "校正后 X 应为反算精确起点");
        assertEquals(precise[1], c.newZ(), "校正后 Z 应为反算精确起点");
    }

    @Test
    void planSkipsVanillaExact(@TempDir Path world) throws Exception {
        int[] precise = StructureOriginCorrector.exactStartForRegion(
                StructureKind.DESERT_PYRAMID, 0, 0, V, SEED);
        // 多 piece → VANILLA_EXACT，不应被校正。
        byte[] exactChunk = startBytes("minecraft:desert_pyramid", precise[0], precise[1],
                List.of(bb(0, 0, 0, 16, 10, 16), bb(100, 0, 100, 116, 10, 116)));
        Path region = Files.createDirectories(world.resolve("region"));
        Files.write(region.resolve("r.0.0.mca"), regionFile(List.of(payloadWithLength(3, exactChunk))));

        StructureOriginCorrector.CorrectionPlan plan = StructureOriginCorrector.plan(
                world, SEED, V,
                Set.of(StructureObservation.Origin.PROXY_ESTIMATE,
                        StructureObservation.Origin.PROXY_CENTER,
                        StructureObservation.Origin.UNKNOWN),
                1);
        assertTrue(plan.corrections().isEmpty(), "VANILLA_EXACT 不应被校正：" + plan.dryRunText());
    }

    @Test
    void applyRewritesCoordinatesAndKeepsBb(@TempDir Path world) throws Exception {
        int oldX = 5, oldZ = -7, newX = 100, newZ = 200;
        int[] bbBefore = bb(200, 0, 200, 216, 10, 216);
        byte[] nbt = startBytes("minecraft:igloo", oldX, oldZ, List.of(bbBefore));
        Path file = Files.createDirectories(world.resolve("region")).resolve("r.0.0.mca");
        Files.write(file, regionFile(List.of(payloadWithLength(3, nbt))));

        StructureOriginCorrector.Correction c = new StructureOriginCorrector.Correction(
                StructureKind.IGLOO, "minecraft:igloo", "start",
                oldX, oldZ, newX, newZ,
                StructureObservation.Origin.PROXY_ESTIMATE, 0, "EXACT",
                file, 0, "ChunkX", "ChunkZ");
        StructureOriginCorrector.CorrectionPlan plan = new StructureOriginCorrector.CorrectionPlan(
                world, SEED, V, List.of(c), List.of(), 1, 0);

        StructureOriginCorrector.ApplyReport report = StructureOriginCorrector.apply(plan, true);
        assertTrue(report.ok(), "写回不应失败：" + report.failures());
        assertEquals(1, report.chunksWritten());
        assertEquals(1, report.filesBackedUp());
        assertTrue(Files.list(world.resolve("region")).anyMatch(p -> p.getFileName().toString().contains(".bak-")),
                "应生成备份文件");

        Map<String, Object> root = readFirstChunk(file);
        Map<String, Object> start = NbtReader.child(root, "structures", "starts", "start");
        assertNotNull(start);
        assertEquals(newX, NbtReader.integer(start, "ChunkX", "ChunkXPos"));
        assertEquals(newZ, NbtReader.integer(start, "ChunkZ", "ChunkZPos"));
        Object children = start.get("Children");
        assertNotNull(children, "BB 不应丢失");
    }

    @Test
    void applyRejectsOversizedChunkWithoutTouchingDisk(@TempDir Path world) throws Exception {
        int oldX = 1, oldZ = 2, newX = 3, newZ = 4;
        // 大 payload（>4091 字节），但 header 里 sectorCount 声明为 1 → 容量不足。
        byte[] filler = new byte[5000];
        Arrays.fill(filler, (byte) 7);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeByte(10); out.writeUTF("");
        out.writeByte(10); out.writeUTF("structures");
        out.writeByte(10); out.writeUTF("starts");
        out.writeByte(10); out.writeUTF("start");
        out.writeByte(8); out.writeUTF("id"); out.writeUTF("minecraft:igloo");
        out.writeByte(3); out.writeUTF("ChunkX"); out.writeInt(oldX);
        out.writeByte(3); out.writeUTF("ChunkZ"); out.writeInt(oldZ);
        out.writeByte(7); out.writeUTF("filler"); out.writeInt(filler.length); out.write(filler);
        out.writeByte(0); out.writeByte(0); out.writeByte(0); out.writeByte(0);
        out.flush();
        byte[] bigNbt = bytes.toByteArray();

        byte[] chunk = payloadWithLength(3, bigNbt);
        Path file = Files.createDirectories(world.resolve("region")).resolve("r.0.0.mca");
        byte[] region = regionFile(List.of(chunk));
        // 把第 0 个槽位的 sectorCount 从 2 改成 1（偏移仍指向 sector 2）。
        region[3] = 1;
        Files.write(file, region);
        byte[] before = Files.readAllBytes(file);

        StructureOriginCorrector.Correction c = new StructureOriginCorrector.Correction(
                StructureKind.IGLOO, "minecraft:igloo", "start",
                oldX, oldZ, newX, newZ,
                StructureObservation.Origin.PROXY_ESTIMATE, 0, "EXACT",
                file, 0, "ChunkX", "ChunkZ");
        StructureOriginCorrector.CorrectionPlan plan = new StructureOriginCorrector.CorrectionPlan(
                world, SEED, V, List.of(c), List.of(), 1, 0);

        StructureOriginCorrector.ApplyReport report = StructureOriginCorrector.apply(plan, false);
        assertFalse(report.ok(), "超容量 chunk 应记失败");
        assertTrue(report.failures().stream().anyMatch(s -> s.contains("超过原容量")),
                "失败原因应指明容量不足：" + report.failures());
        assertArrayEquals(before, Files.readAllBytes(file), "失败时磁盘内容必须不变");
    }

    @Test
    void goldenWorldCorrectionsMatchForwardFormula() throws Exception {
        Path golden = Path.of("D:\\yx\\SeedCracker\\新的世界");
        if (!Files.isDirectory(golden)) {
            System.out.println("[跳过] 金样本世界不存在：" + golden);
            return;
        }
        StructureOriginCorrector.CorrectionPlan plan = StructureOriginCorrector.plan(
                golden, SEED, V,
                Set.of(StructureObservation.Origin.PROXY_ESTIMATE,
                        StructureObservation.Origin.PROXY_CENTER,
                        StructureObservation.Origin.UNKNOWN),
                1);
        for (StructureOriginCorrector.Correction c : plan.corrections()) {
            StructureConfig cfg = StructureConfig.forStructure(c.kind(), V);
            int[] precise = StructureOriginCorrector.exactStartForRegion(c.kind(),
                    StructureOriginCorrector.regionOf(c.newX(), cfg.spacing),
                    StructureOriginCorrector.regionOf(c.newZ(), cfg.spacing), V, SEED);
            assertArrayEquals(precise, new int[]{c.newX(), c.newZ()},
                    "校正结果必须是正向公式的精确起点：" + c);
        }
    }

    // ---------- NBT / region 合成工具（与 SolverWritebackTests 同手法） ----------

    private static Map<String, Object> readFirstChunk(Path file) throws Exception {
        byte[] bytes = Files.readAllBytes(file);
        int location = readInt(bytes, 0);
        int start = (location >>> 8) * 4096;
        int payloadLength = readInt(bytes, start);
        int compression = bytes[start + 4] & 0xFF;
        byte[] raw = Arrays.copyOfRange(bytes, start + 5, start + 5 + payloadLength - 1);
        InputStream in = new ByteArrayInputStream(raw);
        if (compression == 1) in = new java.util.zip.GZIPInputStream(in);
        else if (compression == 2) in = new java.util.zip.InflaterInputStream(in);
        return NbtReader.read(in);
    }

    private static int readInt(byte[] bytes, int offset) {
        return ((bytes[offset] & 0xFF) << 24) | ((bytes[offset + 1] & 0xFF) << 16)
                | ((bytes[offset + 2] & 0xFF) << 8) | (bytes[offset + 3] & 0xFF);
    }

    private static byte[] startBytes(String id, int chunkX, int chunkZ, List<int[]> bbs) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeByte(10); out.writeUTF("");
        out.writeByte(10); out.writeUTF("structures");
        out.writeByte(10); out.writeUTF("starts");
        out.writeByte(10); out.writeUTF("start");
        out.writeByte(8); out.writeUTF("id"); out.writeUTF(id);
        out.writeByte(3); out.writeUTF("ChunkX"); out.writeInt(chunkX);
        out.writeByte(3); out.writeUTF("ChunkZ"); out.writeInt(chunkZ);
        out.writeByte(9); out.writeUTF("Children");
        out.writeByte(10); out.writeInt(bbs.size());
        for (int[] bb : bbs) {
            out.writeByte(11); out.writeUTF("BB"); out.writeInt(6);
            for (int value : bb) out.writeInt(value);
            out.writeByte(0);
        }
        out.writeByte(0); out.writeByte(0); out.writeByte(0); out.writeByte(0);
        out.flush();
        return bytes.toByteArray();
    }

    private static int[] bb(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        return new int[]{minX, minY, minZ, maxX, maxY, maxZ};
    }

    private static byte[] payloadWithLength(int compression, byte[] compressed) {
        byte[] out = new byte[5 + compressed.length];
        int length = compressed.length + 1;
        out[0] = (byte) (length >>> 24); out[1] = (byte) (length >>> 16);
        out[2] = (byte) (length >>> 8); out[3] = (byte) length;
        out[4] = (byte) compression;
        System.arraycopy(compressed, 0, out, 5, compressed.length);
        return out;
    }

    private static byte[] regionFile(List<byte[]> chunks) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] header = new byte[8192];
        int sector = 2;
        for (int i = 0; i < chunks.size(); i++) {
            byte[] chunk = chunks.get(i);
            int sectors = Math.max(1, (chunk.length + 4095) / 4096);
            int location = (sector << 8) | sectors;
            header[i * 4] = (byte) (location >>> 24); header[i * 4 + 1] = (byte) (location >>> 16);
            header[i * 4 + 2] = (byte) (location >>> 8); header[i * 4 + 3] = (byte) location;
            sector += sectors;
        }
        out.write(header, 0, header.length);
        for (byte[] chunk : chunks) {
            out.write(chunk, 0, chunk.length);
            int padding = (4096 - (chunk.length % 4096)) % 4096;
            for (int i = 0; i < padding; i++) out.write(0);
        }
        return out.toByteArray();
    }
}
