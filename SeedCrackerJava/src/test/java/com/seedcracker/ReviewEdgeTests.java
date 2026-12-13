package com.seedcracker;

import com.seedcracker.core.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ReviewEdgeTests {
    @Test
    void mansionStatusAndAlias() {
        assertEquals(McaStructureScanner.SupportStatus.TRIANGULAR,
                McaStructureScanner.supportStatus("minecraft:mansion"));
        assertEquals(McaStructureScanner.SupportStatus.TRIANGULAR,
                McaStructureScanner.supportStatus("woodland_mansion"));
    }

    @Test
    void missingStartCoordinatesDoNotCreateObservation(@TempDir Path world) throws Exception {
        Path regionDir = Files.createDirectories(world.resolve("region"));
        byte[] nbt = chunkNbtWithoutCoords();
        Files.write(regionDir.resolve("r.0.0.mca"), regionFile(List.of(payload(3, nbt))));
        McaStructureScanner.ScanResult result = McaStructureScanner.scan(world);
        assertTrue(result.observations().isEmpty());
        assertTrue(result.notes().stream().anyMatch(n -> n.contains("缺少结构起点坐标")));
    }

    @Test
    void malformedPayloadLengthIsSkipped(@TempDir Path world) throws Exception {
        Path regionDir = Files.createDirectories(world.resolve("region"));
        byte[] chunk = new byte[5 + 16];
        chunk[0] = (byte) 0xFF; chunk[1] = (byte) 0xFF; chunk[2] = (byte) 0xFF; chunk[3] = (byte) 0xFF;
        chunk[4] = 3;
        Files.write(regionDir.resolve("r.0.0.mca"), regionFile(List.of(chunk)));
        McaStructureScanner.ScanResult result = McaStructureScanner.scan(world);
        assertTrue(result.observations().isEmpty());
        assertTrue(result.notes().stream().anyMatch(n -> n.contains("非法 chunk 长度")));
    }

    @Test
    void uppercaseIdAndNamespacedVariants(@TempDir Path world) throws Exception {
        Path regionDir = Files.createDirectories(world.resolve("region"));
        byte[] nbt = chunkNbtWithUppercaseId();
        Files.write(regionDir.resolve("r.0.0.mca"), regionFile(List.of(payload(3, nbt))));
        McaStructureScanner.ScanResult result = McaStructureScanner.scan(world);
        assertEquals(1, result.observations().size());
        assertTrue(result.discoveredStructures().containsKey("minecraft:desert_pyramid"));
    }

    @Test
    void worldGenSeedWinsRegardlessOfFieldOrder(@TempDir Path folder) throws Exception {
        long modern = -98765432109876L;
        long legacy = 111L;
        Files.write(folder.resolve("level.dat"), levelDatBoth(legacy, modern, true));
        WorldFolderReader.WorldInfo first = WorldFolderReader.read(folder);
        assertEquals(modern, first.worldSeed());
        assertTrue(first.seedDetail().contains("WorldGenSettings.seed"));

        Files.write(folder.resolve("level.dat"), levelDatBoth(legacy, modern, false));
        WorldFolderReader.WorldInfo second = WorldFolderReader.read(folder);
        assertEquals(modern, second.worldSeed());
        assertTrue(second.seedDetail().contains("WorldGenSettings.seed"));
    }

    @Test
    void modifiedUtf8StringsRoundTrip(@TempDir Path folder) throws Exception {
        String special = "世界\u0000😀";
        Files.write(folder.resolve("level.dat"), levelDatWithName(special));
        WorldFolderReader.WorldInfo info = WorldFolderReader.read(folder);
        assertEquals(special, info.worldName());
        assertEquals("1.21.4", info.mcVersion());
    }

    @Test
    void toHashKnownVectorStable() {
        long expected = HashedSeeds.toHash(765906787396911863L);
        for (int i = 0; i < 50; i++) assertEquals(expected, HashedSeeds.toHash(765906787396911863L));
        long world = 765906787396911863L;
        assertTrue(HashedSeeds.fromHash(world & HashedSeeds.MASK48, HashedSeeds.toHash(world)).contains(world));
    }

    @Test
    void profileComparatorUsesReliabilityAsTieBreak() {
        StructureConfig cfg = StructureConfig.forStructure(StructureKind.IGLOO, "1.21.4");
        StructureData high = new StructureData(new StructureObservation(StructureKind.IGLOO, 0, 0), cfg);
        StructureData low = new StructureData(new StructureObservation(StructureKind.PILLAGER_OUTPOST, 0, 0),
                StructureConfig.forStructure(StructureKind.PILLAGER_OUTPOST, "1.21.4"));
        List<ConstraintProfile> profiles = new ArrayList<>();
        profiles.add(profile(low, 2));
        profiles.add(profile(high, 0));
        profiles.sort(LiftingSolver.profileComparator());
        assertEquals(ConstraintProfile.Reliability.HIGH, profiles.get(0).reliability());
        assertEquals(ConstraintProfile.Reliability.LOW, profiles.get(1).reliability());
    }

    private static ConstraintProfile profile(StructureData data, int slot) {
        return new ConstraintProfile(data, data.kind, 0.0, 0.8, 1.0,
                data.kind == StructureKind.IGLOO ? ConstraintProfile.Reliability.HIGH
                        : data.kind == StructureKind.TRIAL_CHAMBERS ? ConstraintProfile.Reliability.MEDIUM
                        : ConstraintProfile.Reliability.LOW, slot);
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

    private static byte[] chunkNbtWithoutCoords() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeByte(10); out.writeUTF("");
        out.writeByte(10); out.writeUTF("structures");
        out.writeByte(10); out.writeUTF("starts");
        out.writeByte(10); out.writeUTF("minecraft:desert_pyramid");
        out.writeByte(8); out.writeUTF("id"); out.writeUTF("minecraft:desert_pyramid");
        out.writeByte(0); out.writeByte(0); out.writeByte(0); out.writeByte(0);
        return bytes.toByteArray();
    }

    private static byte[] chunkNbtWithUppercaseId() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeByte(10); out.writeUTF("");
        out.writeByte(10); out.writeUTF("structures");
        out.writeByte(10); out.writeUTF("starts");
        out.writeByte(10); out.writeUTF("key");
        out.writeByte(8); out.writeUTF("ID"); out.writeUTF("minecraft:desert_pyramid");
        out.writeByte(3); out.writeUTF("ChunkXPos"); out.writeInt(67);
        out.writeByte(3); out.writeUTF("ChunkZPos"); out.writeInt(-45);
        out.writeByte(0); out.writeByte(0); out.writeByte(0); out.writeByte(0);
        return bytes.toByteArray();
    }

    private static byte[] levelDatBoth(long legacy, long modern, boolean modernFirst) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeByte(10); out.writeUTF("");
        out.writeByte(10); out.writeUTF("Data");
        if (modernFirst) {
            writeWgs(out, modern); writeRandom(out, legacy);
        } else {
            writeRandom(out, legacy); writeWgs(out, modern);
        }
        out.writeByte(0); out.writeByte(0);
        return bytes.toByteArray();
    }

    private static void writeWgs(DataOutputStream out, long seed) throws Exception {
        out.writeByte(10); out.writeUTF("WorldGenSettings");
        out.writeByte(4); out.writeUTF("seed"); out.writeLong(seed);
        out.writeByte(0);
    }

    private static void writeRandom(DataOutputStream out, long seed) throws Exception {
        out.writeByte(4); out.writeUTF("RandomSeed"); out.writeLong(seed);
    }

    private static byte[] levelDatWithName(String name) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeByte(10); out.writeUTF("");
        out.writeByte(10); out.writeUTF("Data");
        out.writeByte(4); out.writeUTF("RandomSeed"); out.writeLong(12345L);
        out.writeByte(8); out.writeUTF("LevelName"); out.writeUTF(name);
        out.writeByte(10); out.writeUTF("Version");
        out.writeByte(8); out.writeUTF("Name"); out.writeUTF("1.21.4");
        out.writeByte(0); out.writeByte(0); out.writeByte(0);
        return bytes.toByteArray();
    }
}
