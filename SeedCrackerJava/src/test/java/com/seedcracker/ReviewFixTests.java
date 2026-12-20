package com.seedcracker;

import com.seedcracker.core.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class ReviewFixTests {
    @Test
    void outpostOnlyVerificationThrowsBeforeFastPath() {
        String version = "1.21.4";
        List<StructureObservation> obs = new ArrayList<>();
        StructureConfig cfg = StructureConfig.forStructure(StructureKind.PILLAGER_OUTPOST, version);
        JavaRandom rand = new JavaRandom(0L);
        rand.setRegionSeed(123L, 0, 0, cfg.salt);
        obs.add(new StructureObservation(StructureKind.PILLAGER_OUTPOST,
                rand.nextInt(cfg.offset()), rand.nextInt(cfg.offset())));
        CoreException error = assertThrows(CoreException.class, () -> LiftingSolver.solveDetailed(
                new LiftingSolver.LiftingSearchRequest(obs, version, 123L, new AtomicBoolean(), 1, false, 10)));
        assertTrue(error.getMessage().contains("没有可用于过滤的结构约束"));
    }

    @Test
    void effectiveAndLowStageBitsAreDistinct() {
        String version = "1.21.4";
        List<StructureObservation> village = new ArrayList<>();
        for (int i = 0; i < 5; i++) village.add(new StructureObservation(StructureKind.VILLAGE, i * 34, i * 34));
        assertTrue(LiftingSolver.effectiveLiftingConstraintBits(village, version) > 40.0);
        assertEquals(10.0, LiftingSolver.lowStageLiftingBits(village, version));

        List<StructureObservation> mixed = new ArrayList<>(village);
        mixed.add(new StructureObservation(StructureKind.PILLAGER_OUTPOST, 4, 5));
        assertEquals(LiftingSolver.effectiveLiftingConstraintBits(village, version),
                LiftingSolver.effectiveLiftingConstraintBits(mixed, version), 1e-9);
        assertEquals(LiftingSolver.lowStageLiftingBits(village, version),
                LiftingSolver.lowStageLiftingBits(mixed, version), 1e-9);
    }

    @Test
    void lowStageBitsDoNotAffectSolverAdmission() {
        String version = "1.21.4";
        long seed = 114514191980L & ((1L << 48) - 1);
        StructureConfig cfg = StructureConfig.forStructure(StructureKind.VILLAGE, version);
        List<StructureObservation> village = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            JavaRandom random = new JavaRandom(0L);
            random.setRegionSeed(seed, i, i + 7, cfg.salt);
            village.add(new StructureObservation(StructureKind.VILLAGE,
                    i * cfg.spacing + random.nextInt(cfg.offset()),
                    (i + 7) * cfg.spacing + random.nextInt(cfg.offset())));
        }
        assertTrue(LiftingSolver.effectiveLiftingConstraintBits(village, version) >= 40.0);
        assertEquals(10.0, LiftingSolver.lowStageLiftingBits(village, version));

        LiftingSolver.DetailedSolveReport report = LiftingSolver.solveDetailed(
                new LiftingSolver.LiftingSearchRequest(village, version, seed,
                        new AtomicBoolean(), 1, false, 10));
        assertTrue(report.candidates().contains(seed));
        assertEquals(10.0, report.lowStageBits(), 1e-9);
        assertEquals(18, report.lowBits());
    }

    @Test
    void admissionErrorMessageNamesBothMetrics() {
        CoreException first = CoreException.notEnoughDeclaredOrEffectiveBits(39.0, 50.0, 40.0);
        assertTrue(first.getMessage().contains("声明位 39.00"), first.getMessage());
        assertTrue(first.getMessage().contains("有效约束位 50.00"), first.getMessage());
        assertTrue(first.getMessage().contains("低阶段可用位不参与准入"), first.getMessage());

        CoreException second = CoreException.notEnoughDeclaredOrEffectiveBits(50.0, 39.0, 40.0);
        assertTrue(second.getMessage().contains("声明位 50.00"), second.getMessage());
        assertTrue(second.getMessage().contains("有效约束位 39.00"), second.getMessage());
        assertTrue(second.getMessage().contains("低阶段可用位不参与准入"), second.getMessage());
    }

    @Test
    void solverGateErrorNamesBothMetrics() {
        String version = "1.21.4";
        List<StructureObservation> villages = new ArrayList<>();
        for (int i = 0; i < 4; i++) villages.add(new StructureObservation(StructureKind.VILLAGE, i * 34, i * 34));
        CoreException error = assertThrows(CoreException.class, () -> LiftingSolver.solveDetailed(
                new LiftingSolver.LiftingSearchRequest(villages, version, null,
                        new AtomicBoolean(), 1, false, 10)));
        assertTrue(error.getMessage().contains("声明位"), error.getMessage());
        assertTrue(error.getMessage().contains("有效约束位"), error.getMessage());
        assertTrue(error.getMessage().contains("低阶段可用位不参与准入"), error.getMessage());
    }

    @Test
    void duplicateConstraintsDoNotReduceSolutionQuality() {
        String version = "1.21.4";
        long seed = 114514191980L & ((1L << 48) - 1);
        StructureConfig cfg = StructureConfig.forStructure(StructureKind.VILLAGE, version);
        List<StructureObservation> base = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            JavaRandom random = new JavaRandom(0L);
            random.setRegionSeed(seed, i, i + 7, cfg.salt);
            base.add(new StructureObservation(StructureKind.VILLAGE,
                    i * cfg.spacing + random.nextInt(cfg.offset()),
                    (i + 7) * cfg.spacing + random.nextInt(cfg.offset())));
        }
        List<StructureObservation> duplicated = new ArrayList<>(base);
        duplicated.addAll(base);

        LiftingSolver.DetailedSolveReport plain = LiftingSolver.solveDetailed(
                new LiftingSolver.LiftingSearchRequest(base, version, seed, new AtomicBoolean(), 1, false, 10));
        LiftingSolver.DetailedSolveReport deduped = LiftingSolver.solveDetailed(
                new LiftingSolver.LiftingSearchRequest(duplicated, version, seed, new AtomicBoolean(), 1, false, 10));
        assertEquals(plain.candidates(), deduped.candidates());
        assertEquals(plain.constraintChecks(), deduped.constraintChecks());
        assertEquals(plain.profiles().size(), deduped.profiles().size());
    }

    @Test
    void lowStageNeutralConstraintsAreSkipped() {
        String version = "1.21.4";
        StructureConfig odd = StructureConfig.forStructure(StructureKind.RUINED_PORTAL, version);
        assertTrue(odd.offset() > 0 && (odd.offset() & 1) == 1,
                "ruined_portal offset should be odd in this version");
        assertEquals(0, StructureConfig.lowStageFactorBits(odd.offset()));
        assertEquals(0, StructureConfig.lowStageFactorBits(32));
        assertEquals(1, StructureConfig.lowStageFactorBits(26));
    }

    @Test
    void readinessUsesEffectiveBitsAndReportsLowStageLimitation() {
        CapturedWorld empty = CapturedWorld.empty("1.21.4");
        PathReadiness outpostOnly = CrackPipeline.readiness(CrackPath.LIFTING, empty,
                new CrackPipeline.SeedBits(50.0, 0.0, 0.0, 0.0));
        assertFalse(outpostOnly.ready());
        assertTrue(outpostOnly.reason().contains("没有有效的 lifting 约束"));

        PathReadiness villageOnly = CrackPipeline.readiness(CrackPath.LIFTING, empty,
                new CrackPipeline.SeedBits(50.0, 50.0, 0.0, 0.0));
        assertTrue(villageOnly.ready());
        assertTrue(villageOnly.reason().contains("无法低阶段加速"));

        PathReadiness hashed = CrackPipeline.readiness(CrackPath.HASHED_SEED, empty,
                new CrackPipeline.SeedBits(0.0, 0.0, 0.0, 0.0), 123L);
        assertTrue(hashed.ready());

        PathReadiness traditional = CrackPipeline.readiness(CrackPath.TRADITIONAL_STRUCTURES, empty,
                new CrackPipeline.SeedBits(0.0, 0.0, 0.0, 40.0));
        assertFalse(traditional.ready());
        assertTrue(traditional.reason().contains("尚未实现"));
    }

    @Test
    void bedrockNamespaceAndCountGate() {
        assertTrue(new CapturedWorld.BedrockBlock(0, -60, 0, "minecraft:bedrock").isBedrock());
        assertTrue(new CapturedWorld.BedrockBlock(1, -60, 0, "BEDROCK").isBedrock());
        assertFalse(new CapturedWorld.BedrockBlock(2, -60, 0, "minecraft:stone").isBedrock());
        List<com.seedcracker.core.CapturedWorld.BedrockBlock> blocks = new ArrayList<>();
        for (int i = 0; i < 4; i++) blocks.add(new com.seedcracker.core.CapturedWorld.BedrockBlock(i, -60, 0, "minecraft:bedrock"));
        CapturedWorld world = new CapturedWorld("1.21.4", null, blocks, null, null);
        PathReadiness ready = CrackPipeline.readiness(CrackPath.BEDROCK, world,
                new CrackPipeline.SeedBits(0, 0, 0, 0));
        assertTrue(ready.ready());
        assertTrue(ready.reason().contains("4"));
    }

    @Test
    void nullStructureKindIsFiltered() {
        CapturedWorld world = new CapturedWorld("1.21.4", null, null,
                java.util.List.of(new CapturedWorld.StructureInput(null, 1, 2)), null);
        assertTrue(CrackPipeline.toObservations(world).isEmpty());
    }

    @Test
    void invalidSeedValueHasContext() {
        CapturedWorld.CapturedSeedJson seed = new CapturedWorld.CapturedSeedJson("", SeedSource.LOGIN_PACKET);
        CoreException error = assertThrows(CoreException.class, seed::valueAsLong);
        assertTrue(error.getMessage().contains("种子"));
    }

    @Test
    void snapshotVersionsAreAccepted() {
        assertTrue(StructureConfig.isModernRuleset("1.18-pre1"));
        assertTrue(StructureConfig.isModernRuleset("1.19.3-pre2"));
        assertTrue(StructureConfig.isModernRuleset("1.21.4-rc1"));
        assertFalse(StructureConfig.isModernRuleset("1.17.1-pre1"));
    }

    @Test
    void liftedLowBitsScratchMatchesFreshRandom() {
        StructureConfig cfg = StructureConfig.forStructure(StructureKind.SHIPWRECK, "1.21.4");
        StructureData data = new StructureData(new StructureObservation(StructureKind.SHIPWRECK, 67, -45), cfg);
        JavaRandom scratch = new JavaRandom(0L);
        for (long low : new long[]{0L, 1L, 0xABCDEFL, 0x7FFFFL}) {
            assertEquals(data.liftingLowBitsMatch(low), data.liftingLowBitsMatch(low, scratch));
        }
    }

    @Test
    void sessionProgressResetsBetweenRuns() {
        String version = "1.21.4";
        StructureConfig cfg = StructureConfig.forStructure(StructureKind.IGLOO, version);
        List<StructureObservation> obs = new ArrayList<>();
        long seed = 114514191980L;
        for (int i = 0; i < 5; i++) {
            JavaRandom r = new JavaRandom(0L);
            r.setRegionSeed(seed, i, i + 7, cfg.salt);
            obs.add(new StructureObservation(StructureKind.IGLOO,
                    i * cfg.spacing + r.nextInt(cfg.offset()),
                    (i + 7) * cfg.spacing + r.nextInt(cfg.offset())));
        }
        SearchSession session = new SearchSession();
        session.progressCounter().set(999_999L);
        LiftingSolver.solveDetailed(new LiftingSolver.LiftingSearchRequest(obs, version, null, new AtomicBoolean(), 2, true, 10), session);
        assertTrue(session.progressCounter().get() > 0L);
        LiftingSolver.solveDetailed(new LiftingSolver.LiftingSearchRequest(obs, version, null, new AtomicBoolean(), 2, true, 10), session);
        assertTrue(session.progressCounter().get() <= (1L << 29) + 1);
    }
}
