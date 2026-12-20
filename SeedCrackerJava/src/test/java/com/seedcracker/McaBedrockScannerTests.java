package com.seedcracker;

import com.seedcracker.core.BedrockSolver;
import com.seedcracker.core.McaBedrockScanner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Synthetic Anvil chunk tests for the palette-based bedrock scanner. */
class McaBedrockScannerTests {
    @Test
    void extractsBedrockAndOtherFromBlockStatePalette(@TempDir Path nether) throws Exception {
        Path regionDir = Files.createDirectories(nether.resolve("region"));
        // Chunk (0,0): section 0 has bedrock at (x=2,y=3,z=5), stone elsewhere;
        // section 7 has bedrock at (x=7,y=125,z=9), stone elsewhere.
        Files.write(regionDir.resolve("r.0.0.mca"), regionFile(List.of(payload(3, chunkNbtWithBedrock("Sections", "Y")))));

        McaBedrockScanner.ScanResult result = McaBedrockScanner.scan(nether);
        assertEquals(1, result.regionFiles());
        assertEquals(1, result.chunksRead());
        assertTrue(result.blocks().contains(new BedrockSolver.Block(2, 3, 5, true)),
                "floor bedrock at (2,3,5) should be found; got " + result.blocks());
        assertTrue(result.blocks().contains(new BedrockSolver.Block(7, 125, 9, true)),
                "roof bedrock at (7,125,9) should be found; got " + result.blocks());
        assertEquals(2, result.bedrockFound());
        // Target-layer non-bedrock blocks are emitted as OTHER; non-target layers (y=0/5/122/127) are ignored.
        assertTrue(result.blocks().stream().anyMatch(b -> !b.bedrock()),
                "target layers should include OTHER observations");
        assertTrue(result.blocks().stream().noneMatch(b -> b.y() == 0 || b.y() == 5 || b.y() == 122 || b.y() == 127),
                "degenerate bedrock layers should be ignored");
    }

    @Test
    void extractsBedrockFromModernLowercaseSections(@TempDir Path nether) throws Exception {
        Path regionDir = Files.createDirectories(nether.resolve("region"));
        Files.write(regionDir.resolve("r.0.0.mca"), regionFile(List.of(
                payload(3, chunkNbtWithBedrock("sections", "Y")))));

        McaBedrockScanner.ScanResult result = McaBedrockScanner.scan(nether);
        assertEquals(1, result.chunksRead());
        assertTrue(result.blocks().contains(new BedrockSolver.Block(2, 3, 5, true)),
                "modern lowercase sections bedrock at (2,3,5) should be found; got " + result.blocks());
        assertTrue(result.blocks().contains(new BedrockSolver.Block(7, 125, 9, true)),
                "modern lowercase sections roof bedrock at (7,125,9) should be found; got " + result.blocks());
        assertEquals(2, result.bedrockFound());
    }

    @Test
    void emptyRegionDirYieldsNoBlocks(@TempDir Path nether) throws Exception {
        Files.createDirectories(nether.resolve("region"));
        McaBedrockScanner.ScanResult result = McaBedrockScanner.scan(nether);
        assertEquals(0, result.regionFiles());
        assertTrue(result.blocks().isEmpty());
    }

    @Test
    void mixedSampleCapReservesOtherAndSpreadsAcrossSpace() {
        List<BedrockSolver.Block> bedrock = new ArrayList<>();
        List<BedrockSolver.Block> other = new ArrayList<>();
        for (int i = 0; i < 400; i++) {
            bedrock.add(new BedrockSolver.Block(i, 1 + (i % 4), 0, true));
            other.add(new BedrockSolver.Block(i, 123 + (i % 4), 0, false));
        }
        List<BedrockSolver.Block> mixed = McaBedrockScanner.selectMixedSamples(bedrock, other, 150, 50);
        assertEquals(McaBedrockScanner.MAX_BLOCKS, mixed.size());
        assertEquals(150, mixed.stream().filter(BedrockSolver.Block::bedrock).count());
        assertEquals(50, mixed.stream().filter(b -> !b.bedrock()).count());
        assertTrue(mixed.stream().anyMatch(b -> b.x() >= 300),
                "spread sampling should reach the end of a large region, got x range "
                        + mixed.stream().mapToInt(BedrockSolver.Block::x).min().orElse(-1)
                        + ".." + mixed.stream().mapToInt(BedrockSolver.Block::x).max().orElse(-1));
    }

    @Test
    void mixedSampleCapBackfillsWhenOneKindIsMissing() {
        List<BedrockSolver.Block> bedrock = new ArrayList<>();
        for (int i = 0; i < 300; i++) bedrock.add(new BedrockSolver.Block(i, 1, 0, true));
        List<BedrockSolver.Block> mixed = McaBedrockScanner.selectMixedSamples(bedrock, List.of(), 150, 50);
        assertEquals(McaBedrockScanner.MAX_BLOCKS, mixed.size());
        assertTrue(mixed.stream().allMatch(BedrockSolver.Block::bedrock));
    }

    /** Root compound with xPos/zPos and a Sections list of two sections. */
    private static byte[] chunkNbtWithBedrock(String sectionsKey, String yKey) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeByte(10); out.writeUTF("");
        out.writeByte(3); out.writeUTF("xPos"); out.writeInt(0);
        out.writeByte(3); out.writeUTF("zPos"); out.writeInt(0);
        // TAG_List of section compounds under the configurable key name.
        out.writeByte(9); out.writeUTF(sectionsKey);
        out.writeByte(10); out.writeInt(2);
        writeSection(out, 0, 3 * 256 + 5 * 16 + 2, yKey);
        writeSection(out, 7, 13 * 256 + 9 * 16 + 7, yKey);
        out.writeByte(0);
        out.flush();
        return bytes.toByteArray();
    }

    /** One section compound body: byte Y + block_states{ palette[stone,bedrock], data[packed longs] }. */
    private static void writeSection(DataOutputStream out, int sectionY, int bedrockIndex, String yKey) throws Exception {
        // This is a list element, so no leading type/name — just the compound body.
        out.writeByte(1); out.writeUTF(yKey); out.writeByte(sectionY);

        out.writeByte(10); out.writeUTF("block_states");
        // palette: TAG_List of compound, element type 10, count 2
        out.writeByte(9); out.writeUTF("palette");
        out.writeByte(10); out.writeInt(2);
        writePaletteEntry(out, "minecraft:stone");
        writePaletteEntry(out, "minecraft:bedrock");
        // data: TAG_Long_Array, length = 4096 * 1 bit / 64 = 64 longs (bits=1 for palette size 2, but
        // scanner forces bits>=4, so we must pack for 4 bits: 4096*4/64 = 256 longs).
        int bits = 4;
        int perLong = 64 / bits;
        long[] packed = new long[4096 / perLong];
        packed[bedrockIndex / perLong] |= 1L << ((bedrockIndex % perLong) * bits); // palette index 1 = bedrock
        out.writeByte(12); out.writeUTF("data"); out.writeInt(packed.length);
        for (long v : packed) out.writeLong(v);
        out.writeByte(0); // end block_states compound
        out.writeByte(0); // end section compound (list element body)
    }

    private static void writePaletteEntry(DataOutputStream out, String name) throws Exception {
        // List element: compound body only.
        out.writeByte(8); out.writeUTF("Name"); out.writeUTF(name);
        out.writeByte(0);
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
