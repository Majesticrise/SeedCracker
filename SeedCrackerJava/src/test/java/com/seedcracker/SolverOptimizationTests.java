package com.seedcracker;

import com.seedcracker.core.ConstraintCheck;
import com.seedcracker.core.ConstraintProfile;
import com.seedcracker.core.CoreException;
import com.seedcracker.core.JavaRandom;
import com.seedcracker.core.LiftingSolver;
import com.seedcracker.core.SearchListener;
import com.seedcracker.core.SearchSession;
import com.seedcracker.core.StructureConfig;
import com.seedcracker.core.StructureData;
import com.seedcracker.core.StructureKind;
import com.seedcracker.core.StructureObservation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** 覆盖并行分片、约束画像、统一 SearchSession 与版本规则表。 */
class SolverOptimizationTests {
    private static final String VERSION = "1.21.4";
    private static final long SEED = 114514191980L & ((1L << 48) - 1);

    private static List<StructureObservation> observations(StructureKind kind, int count) {
        StructureConfig cfg = StructureConfig.forStructure(kind, VERSION);
        List<StructureObservation> out = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            JavaRandom random = new JavaRandom(0L);
            random.setRegionSeed(SEED, i, i + 7, cfg.salt);
            out.add(new StructureObservation(kind,
                    i * cfg.spacing + random.nextInt(cfg.offset()),
                    (i + 7) * cfg.spacing + random.nextInt(cfg.offset())));
        }
        return out;
    }

    private static LiftingSolver.LiftingSearchRequest request(List<StructureObservation> obs, int threads,
                                                              boolean stopAfterFirst) {
        return new LiftingSolver.LiftingSearchRequest(obs, VERSION, null, null, null, threads, stopAfterFirst, 1000);
    }

    private static int expectedThreads(int requested) {
        int cores = Math.max(1, Runtime.getRuntime().availableProcessors());
        return Math.min(requested, Math.min(cores, 32));
    }

    private static List<StructureObservation> observationsFor(StructureKind kind, long seed, int count) {
        StructureConfig cfg = StructureConfig.forStructure(kind, VERSION);
        List<StructureObservation> out = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            JavaRandom random = new JavaRandom(0L);
            random.setRegionSeed(seed, i, i + 7, cfg.salt);
            out.add(new StructureObservation(kind,
                    i * cfg.spacing + random.nextInt(cfg.offset()),
                    (i + 7) * cfg.spacing + random.nextInt(cfg.offset())));
        }
        return out;
    }

    @Test
    void autoThreadsUsesAvailableProcessors() {
        List<StructureObservation> obs = observations(StructureKind.IGLOO, 5);
        LiftingSolver.DetailedSolveReport report = LiftingSolver.solveDetailed(request(obs, 0, true));
        assertEquals(expectedThreads(Integer.MAX_VALUE), report.threads());
        assertEquals(1, report.candidates().size());
    }

    @Test
    void singleLowCandidateStillUsesStripes() {
        List<StructureObservation> obs = observations(StructureKind.IGLOO, 5);
        LiftingSolver.DetailedSolveReport report = LiftingSolver.solveDetailed(request(obs, 4, true));
        assertEquals(expectedThreads(4), report.threads());
        assertEquals(1, report.candidates().size());
        if (Runtime.getRuntime().availableProcessors() > 1) {
            assertTrue(report.threads() > 1, "单低位候选时也必须并行，而不是退化成串行");
        }
    }

    @Test
    void serialRequestStaysSerial() {
        List<StructureObservation> obs = observations(StructureKind.IGLOO, 5);
        LiftingSolver.DetailedSolveReport report = LiftingSolver.solveDetailed(request(obs, 1, true));
        assertEquals(1, report.threads());
        assertEquals(1, report.candidates().size());
    }

    @Test
    void constraintCheckMatchesStructureData() {
        String[] versions = {"1.21.4", "1.21.10"};
        for (String version : versions) {
            for (StructureKind kind : StructureKind.values()) {
                StructureConfig cfg = StructureConfig.forStructure(kind, version);
                for (int region = -3; region <= 3; region++) {
                    JavaRandom random = new JavaRandom(0L);
                    random.setRegionSeed(SEED, region, region * 2, cfg.salt);
                    StructureData data = new StructureData(new StructureObservation(kind,
                            region * cfg.spacing + random.nextInt(cfg.offset()),
                            region * 2 * cfg.spacing + random.nextInt(cfg.offset())), cfg);
                    ConstraintCheck check = new ConstraintCheck(data);
                    JavaRandom scratch = new JavaRandom(0L);
                    for (long seed : new long[]{SEED, SEED + 1, 0L, 1234567890123L}) {
                        assertEquals(data.canStart(seed, scratch), check.matches(seed, scratch),
                                kind + " / region " + region);
                    }
                }
            }
        }
    }

    @Test
    void profileOrderingIsDeterministic() {
        List<StructureObservation> obs = new ArrayList<>();
        obs.addAll(observations(StructureKind.IGLOO, 2));
        obs.addAll(observations(StructureKind.SHIPWRECK, 2));
        obs.addAll(observations(StructureKind.DESERT_PYRAMID, 2));

        LiftingSolver.DetailedSolveReport first = LiftingSolver.solveDetailed(request(obs, 2, true));
        LiftingSolver.DetailedSolveReport second = LiftingSolver.solveDetailed(request(obs, 2, true));

        List<StructureKind> firstOrder = first.profiles().stream().map(ConstraintProfile::kind).toList();
        List<StructureKind> secondOrder = second.profiles().stream().map(ConstraintProfile::kind).toList();
        assertEquals(firstOrder, secondOrder);
        assertEquals(6, firstOrder.size());
        for (int slot = 0; slot < first.profiles().size(); slot++) {
            ConstraintProfile profile = first.profiles().get(slot);
            assertEquals(slot, profile.slot());
            assertTrue(profile.selectivity() >= 0.0 && profile.selectivity() <= 1.0);
            assertTrue(profile.nanosPerCheck() >= 0.0);
            if (slot > 0) {
                assertTrue(first.profiles().get(slot - 1).selectivity() >= profile.selectivity(),
                        "约束必须按 selectivity 降序排列");
            }
        }
    }

    @Test
    void searchSessionCancelFromCandidateCallback() {
        List<StructureObservation> obs = observations(StructureKind.IGLOO, 5);
        SearchSession session = new SearchSession();
        AtomicInteger seen = new AtomicInteger();
        session.listener(new SearchListener() {
            @Override
            public boolean onCandidate(long candidate) {
                seen.incrementAndGet();
                return false;
            }
        });
        LiftingSolver.DetailedSolveReport report =
                LiftingSolver.solveDetailed(request(obs, 2, false), session);
        assertTrue(seen.get() >= 1, "至少应收到一个候选回调");
        assertEquals(seen.get(), report.candidates().size(), "每个被接受的候选都应回调一次");
        assertTrue(report.stoppedEarly());
        assertFalse(report.cancelled());
    }

    @Test
    void searchSessionFailurePropagates() {
        List<StructureObservation> obs = observations(StructureKind.IGLOO, 5);
        SearchSession session = new SearchSession();
        IllegalStateException boom = new IllegalStateException("listener boom");
        List<Throwable> reported = new ArrayList<>();
        session.listener(new SearchListener() {
            @Override
            public boolean onCandidate(long candidate) {
                throw boom;
            }

            @Override
            public void onFailure(Throwable error) {
                synchronized (reported) {
                    reported.add(error);
                }
            }
        });
        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> LiftingSolver.solveDetailed(request(obs, 2, false), session));
        assertSame(boom, thrown);
        synchronized (reported) {
            assertTrue(reported.contains(boom));
        }
    }

    @Test
    void progressIsMonotonicAndBounded() {
        List<StructureObservation> obs = observations(StructureKind.IGLOO, 5);
        SearchSession session = new SearchSession();
        List<long[]> samples = new ArrayList<>();
        session.listener(new SearchListener() {
            @Override
            public void onProgress(long scanned, long total) {
                synchronized (samples) {
                    samples.add(new long[]{scanned, total});
                }
            }
        });
        LiftingSolver.DetailedSolveReport report =
                LiftingSolver.solveDetailed(request(obs, 2, true), session);
        synchronized (samples) {
            long previous = -1L;
            for (long[] sample : samples) {
                assertTrue(sample[0] >= previous, "进度必须单调不减");
                assertTrue(sample[0] <= sample[1], "进度不能超过总数");
                previous = sample[0];
            }
        }
        assertTrue(report.highCandidatesScanned() <= report.totalHighCandidates());
    }

    @Test
    void sessionCancelBeforeSearchStopsImmediately() {
        List<StructureObservation> obs = observations(StructureKind.IGLOO, 5);
        SearchSession session = new SearchSession();
        session.cancel();
        LiftingSolver.DetailedSolveReport report =
                LiftingSolver.solveDetailed(request(obs, 2, false), session);
        assertTrue(report.cancelled());
        assertTrue(report.candidates().isEmpty());
        assertEquals(0L, report.highCandidatesScanned());
    }

    @Test
    void emptyEffectiveConstraintsThrow() {
        List<StructureObservation> obs = observations(StructureKind.PILLAGER_OUTPOST, 9);
        CoreException error = assertThrows(CoreException.class,
                () -> LiftingSolver.solveDetailed(request(obs, 2, false)));
        assertTrue(error.getMessage().contains("没有可用于过滤的结构约束"));
    }

    @Test
    void lowStageFactorBitsExcludesPowerOfTwoOffsets() {
        assertEquals(0, StructureConfig.lowStageFactorBits(32));
        assertEquals(0, StructureConfig.lowStageFactorBits(25));
        assertEquals(1, StructureConfig.lowStageFactorBits(26));
        assertEquals(1, StructureConfig.lowStageFactorBits(22));
        assertEquals(3, StructureConfig.lowStageFactorBits(24));
    }

    @Test
    void powerOfTwoOffsetStaysNeutralInLowStageAndMatchesExactCheck() {
        StructureConfig config = new StructureConfig(40, 24, 14357618);
        StructureData data = new StructureData(new StructureObservation(StructureKind.IGLOO, 0, 0), config);
        JavaRandom scratch = new JavaRandom(0L);
        for (long lower : new long[]{0L, 1L, 0x1234L, 0xFFFFFL, (1L << 20) - 1, -1L & ((1L << 20) - 1)}) {
            assertTrue(data.liftingLowBitsMatch(lower, scratch),
                    "2-power offset must not constrain low-stage candidates");
        }

        for (long seed : new long[]{0L, 1L, SEED, (1L << 48) - 1, 0xDEADBEEFC0FFEEL}) {
            boolean expectedMatch;
            {
                JavaRandom expected = new JavaRandom(0L);
                expected.setSeed(seed + config.salt);
                expectedMatch = expected.nextInt(config.offset()) == data.offsetX
                        && expected.nextInt(config.offset()) == data.offsetZ;
            }
            ConstraintCheck check = new ConstraintCheck(data);
            JavaRandom scratchCheck = new JavaRandom(0L);
            assertEquals(expectedMatch, check.matches(seed, scratchCheck),
                    "2-power fast path must agree with nextInt(bound) at seed " + seed);
        }
    }

    @Test
    void adaptiveLowStageFiltersVillageWithoutFullScan() {
        long seed = SEED;
        List<StructureObservation> obs = observationsFor(StructureKind.VILLAGE, seed, 5);
        assertTrue(LiftingSolver.lowStageLiftingBits(obs, VERSION) >= 10.0);

        // Verify low-stage filter behavior directly; known-seed correctness is covered by
        // CoreTests verification fast path and the golden-world regression.
        StructureConfig cfg = StructureConfig.forStructure(StructureKind.VILLAGE, VERSION);
        List<StructureData> data = obs.stream().map(o -> new StructureData(o, cfg)).toList();
        JavaRandom scratch = new JavaRandom(0L);
        for (StructureData d : data) {
            assertTrue(d.liftingLowBitsMatch(seed & ((1L << 18) - 1), scratch),
                    "true seed low bits must survive village filter");
        }
        int survivors = 0;
        for (int low = 0; low < (1 << 18); low++) {
            boolean ok = true;
            for (StructureData d : data) {
                if (!d.liftingLowBitsMatch(low, scratch)) { ok = false; break; }
            }
            if (ok) survivors++;
        }
        assertTrue(survivors < (1 << 12), "village low stage should cut candidates well below 2^19, got " + survivors);
    }

    @Test
    void adaptiveLowStageUsesMoreBitsForOffset24() {
        long seed = SEED;
        List<StructureObservation> obs = observationsFor(StructureKind.IGLOO, seed, 5);
        assertTrue(LiftingSolver.lowStageLiftingBits(obs, VERSION) >= 30.0);

        StructureConfig cfg = StructureConfig.forStructure(StructureKind.IGLOO, VERSION);
        JavaRandom scratch = new JavaRandom(0L);
        for (StructureObservation o : obs) {
            StructureData data = new StructureData(o, cfg);
            assertTrue(data.liftingLowBitsMatch(seed & ((1L << 20) - 1), scratch),
                    "true seed low bits must survive igloo filter");
        }

        LiftingSolver.DetailedSolveReport report = LiftingSolver.solveDetailed(
                new LiftingSolver.LiftingSearchRequest(obs, VERSION, seed, new AtomicBoolean(), 1, false, 10));
        assertEquals(20, report.lowBits());
        assertTrue(report.candidates().contains(seed));
    }

    @Test
    void lowStageFilterKeepsKnownSeedAcrossMixedOffsets() {
        long seed = SEED;
        List<StructureObservation> obs = new ArrayList<>();
        obs.addAll(observationsFor(StructureKind.VILLAGE, seed, 2));
        obs.addAll(observationsFor(StructureKind.IGLOO, seed, 2));
        obs.addAll(observationsFor(StructureKind.RUINED_PORTAL, seed, 2));

        int lowBits = 20;
        JavaRandom scratch = new JavaRandom(0L);
        for (StructureObservation o : obs) {
            StructureConfig cfg = StructureConfig.forStructure(o.kind(), VERSION);
            StructureData data = new StructureData(o, cfg);
            assertTrue(data.liftingLowBitsMatch(seed & ((1L << lowBits) - 1), scratch),
                    o.kind() + " should not reject the true seed at low stage");
        }
    }

    @Test
    void versionRulesAcceptNewPatchVersions() {
        assertTrue(StructureConfig.isModernRuleset("1.21.12"));
        assertEquals(24, StructureConfig.forStructure(StructureKind.IGLOO, "1.21.12").offset());
        assertTrue(StructureConfig.isModernRuleset("1.22"));
        assertFalse(StructureConfig.isModernRuleset("1.17.1"));
        assertFalse(StructureConfig.isModernRuleset(""));
        assertThrows(CoreException.class, () -> StructureConfig.forStructure(StructureKind.IGLOO, "1.17.1"));
        assertTrue(StructureConfig.rulesetNote("1.21.12").contains("1.18+"));
        assertEquals("", StructureConfig.rulesetNote("1.21.4"));
    }
}
