package com.seedcracker;

import com.seedcracker.core.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class ReviewFollowUpTests {
    @Test
    void singleByteZlibHeaderIsNotTreatedAsCompressed() {
        IOException error = assertThrows(IOException.class,
                () -> NbtReader.read(new ByteArrayInputStream(new byte[]{0x78})));
        assertTrue(error.getMessage().contains("type=120"), error.getMessage());
    }

    @Test
    void oversizedLongArrayIsRejectedBeforeAllocation() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeByte(10); out.writeUTF("");
        out.writeByte(12); out.writeUTF("huge");
        out.writeInt(1_048_577); // MAX_PRIMITIVE_ARRAY_LENGTH + 1
        out.writeByte(0);
        byte[] nbt = bytes.toByteArray();

        IOException error = assertThrows(IOException.class,
                () -> NbtReader.read(new ByteArrayInputStream(nbt)));
        assertTrue(error.getMessage().contains("长度非法"), error.getMessage());
    }

    @Test
    void structuresFoundCountsEachStart(@TempDir Path world) throws Exception {
        Path regionDir = Files.createDirectories(world.resolve("region"));
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeByte(10); out.writeUTF("");
        out.writeByte(10); out.writeUTF("structures");
        out.writeByte(10); out.writeUTF("starts");
        writeStart(out, "a", 67, -45);
        writeStart(out, "b", 99, -13);
        out.writeByte(0); out.writeByte(0); out.writeByte(0);
        Files.write(regionDir.resolve("r.0.0.mca"), regionFile(List.of(payload(3, bytes.toByteArray()))));

        McaStructureScanner.ScanResult result = McaStructureScanner.scan(world);
        assertEquals(2, result.structuresFound());
        assertEquals(2, result.observations().size());
        assertEquals(1, result.discoveredStructures().size());
        assertTrue(result.discoveredStructures().containsKey("minecraft:desert_pyramid"));
    }

    @Test
    void verificationReportExcludesOutpostFromRejectedByKind() {
        String version = "1.21.4";
        long seed = 123456789L & HashedSeeds.MASK48;
        List<StructureObservation> obs = synthetic(StructureKind.SHIPWRECK, version, seed, 6);
        StructureConfig outpostCfg = StructureConfig.forStructure(StructureKind.PILLAGER_OUTPOST, version);
        JavaRandom rand = new JavaRandom(0L);
        rand.setRegionSeed(seed, 1, 1, outpostCfg.salt);
        obs.add(new StructureObservation(StructureKind.PILLAGER_OUTPOST,
                outpostCfg.spacing + rand.nextInt(outpostCfg.offset()),
                outpostCfg.spacing + rand.nextInt(outpostCfg.offset())));

        LiftingSolver.DetailedSolveReport report = LiftingSolver.solveDetailed(
                new LiftingSolver.LiftingSearchRequest(obs, version, seed, new AtomicBoolean(), 1, false, 10));
        assertTrue(report.candidates().contains(seed));
        assertFalse(report.rejectedByKind().containsKey(StructureKind.PILLAGER_OUTPOST));
    }

    private static void writeStart(DataOutputStream out, String key, int x, int z) throws Exception {
        out.writeByte(10); out.writeUTF(key);
        out.writeByte(8); out.writeUTF("id"); out.writeUTF("minecraft:desert_pyramid");
        out.writeByte(3); out.writeUTF("ChunkXPos"); out.writeInt(x);
        out.writeByte(3); out.writeUTF("ChunkZPos"); out.writeInt(z);
        out.writeByte(0);
    }

    private static List<StructureObservation> synthetic(StructureKind kind, String version, long seed, int count) {
        StructureConfig cfg = StructureConfig.forStructure(kind, version);
        List<StructureObservation> obs = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            JavaRandom r = new JavaRandom(0L);
            r.setRegionSeed(seed, i, i + 5, cfg.salt);
            obs.add(new StructureObservation(kind, i * cfg.spacing + r.nextInt(cfg.offset()),
                    (i + 5) * cfg.spacing + r.nextInt(cfg.offset())));
        }
        return obs;
    }

    private static byte[] payload(int compression, byte[] nbt) {
        byte[] out = new byte[5 + nbt.length];
        int len = nbt.length + 1;
        out[0] = (byte) (len >>> 24); out[1] = (byte) (len >>> 16);
        out[2] = (byte) (len >>> 8); out[3] = (byte) len;
        out[4] = (byte) compression;
        System.arraycopy(nbt, 0, out, 5, nbt.length);
        return out;
    }

    private static byte[] regionFile(List<byte[]> chunks) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] header = new byte[8192];
        int sector = 2;
        for (int i = 0; i < chunks.size(); i++) {
            byte[] chunk = chunks.get(i);
            int sectors = Math.max(1, (chunk.length + 4095) / 4096);
            int loc = (sector << 8) | sectors;
            header[i * 4] = (byte) (loc >>> 24); header[i * 4 + 1] = (byte) (loc >>> 16);
            header[i * 4 + 2] = (byte) (loc >>> 8); header[i * 4 + 3] = (byte) loc;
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
