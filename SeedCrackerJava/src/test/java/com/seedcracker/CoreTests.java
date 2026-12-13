package com.seedcracker;

import com.seedcracker.core.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class CoreTests {
    @Test
    void classificationIsSourceBased() {
        assertEquals(SeedKind.HASHED_SEED, SeedClassifier.classify(0L, SeedSource.LOGIN_PACKET));
        assertEquals(SeedKind.HASHED_SEED, SeedClassifier.classify(0L, SeedSource.RESPAWN_PACKET));
        assertEquals(SeedKind.UNKNOWN, SeedClassifier.classify(0L, SeedSource.USER_INPUT));
        assertEquals(SeedKind.STRUCTURE_SEED_48,
                SeedClassifier.classify(0L, SeedSource.BEDROCK_CRACKER));
        assertEquals(SeedKind.RAW_WORLD_SEED,
                SeedClassifier.classify(0L, SeedSource.WORLD_FOLDER));
    }

    @Test
    void javaRandomKnownSequence() {
        JavaRandom random = new JavaRandom(0L);
        int[] expected = {-1155484576, -723955400, 1033096058, -1690734402, -1557280266};
        for (int value : expected) assertEquals(value, random.nextInt());
    }

    @Test
    void hashedRecoveryRoundtrip() {
        long world = 765906787396911863L;
        long structure = HashedSeeds.structureSeedOf(world);
        long hashed = HashedSeeds.toHash(world);
        List<Long> recovered = HashedSeeds.fromHash(structure, hashed);
        assertTrue(recovered.contains(world));
        assertTrue(recovered.size() <= 2);
    }

    @Test
    void regionDataUsesJavaDivision() {
        StructureConfig cfg = StructureConfig.forStructure(StructureKind.DESERT_PYRAMID, "1.21.4");
        int region = -1;
        int chunk = region * cfg.spacing;
        StructureData data = new StructureData(new StructureObservation(StructureKind.DESERT_PYRAMID, chunk, chunk), cfg);
        assertEquals(region, data.regionX);
        assertEquals(region, data.regionZ);
        assertEquals(0, data.offsetX);
        assertEquals(0, data.offsetZ);
    }

    @Test
    void structureCanStartMatchesSyntheticObservation() {
        String version = "1.21.4";
        StructureKind kind = StructureKind.DESERT_PYRAMID;
        StructureConfig cfg = StructureConfig.forStructure(kind, version);
        long seed = 765906787396911863L & HashedSeeds.MASK48;
        int regionX = 3;
        int regionZ = -2;
        JavaRandom regionRand = new JavaRandom(0L);
        regionRand.setRegionSeed(seed, regionX, regionZ, cfg.salt);
        int offsetX = regionRand.nextInt(cfg.offset());
        int offsetZ = regionRand.nextInt(cfg.offset());
        int chunkX = regionX * cfg.spacing + offsetX;
        int chunkZ = regionZ * cfg.spacing + offsetZ;
        StructureData data = new StructureData(new StructureObservation(kind, chunkX, chunkZ), cfg);
        assertEquals(regionX, data.regionX);
        assertEquals(regionZ, data.regionZ);
        assertEquals(offsetX, data.offsetX);
        assertEquals(offsetZ, data.offsetZ);
        assertTrue(data.canStart(seed));
    }

    @Test
    void solveDiagnosticsExposeBitsByKindAndElapsed() {
        String version = "1.21.10";
        List<StructureObservation> obs = List.of(
                new StructureObservation(StructureKind.SHIPWRECK, 3, 4),
                new StructureObservation(StructureKind.SHIPWRECK, 7, 9),
                new StructureObservation(StructureKind.VILLAGE, 11, 13));
        assertEquals(LiftingSolver.declaredLiftingBits(obs, version),
                LiftingSolver.declaredBits(StructureKind.SHIPWRECK, version) * 2
                        + LiftingSolver.declaredBits(StructureKind.VILLAGE, version), 1e-9);
        Map<StructureKind, Double> byKind = LiftingSolver.declaredBitsByKind(obs, version);
        assertEquals(2 * LiftingSolver.declaredBits(StructureKind.SHIPWRECK, version),
                byKind.get(StructureKind.SHIPWRECK), 1e-9);
        assertEquals(LiftingSolver.declaredBits(StructureKind.VILLAGE, version),
                byKind.get(StructureKind.VILLAGE), 1e-9);
        LiftingSolver.SolveReport report = new LiftingSolver.SolveReport(
                List.of(1L, 2L), 7, 40.0, 38.0, 38.0, 1_500_000L);
        assertEquals(1, report.elapsedMillis());
        assertEquals(7, report.lowCandidates());
        assertEquals(List.of(1L, 2L), report.candidates());
    }

    @Test
    void lowBitFilterIsNeutralForOddOffset() {
        String version = "1.21.10";
        StructureKind kind = StructureKind.RUINED_PORTAL;
        StructureConfig cfg = StructureConfig.forStructure(kind, version);
        assertEquals(25, cfg.offset());
        long seed = 114514191980L & HashedSeeds.MASK48;
        int regionX = -1;
        int regionZ = -4;
        JavaRandom regionRand = new JavaRandom(0L);
        regionRand.setRegionSeed(seed, regionX, regionZ, cfg.salt);
        int chunkX = regionX * cfg.spacing + regionRand.nextInt(cfg.offset());
        int chunkZ = regionZ * cfg.spacing + regionRand.nextInt(cfg.offset());
        StructureData data = new StructureData(new StructureObservation(kind, chunkX, chunkZ), cfg);
        assertTrue(data.canStart(seed));
        assertTrue(data.liftingLowBitsMatch(0L));
        assertTrue(data.liftingLowBitsMatch(0xABCDEFL));
    }

    @Test
    void scratchReuseMatchesFreshRandomCanStart() {
        String version = "1.21.10";
        long seed = 765906787396911863L & HashedSeeds.MASK48;
        JavaRandom scratch = new JavaRandom(0L);
        for (StructureKind kind : new StructureKind[]{
                StructureKind.DESERT_PYRAMID, StructureKind.SHIPWRECK, StructureKind.VILLAGE}) {
            StructureConfig cfg = StructureConfig.forStructure(kind, version);
            for (int region = -3; region <= 3; region++) {
                JavaRandom r = new JavaRandom(0L);
                r.setRegionSeed(seed, region, region * 2, cfg.salt);
                StructureData data = new StructureData(new StructureObservation(kind,
                        region * cfg.spacing + r.nextInt(cfg.offset()),
                        region * 2 * cfg.spacing + r.nextInt(cfg.offset())), cfg);
                assertTrue(data.canStart(seed));
                assertTrue(data.canStart(seed, scratch));
            }
        }
    }

    @Test
    void solveDetailedVerifiesExpectedSeedWithoutBruteForce() {
        String version = "1.21.4";
        long seed = 114514191980L & HashedSeeds.MASK48;
        StructureConfig cfg = StructureConfig.forStructure(StructureKind.DESERT_PYRAMID, version);
        List<StructureObservation> obs = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            JavaRandom r = new JavaRandom(0L);
            r.setRegionSeed(seed, i, i + 7, cfg.salt);
            obs.add(new StructureObservation(StructureKind.DESERT_PYRAMID,
                    i * cfg.spacing + r.nextInt(cfg.offset()),
                    (i + 7) * cfg.spacing + r.nextInt(cfg.offset())));
        }
        LiftingSolver.DetailedSolveReport report = LiftingSolver.solveDetailed(
                new LiftingSolver.LiftingSearchRequest(obs, version, seed, new AtomicBoolean(), 4, false, 1000));
        assertTrue(report.candidates().contains(seed));
        assertEquals(1, report.candidates().size());
        assertTrue(report.stoppedEarly());
        assertEquals(obs.size(), report.constraintChecks());
        assertTrue(report.highCandidatesScanned() <= 1);
    }

    @Test
    void solveDetailedWithWrongExpectedSeedReportsNoMatch() {
        String version = "1.21.4";
        long seed = 114514191980L & HashedSeeds.MASK48;
        StructureConfig cfg = StructureConfig.forStructure(StructureKind.DESERT_PYRAMID, version);
        List<StructureObservation> obs = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            JavaRandom r = new JavaRandom(0L);
            r.setRegionSeed(seed, i, i + 7, cfg.salt);
            obs.add(new StructureObservation(StructureKind.DESERT_PYRAMID,
                    i * cfg.spacing + r.nextInt(cfg.offset()),
                    (i + 7) * cfg.spacing + r.nextInt(cfg.offset())));
        }
        LiftingSolver.DetailedSolveReport report = LiftingSolver.solveDetailed(
                new LiftingSolver.LiftingSearchRequest(obs, version, seed + 1, new AtomicBoolean(), 4, false, 1000));
        assertTrue(report.candidates().isEmpty());
        assertFalse(report.stoppedEarly());
        assertFalse(report.rejectedByKind().isEmpty());
    }

    @Test
    void solveDetailedHonoursPreCancelledToken() {
        String version = "1.21.4";
        StructureConfig cfg = StructureConfig.forStructure(StructureKind.IGLOO, version);
        long seed = 114514191980L & HashedSeeds.MASK48;
        List<StructureObservation> obs = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            JavaRandom r = new JavaRandom(0L);
            r.setRegionSeed(seed, i, i + 7, cfg.salt);
            obs.add(new StructureObservation(StructureKind.IGLOO,
                    i * cfg.spacing + r.nextInt(cfg.offset()),
                    (i + 7) * cfg.spacing + r.nextInt(cfg.offset())));
        }
        LiftingSolver.DetailedSolveReport report = LiftingSolver.solveDetailed(
                new LiftingSolver.LiftingSearchRequest(obs, version, null, new AtomicBoolean(true), 4, false, 1000));
        assertTrue(report.cancelled());
        assertTrue(report.candidates().isEmpty());
        assertEquals(0, report.highCandidatesScanned());
    }

    @Test
    void solveDetailedStopAfterFirstReturnsOneCandidate() {
        String version = "1.21.4";
        StructureConfig cfg = StructureConfig.forStructure(StructureKind.IGLOO, version);
        long seed = 114514191980L & HashedSeeds.MASK48;
        List<StructureObservation> obs = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            JavaRandom r = new JavaRandom(0L);
            r.setRegionSeed(seed, i, i + 7, cfg.salt);
            obs.add(new StructureObservation(StructureKind.IGLOO,
                    i * cfg.spacing + r.nextInt(cfg.offset()),
                    (i + 7) * cfg.spacing + r.nextInt(cfg.offset())));
        }
        LiftingSolver.DetailedSolveReport report = LiftingSolver.solveDetailed(
                new LiftingSolver.LiftingSearchRequest(obs, version, null, new AtomicBoolean(), 2, true, 1000));
        assertTrue(report.stoppedEarly());
        assertEquals(1, report.candidates().size());
        // stopAfterFirst returns the first seed in scan order, which need not be the
        // observation source when several structure seeds satisfy the same constraints.
        assertTrue(report.highCandidatesScanned() > 0);
    }

    @Test
    void additionalLinearStructuresUseDocumentedConfigs() {
        assertEquals(new StructureConfig(34, 8, 10387312).offset(),
                StructureConfig.forStructure(StructureKind.VILLAGE, "1.21.10").offset());
        assertEquals(34222645, StructureConfig.forStructure(StructureKind.RUINED_PORTAL, "1.21.10").salt);
        assertEquals(14357621, StructureConfig.forStructure(StructureKind.OCEAN_RUIN, "1.21.10").salt);
        assertEquals(83469867, StructureConfig.forStructure(StructureKind.TRAIL_RUINS, "1.21.10").salt);
        assertEquals(94251327, StructureConfig.forStructure(StructureKind.TRIAL_CHAMBERS, "1.21.10").salt);
        assertEquals("试炼大厅", StructureKind.TRIAL_CHAMBERS.displayName());
    }

    @Test
    void pillagerOutpostDeclaredButNotEffective() {
        String version = "1.21.4";
        List<StructureObservation> obs = List.of(
                new StructureObservation(StructureKind.PILLAGER_OUTPOST, 4, 5));
        double declared = LiftingSolver.declaredLiftingBits(obs, version);
        double effective = LiftingSolver.effectiveLiftingConstraintBits(obs, version);
        assertTrue(Math.abs(declared - LiftingSolver.declaredBits(StructureKind.PILLAGER_OUTPOST, version)) < 1e-9);
        assertEquals(0.0, effective);
    }

    @Test
    void gatesArePathSpecific() {
        CrackPipeline.SeedBits bits = new CrackPipeline.SeedBits(40.0, 40.0, 40.0, 0.0);
        CapturedWorld world = CapturedWorld.empty("1.21.4");
        assertTrue(CrackPipeline.readiness(CrackPath.LIFTING, world, bits).ready());
        assertFalse(CrackPipeline.readiness(CrackPath.TRADITIONAL_STRUCTURES, world, bits).ready());
    }

    @Test
    void captureJsonRoundTripAndSignedSeedValue() throws Exception {
        CapturedWorld world = CapturedWorld.empty("1.21.4");
        String json = world.toPrettyJson();
        assertTrue(json.contains("mc_version"));
        assertEquals("1.21.4", CapturedWorld.fromJson(json).mcVersion());

        String signedJson = """
                {
                  "mc_version": "1.21.4",
                  "seeds": [{"value": "-12345", "source": "LOGIN_PACKET"}],
                  "bedrock_blocks": [],
                  "structures": [],
                  "pillar_seed": null
                }
                """;
        CapturedWorld signed = CapturedWorld.fromJson(signedJson);
        assertEquals(-12345L, signed.seeds().get(0).valueAsLong());
        assertEquals(SeedKind.HASHED_SEED,
                new CapturedSeed(signed.seeds().get(0).valueAsLong(), signed.seeds().get(0).source()).kind());
    }

    @Test
    void displayNamesAreChinese() {
        assertEquals("散列化种子", SeedKind.HASHED_SEED.displayName());
        assertEquals("登录包", SeedSource.LOGIN_PACKET.displayName());
        assertEquals("沙漠神殿", StructureKind.DESERT_PYRAMID.displayName());
        assertEquals("平移结构（lifting）", CrackPath.LIFTING.displayName());
        assertEquals("世界文件夹", SeedSource.WORLD_FOLDER.displayName());
    }

    @Test
    void readinessReasonsAreChinese() {
        CrackPipeline.SeedBits bits = new CrackPipeline.SeedBits(40.0, 40.0, 40.0, 0.0);
        CapturedWorld world = CapturedWorld.empty("1.21.4");
        PathReadiness lifting = CrackPipeline.readiness(CrackPath.LIFTING, world, bits);
        assertTrue(lifting.ready());
        assertTrue(lifting.reason().contains("lifting"));
        assertFalse(CrackPipeline.readiness(CrackPath.BEDROCK, world, bits).reason().contains("bedrock"));
    }

    @Test
    void worldFolderFromLevelDat(@TempDir Path folder) throws Exception {
        long worldSeed = 765906787396911863L;
        byte[] nbt = gzippedLevelDat(worldSeed, "测试世界", "1.21.4");
        Files.write(folder.resolve("level.dat"), nbt);
        Files.writeString(folder.resolve("server.properties"), "level-name=ignored\nlevel-seed=12345\n");

        WorldFolderReader.WorldInfo info = WorldFolderReader.read(folder);
        assertEquals(worldSeed, info.worldSeed());
        assertEquals("测试世界", info.worldName());
        assertEquals("1.21.4", info.mcVersion());
        assertEquals(HashedSeeds.toHash(worldSeed), info.hashedSeed());
        assertEquals(SeedKind.RAW_WORLD_SEED, SeedClassifier.classify(info.worldSeed(), info.seedSource()));
    }

    @Test
    void worldFolderWithSeedZeroIsStillKnownSeed(@TempDir Path folder) throws Exception {
        Files.write(folder.resolve("level.dat"), gzippedLevelDat(0L, "零种子世界", "1.21.4"));
        WorldFolderReader.WorldInfo info = WorldFolderReader.read(folder);
        assertEquals(0L, info.worldSeed());
        assertEquals(HashedSeeds.toHash(0L), info.hashedSeed());
        assertTrue(info.seedDetail().contains("level.dat"));
    }

    @Test
    void worldFolderFromModernWorldGenSettingsSeed(@TempDir Path folder) throws Exception {
        long worldSeed = -123456789012345L;
        Files.write(folder.resolve("level.dat"), modernLevelDat(worldSeed, "现代世界", "1.21.4"));
        WorldFolderReader.WorldInfo info = WorldFolderReader.read(folder);
        assertEquals(worldSeed, info.worldSeed());
        assertEquals("现代世界", info.worldName());
        assertEquals("1.21.4", info.mcVersion());
        assertTrue(info.seedDetail().contains("WorldGenSettings.seed"));
        assertEquals(HashedSeeds.toHash(worldSeed), info.hashedSeed());
    }

    @Test
    void worldFolderFromServerProperties(@TempDir Path folder) throws Exception {
        Files.writeString(folder.resolve("server.properties"),
                "level-name=server-world\nlevel-seed=hello\n");
        WorldFolderReader.WorldInfo info = WorldFolderReader.read(folder);
        assertEquals(MinecraftSeeds.fromString("hello"), info.worldSeed());
        assertEquals("server-world", info.worldName());
        assertTrue(info.seedDetail().contains("server.properties"));
    }

    @Test
    void worldFolderFromParentServerProperties(@TempDir Path parent) throws Exception {
        Files.writeString(parent.resolve("server.properties"),
                "level-name=parent-world\nlevel-seed=-98765\n");
        Path folder = Files.createDirectories(parent.resolve("world"));
        WorldFolderReader.WorldInfo info = WorldFolderReader.read(folder);
        assertEquals(-98765L, info.worldSeed());
        assertEquals("parent-world", info.worldName());
        assertTrue(info.seedDetail().contains("server.properties"));
    }

    @Test
    void levelDatReadsPlainAndZlibNbt(@TempDir Path folder) throws Exception {
        long plainSeed = 111111111111L;
        Files.write(folder.resolve("level.dat"), plainLevelDat(plainSeed, "plain", "1.20.4"));
        WorldFolderReader.WorldInfo plain = WorldFolderReader.read(folder);
        assertEquals(plainSeed, plain.worldSeed());
        assertEquals("plain", plain.worldName());
        assertEquals("1.20.4", plain.mcVersion());

        long zlibSeed = -222222222222L;
        Files.write(folder.resolve("level.dat"), zlibLevelDat(zlibSeed, "zlib", "1.21.1"));
        WorldFolderReader.WorldInfo zlib = WorldFolderReader.read(folder);
        assertEquals(zlibSeed, zlib.worldSeed());
        assertEquals("zlib", zlib.worldName());
        assertEquals("1.21.1", zlib.mcVersion());
    }

    private static byte[] modernLevelDat(long seed, String name, String version) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(new GZIPOutputStream(bytes))) {
            out.writeByte(10);
            out.writeUTF("");
            out.writeByte(10);
            out.writeUTF("Data");
            out.writeByte(10);
            out.writeUTF("WorldGenSettings");
            out.writeByte(4);
            out.writeUTF("seed");
            out.writeLong(seed);
            out.writeByte(0);
            out.writeByte(8);
            out.writeUTF("LevelName");
            out.writeUTF(name);
            out.writeByte(10);
            out.writeUTF("Version");
            out.writeByte(8);
            out.writeUTF("Name");
            out.writeUTF(version);
            out.writeByte(0);
            out.writeByte(0);
            out.writeByte(0);
        }
        return bytes.toByteArray();
    }

    private static byte[] gzippedLevelDat(long seed, String name, String version) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(new GZIPOutputStream(bytes))) {
            writeLevelDat(out, seed, name, version);
        }
        return bytes.toByteArray();
    }

    private static byte[] zlibLevelDat(long seed, String name, String version) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (var deflater = new java.util.zip.DeflaterOutputStream(bytes);
             DataOutputStream out = new DataOutputStream(deflater)) {
            writeLevelDat(out, seed, name, version);
        }
        return bytes.toByteArray();
    }

    private static byte[] plainLevelDat(long seed, String name, String version) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            writeLevelDat(out, seed, name, version);
        }
        return bytes.toByteArray();
    }

    private static void writeLevelDat(DataOutputStream out, long seed, String name, String version) throws IOException {
        out.writeByte(10);
        out.writeUTF("");
        // root: Data compound
        out.writeByte(10);
        out.writeUTF("Data");
        out.writeByte(4);
        out.writeUTF("RandomSeed");
        out.writeLong(seed);
        out.writeByte(8);
        out.writeUTF("LevelName");
        out.writeUTF(name);
        out.writeByte(10);
        out.writeUTF("Version");
        out.writeByte(8);
        out.writeUTF("Name");
        out.writeUTF(version);
        out.writeByte(0); // Version END
        out.writeByte(0); // Data END
        out.writeByte(0); // root END
    }
}
