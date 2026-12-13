package com.seedcracker;

import com.seedcracker.core.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class McaScannerTests {
    @Test
    void scansPlainMcaChunkStructureStart(@TempDir Path world) throws Exception {
        Path regionDir = Files.createDirectories(world.resolve("region"));
        byte[] chunk = payloadWithLength(3, chunkNbt(false));
        Files.write(regionDir.resolve("r.0.0.mca"), regionFile(List.of(chunk)));

        McaStructureScanner.ScanResult result = McaStructureScanner.scan(world);
        assertEquals(1, result.regionFiles());
        assertEquals(1, result.chunksRead());
        assertEquals(1, result.structuresFound());
        assertEquals(List.of(new StructureObservation(StructureKind.DESERT_PYRAMID, 67, -45)), result.observations());
    }

    @Test
    void scansGzipAndZlibChunks(@TempDir Path world) throws Exception {
        Path regionDir = Files.createDirectories(world.resolve("region"));
        byte[] gzipNbt = chunkNbt(true);
        byte[] zlibNbt = chunkNbt(true);
        Files.write(regionDir.resolve("r.0.0.mca"), regionFile(List.of(
                payloadWithLength(1, gzipCompressed(gzipNbt)),
                payloadWithLength(2, zlibCompressed(zlibNbt)))));

        McaStructureScanner.ScanResult result = McaStructureScanner.scan(world);
        assertEquals(2, result.chunksRead());
        assertEquals(2, result.structuresFound());
        assertEquals(1, result.observations().size());
        assertTrue(result.observations().contains(new StructureObservation(StructureKind.DESERT_PYRAMID, 67, -45)));
    }

    @Test
    void mapsAdditionalLinearStructureVariantsToLiftingKinds(@TempDir Path world) throws Exception {
        Path regionDir = Files.createDirectories(world.resolve("region"));
        byte[] chunk = payloadWithLength(3, chunkNbtWithIds(true,
                "minecraft:shipwreck_beached", "minecraft:village_plains", "minecraft:ruined_portal_ocean",
                "minecraft:ocean_ruin_cold", "minecraft:trail_ruins", "minecraft:trial_chambers"));
        Files.write(regionDir.resolve("r.0.0.mca"), regionFile(List.of(chunk)));

        McaStructureScanner.ScanResult result = McaStructureScanner.scan(world);
        assertEquals(6, result.structuresFound());
        assertEquals(6, result.observations().size());
        assertTrue(result.observations().contains(new StructureObservation(StructureKind.SHIPWRECK, 67, -45)));
        assertTrue(result.observations().contains(new StructureObservation(StructureKind.VILLAGE, 67, -45)));
        assertTrue(result.observations().contains(new StructureObservation(StructureKind.RUINED_PORTAL, 67, -45)));
        assertTrue(result.observations().contains(new StructureObservation(StructureKind.OCEAN_RUIN, 67, -45)));
        assertTrue(result.observations().contains(new StructureObservation(StructureKind.TRAIL_RUINS, 67, -45)));
        assertTrue(result.observations().contains(new StructureObservation(StructureKind.TRIAL_CHAMBERS, 67, -45)));
    }

    @Test
    void countsNonLiftingStructuresButOnlyFeedsSupportedKindsToSolver(@TempDir Path world) throws Exception {
        Path regionDir = Files.createDirectories(world.resolve("region"));
        byte[] chunk = payloadWithLength(3, chunkNbtWithIds(true,
                "minecraft:desert_pyramid", "minecraft:village_plains", "minecraft:end_city"));
        Files.write(regionDir.resolve("r.0.0.mca"), regionFile(List.of(chunk)));

        McaStructureScanner.ScanResult result = McaStructureScanner.scan(world);
        assertEquals(3, result.structuresFound());
        assertEquals(3, result.discoveredStructures().size());
        assertEquals(McaStructureScanner.SupportStatus.SUPPORTED,
                result.supportStatuses().get("minecraft:desert_pyramid"));
        assertEquals(McaStructureScanner.SupportStatus.SUPPORTED,
                result.supportStatuses().get("minecraft:village_plains"));
        assertEquals(McaStructureScanner.SupportStatus.TRIANGULAR,
                result.supportStatuses().get("minecraft:end_city"));
        assertTrue(result.elapsedNanos() >= 0);
        assertTrue(result.discoveredStructures().containsKey("minecraft:village_plains"));
        assertTrue(result.discoveredStructures().containsKey("minecraft:end_city"));
        assertEquals(2, result.observations().size());
        assertTrue(result.observations().stream()
                .anyMatch(obs -> obs.kind() == StructureKind.DESERT_PYRAMID));
        assertTrue(result.observations().stream()
                .anyMatch(obs -> obs.kind() == StructureKind.VILLAGE));
    }

    @Test
    void mcaObservationsFeedCapturedWorldAndLiftingReadiness() {
        CapturedWorld world = CapturedWorld.empty("1.21.4");
        List<StructureObservation> obs = List.of(
                new StructureObservation(StructureKind.DESERT_PYRAMID, 3, 4),
                new StructureObservation(StructureKind.IGLOO, 100, 200),
                new StructureObservation(StructureKind.SHIPWRECK, -50, 80));
        CapturedWorld withStructures = CapturedWorlds.withStructures(world, obs);
        assertEquals(obs, CrackPipeline.toObservations(withStructures));
        CrackPipeline.SeedBits bits = CrackPipeline.computeBits(withStructures);
        assertTrue(bits.declaredLifting() > 0.0);
        assertTrue(bits.effectiveLifting() > 0.0);
    }

    private static byte[] chunkNbt(boolean modernPath) throws Exception {
        return chunkNbtWithIds(modernPath, "minecraft:desert_pyramid");
    }

    private static byte[] chunkNbtWithIds(boolean modernPath, String... ids) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeByte(10);
        out.writeUTF("");
        if (modernPath) {
            out.writeByte(10);
            out.writeUTF("structures");
            out.writeByte(10);
            out.writeUTF("starts");
            for (String id : ids) writeStart(out, id);
            out.writeByte(0);
            out.writeByte(0);
        } else {
            out.writeByte(10);
            out.writeUTF("Level");
            out.writeByte(10);
            out.writeUTF("Structures");
            out.writeByte(10);
            out.writeUTF("Starts");
            for (String id : ids) writeStart(out, id);
            out.writeByte(0);
            out.writeByte(0);
            out.writeByte(0);
        }
        out.writeByte(0);
        out.flush();
        return bytes.toByteArray();
    }

    private static void writeStart(DataOutputStream out, String name) throws Exception {
        out.writeByte(10);
        out.writeUTF(name);
        out.writeByte(8);
        out.writeUTF("id");
        out.writeUTF(name);
        out.writeByte(3);
        out.writeUTF("ChunkX");
        out.writeInt(67);
        out.writeByte(3);
        out.writeUTF("ChunkZ");
        out.writeInt(-45);
        out.writeByte(0);
    }

    private static byte[] gzipCompressed(byte[] nbt) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(bytes)) {
            gzip.write(nbt);
        }
        return bytes.toByteArray();
    }

    private static byte[] zlibCompressed(byte[] nbt) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DeflaterOutputStream deflater = new DeflaterOutputStream(bytes)) {
            deflater.write(nbt);
        }
        return bytes.toByteArray();
    }

    private static byte[] payloadWithLength(int compression, byte[] compressed) {
        byte[] out = new byte[5 + compressed.length];
        int length = compressed.length + 1;
        out[0] = (byte) (length >>> 24);
        out[1] = (byte) (length >>> 16);
        out[2] = (byte) (length >>> 8);
        out[3] = (byte) length;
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
            header[i * 4] = (byte) (location >>> 24);
            header[i * 4 + 1] = (byte) (location >>> 16);
            header[i * 4 + 2] = (byte) (location >>> 8);
            header[i * 4 + 3] = (byte) location;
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
