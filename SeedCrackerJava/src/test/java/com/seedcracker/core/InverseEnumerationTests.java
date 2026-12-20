package com.seedcracker.core;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** 覆盖逆向枚举的数学、工作量上界与与独立暴力实现的等价性。 */
class InverseEnumerationTests {
    private static final String VERSION = "1.21.4";
    private static final long SEED = 114514191980L & ((1L << 48) - 1);
    private static final long M48 = (1L << 48) - 1;

    private static List<StructureObservation> observations(StructureKind kind, long seed, int count) {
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

    private static List<StructureData> data(List<StructureObservation> obs) {
        List<StructureData> out = new ArrayList<>();
        for (StructureObservation o : obs) {
            out.add(new StructureData(o, StructureConfig.forStructure(o.kind(), VERSION)));
        }
        return out;
    }

    private static ConstraintCheck[] checks(List<StructureData> data) {
        ConstraintCheck[] out = new ConstraintCheck[data.size()];
        for (int i = 0; i < out.length; i++) out[i] = new ConstraintCheck(data.get(i));
        return out;
    }

    private static boolean allMatch(long seed, ConstraintCheck[] checks) {
        for (ConstraintCheck check : checks) {
            if (!check.matches(seed)) return false;
        }
        return true;
    }

    /** 按 WorkPlan 的槽位规则枚举候选（与 scanRange 相同的生成逻辑，供集合比较）。 */
    private static Set<Long> enumerate(LiftingSolver.WorkPlan plan, ConstraintCheck[] checks) {
        Set<Long> out = new HashSet<>();
        int e = plan.effectiveMaxK();
        long rhoMask = (1L << e) - 1;
        long rejectedStep = 1L << e;
        ConstraintCheck enumCheck = checks[plan.enumerationSlot()];
        for (long low : plan.lowCandidates()) {
            long s1 = SeedInversion.firstState(low, plan.enumerationBase());
            long r = s1 & SeedInversion.LOW_STATE_MASK;
            int rho = (int) ((s1 >>> 17) & rhoMask);
            long d0 = plan.acceptedFirst()[rho];
            long accepted = plan.acceptedCount()[rho];
            for (long sub = 0; sub < accepted; sub++) {
                long d1 = d0 + sub * plan.step();
                long stateAfterX = enumCheck.firstCoordinateState((d1 << 17) | r);
                if (stateAfterX < 0 || !enumCheck.matchesSecondCoordinate(stateAfterX)) continue;
                long seed = SeedInversion.seedFromFirstState((d1 << 17) | r, plan.enumerationBase());
                if (allMatch(seed, checks)) out.add(seed);
            }
            long rejFirst = plan.rejectedFirst()[rho];
            long rejCount = plan.rejectedCount()[rho];
            for (long t = 0; t < rejCount; t++) {
                long d1 = rejFirst + t * rejectedStep;
                long stateAfterX = enumCheck.firstCoordinateState((d1 << 17) | r);
                if (stateAfterX < 0 || !enumCheck.matchesSecondCoordinate(stateAfterX)) continue;
                long seed = SeedInversion.seedFromFirstState((d1 << 17) | r, plan.enumerationBase());
                if (allMatch(seed, checks)) out.add(seed);
            }
        }
        return out;
    }

    /**
     * 独立暴力：按定义枚举第一个约束的接受 draw（value == ox）以及整个拒绝带，
     * 不使用 CRT / 步长 / rho 分桶。
     */
    private static Set<Long> bruteForceByD1(List<StructureData> data, long low) {
        StructureData base = data.get(0);
        int offset = base.config.offset();
        long rejStart = SeedInversion.rejectedStart(offset);
        long s1low = SeedInversion.firstState(low, base.baseRegionSeed);
        long r = s1low & SeedInversion.LOW_STATE_MASK;
        ConstraintCheck[] checks = checks(data);
        Set<Long> out = new HashSet<>();
        for (long d1 = base.offsetX; d1 < rejStart; d1 += offset) {
            long seed = SeedInversion.seedFromFirstState((d1 << 17) | r, base.baseRegionSeed);
            if (allMatch(seed, checks)) out.add(seed);
        }
        for (long d1 = rejStart; d1 < SeedInversion.DRAW_LIMIT; d1++) {
            long seed = SeedInversion.seedFromFirstState((d1 << 17) | r, base.baseRegionSeed);
            if (allMatch(seed, checks)) out.add(seed);
        }
        return out;
    }

    @Test
    void seedFromStateRoundTrips() {
        JavaRandom random = new JavaRandom(12345L);
        for (int i = 0; i < 5000; i++) {
            long seed = random.nextLong() & M48;
            long base = random.nextLong() & M48;
            long s1 = SeedInversion.firstState(seed, base);
            assertEquals(seed, SeedInversion.seedFromFirstState(s1, base));
            JavaRandom check = new JavaRandom(0L);
            check.setSeed(base + seed);
            assertEquals(check.nextSeed(), s1);
        }
    }

    @Test
    void valueAndRejectionMatchJavaRandom() {
        int[] offsets = {12, 16, 20, 22, 24, 25, 26, 32};
        JavaRandom random = new JavaRandom(987654321L);
        for (int offset : offsets) {
            for (int i = 0; i < 400; i++) {
                long seed = random.nextLong() & M48;
                long base = random.nextLong() & M48;
                JavaRandom jr = new JavaRandom(0L);
                jr.setSeed(base + seed);
                int x = jr.nextInt(offset);
                long afterX = jr.internalSeed();
                int z = jr.nextInt(offset);
                long s1 = SeedInversion.firstState(seed, base);
                long stateAfterX = SeedInversion.firstCoordinateState(s1, offset, x);
                assertEquals(afterX, stateAfterX, "offset " + offset);
                assertTrue(SeedInversion.matchesSecondCoordinate(stateAfterX, offset, z));
                assertEquals(-1L, SeedInversion.firstCoordinateState(s1, offset, (x + 1) % offset));
            }
        }
    }

    @Test
    void constraintCheckSimulationAgreesWithSeedInversion() {
        JavaRandom random = new JavaRandom(777L);
        int[] offsets = {12, 16, 20, 22, 24, 25, 26, 32};
        for (int offset : offsets) {
            StructureConfig cfg = new StructureConfig(offset + 8, 8, 123);
            StructureData data = new StructureData(new StructureObservation(StructureKind.IGLOO, 3, 5), cfg);
            ConstraintCheck check = new ConstraintCheck(data);
            assertEquals(offset, check.offset());
            for (int i = 0; i < 2000; i++) {
                long s1 = random.nextLong() & M48;
                long expectedState = SeedInversion.firstCoordinateState(s1, offset, check.offsetX());
                long actualState = check.firstCoordinateState(s1);
                assertEquals(expectedState, actualState, "offset " + offset);
                if (expectedState >= 0) {
                    assertEquals(SeedInversion.matchesSecondCoordinate(expectedState, offset, check.offsetZ()),
                            check.matchesSecondCoordinate(expectedState), "offset " + offset);
                }
            }
        }
    }

    @Test
    void valueAndRejectionMatchOverflowSemantics() {
        int[] offsets = {12, 16, 20, 22, 24, 25, 26, 32};
        JavaRandom random = new JavaRandom(555L);
        for (int offset : offsets) {
            for (int i = 0; i < 5000; i++) {
                long draw = random.nextLong() & 0x7FFF_FFFFL;
                int bits = (int) draw;
                boolean powerOfTwo = (offset & (offset - 1)) == 0;
                int value = powerOfTwo ? (int) ((offset * draw) >> 31) : bits % offset;
                boolean javaRejected = !powerOfTwo && bits - value + (offset - 1) < 0;
                assertEquals(javaRejected, SeedInversion.rejected(draw, offset),
                        "offset " + offset + " draw " + draw);
                assertEquals(value, SeedInversion.value(draw, offset),
                        "offset " + offset + " draw " + draw);
            }
        }
    }

    @Test
    void rejectedDrawSetIsExactForOffset25() {
        int offset = 25;
        long rejStart = SeedInversion.rejectedStart(offset);
        assertEquals((1L << 31) - ((1L << 31) % offset), rejStart);
        assertEquals((1L << 31) - 23L, rejStart, "offset 25 的拒绝带为 23 个 draw");
        assertFalse(SeedInversion.rejected(rejStart - 1, offset));
        assertTrue(SeedInversion.rejected(rejStart, offset));
        assertTrue(SeedInversion.rejected((1L << 31) - 1, offset));
        for (long draw = rejStart - 4; draw < (1L << 31); draw++) {
            int bits = (int) draw;
            int value = bits % offset;
            assertEquals(bits - value + (offset - 1) < 0, SeedInversion.rejected(draw, offset));
        }
    }

    @Test
    void acceptedResidueCoversAllAcceptedDraws() {
        int[] offsets = {12, 16, 20, 22, 24, 25, 26, 32};
        for (int offset : offsets) {
            int ox = (offset * 3) / 4;
            for (int e = 0; e <= 5; e++) {
                long mod = 1L << e;
                long mask = mod - 1;
                long step = SeedInversion.acceptedStep(offset, e);
                int p = 31 - Integer.numberOfLeadingZeros(offset);
                long limit = SeedInversion.isPowerOfTwo(offset)
                        ? (long) (ox + 1) << (31 - p)
                        : SeedInversion.rejectedStart(offset);
                for (int rho = 0; rho < mod; rho++) {
                    long first = SeedInversion.acceptedResidue(offset, ox, e, rho);
                    boolean compatible;
                    if (SeedInversion.isPowerOfTwo(offset)) {
                        compatible = true;
                    } else {
                        int gBits = Math.min(Integer.numberOfTrailingZeros(offset), e);
                        compatible = ((ox - rho) & ((1L << gBits) - 1)) == 0;
                    }
                    assertEquals(compatible, first >= 0, "offset " + offset + " e " + e + " rho " + rho);
                    if (first < 0) continue;
                    assertEquals(ox, SeedInversion.value(first, offset));
                    assertEquals(rho, (int) (first & mask));
                    if (SeedInversion.isPowerOfTwo(offset)) {
                        assertTrue(first < limit, "2 的幂 offset 的首项应落在区间内");
                    } else {
                        assertTrue(first < step, "first 应在 [0, step) 内");
                    }
                    long window = 3 * step + 8;
                    for (long d = 0; d < window; d++) {
                        boolean expected = d < limit && SeedInversion.value(d, offset) == ox
                                && (d & mask) == rho && !SeedInversion.rejected(d, offset);
                        boolean actual = d >= first && (d - first) % step == 0 && d < limit;
                        assertEquals(expected, actual,
                                "offset " + offset + " e " + e + " rho " + rho + " d " + d);
                    }
                }
            }
        }
    }

    @Test
    void powerOfTwoIntervalUsesLong() {
        for (int offset : new int[]{16, 32}) {
            int p = 31 - Integer.numberOfLeadingZeros(offset);
            for (int ox = 0; ox < offset; ox++) {
                long lo = (long) ox << (31 - p);
                long hi = (long) (ox + 1) << (31 - p);
                assertTrue(lo >= 0 && hi <= (1L << 31) && lo < hi);
                assertEquals(ox, SeedInversion.value(lo, offset));
                assertEquals(ox, SeedInversion.value(hi - 1, offset));
                if (lo > 0) assertNotEquals(ox, SeedInversion.value(lo - 1, offset));
                if (hi < (1L << 31)) assertNotEquals(ox, SeedInversion.value(hi, offset));
                long first = SeedInversion.acceptedResidue(offset, ox, 5, 0);
                assertEquals(lo, first);
            }
        }
    }

    @Test
    void clampedMaxKAbove5UsesEffectiveMaxKAndLcmStep() {
        StructureConfig cfg = new StructureConfig(200, 8, 12345); // offset 192 = 2^6 * 3
        assertEquals(192, cfg.offset());
        assertEquals(6, StructureConfig.lowStageFactorBits(cfg.offset()));
        List<StructureData> data = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            JavaRandom random = new JavaRandom(0L);
            random.setRegionSeed(SEED, i, i + 7, cfg.salt);
            int cx = i * cfg.spacing + random.nextInt(cfg.offset());
            int cz = (i + 7) * cfg.spacing + random.nextInt(cfg.offset());
            data.add(new StructureData(new StructureObservation(StructureKind.VILLAGE, cx, cz), cfg));
        }
        LiftingSolver.WorkPlan plan = LiftingSolver.plan(data);
        assertEquals(22, plan.lowBits());
        assertEquals(5, plan.effectiveMaxK());
        assertEquals(192, plan.step(), "k > effectiveMaxK 时 step = offset");
        assertEquals(1, plan.lowCandidates().length);
        assertTrue((plan.lowCandidates()[0] & ((1L << 22) - 1)) == (SEED & ((1L << 22) - 1)),
                "真实种子的低 22 位必须通过低位过滤");
        ConstraintCheck[] checks = checks(data);
        Set<Long> found = enumerate(plan, checks);
        assertTrue(found.contains(SEED), "真实种子必须被枚举到");
        for (long seed : found) assertTrue(allMatch(seed, checks), "枚举出的种子必须满足全部约束");
        for (StructureData d : data) assertTrue(d.liftingLowBitsMatch(SEED & ((1L << 22) - 1), new JavaRandom(0L), 5));
    }

    @Test
    void mUpperBoundAndSkipCounting() {
        List<StructureData> data = data(observations(StructureKind.IGLOO, SEED, 5));
        LiftingSolver.WorkPlan plan = LiftingSolver.plan(data);
        assertEquals(plan.acceptedBound() + plan.rejectedBound(), plan.workPerLowCandidate());
        assertEquals(plan.lowCandidates().length * plan.workPerLowCandidate(), plan.totalWork());
        long maxAccepted = 0;
        long maxRejected = 0;
        for (long value : plan.acceptedCount()) maxAccepted = Math.max(maxAccepted, value);
        for (long value : plan.rejectedCount()) maxRejected = Math.max(maxRejected, value);
        assertTrue(plan.acceptedBound() >= maxAccepted, "acceptedBound 必须是各 rho 的上界");
        assertTrue(plan.rejectedBound() >= maxRejected, "rejectedBound 必须是各 rho 的上界");

        LiftingSolver.DetailedSolveReport report = LiftingSolver.solveDetailed(
                new LiftingSolver.LiftingSearchRequest(observations(StructureKind.IGLOO, SEED, 5), VERSION, null,
                        new AtomicBoolean(), 2, false, 100_000));
        assertEquals(plan.totalWork(), report.totalHighCandidates());
        assertTrue(report.highCandidatesScanned() <= report.totalHighCandidates());
        assertEquals(plan.enumerationSlot(), report.enumerationSlot());
        assertEquals(StructureKind.IGLOO, report.enumerationKind());
        assertEquals(plan.workPerLowCandidate(), report.workPerLowCandidate());
    }

    @Test
    void planWorkForVillageFixtureDrops13x() {
        List<StructureData> data = data(observations(StructureKind.VILLAGE, SEED, 5));
        LiftingSolver.WorkPlan plan = LiftingSolver.plan(data);
        assertEquals(18, plan.lowBits());
        assertEquals(1, plan.effectiveMaxK());
        assertEquals(26, plan.step());
        // 旧算法的工作量 = lowCandidates × 2^(48-lowBits)；5 村庄实测 lowCandidates = 363，
        // 所以 oldWork = 363 × 2^30 = 389,768,282,112（不是按期望 256 个低位候选算的 2^38）。
        // 断言用相对口径：新工作量至少是旧工作量的 1/12。
        long oldWork = plan.lowCandidates().length * (1L << (48 - plan.lowBits()));
        assertTrue(plan.totalWork() * 12 <= oldWork,
                "5 村庄的工作量应至少下降 12 倍，新 " + plan.totalWork() + " 旧 " + oldWork);
        assertTrue(plan.workPerLowCandidate() <= (1L << 31) / 12);
    }

    @Test
    void planWorkForIglooFixtureDrops3x() {
        List<StructureData> data = data(observations(StructureKind.IGLOO, SEED, 5));
        LiftingSolver.WorkPlan plan = LiftingSolver.plan(data);
        assertEquals(20, plan.lowBits());
        assertEquals(3, plan.effectiveMaxK());
        assertEquals(24, plan.step());
        long oldWork = plan.lowCandidates().length * (1L << (48 - plan.lowBits()));
        assertTrue(plan.totalWork() * 2 <= oldWork,
                "5 冰屋的工作量应至少下降 2 倍，新 " + plan.totalWork() + " 旧 " + oldWork);
    }

    @Test
    void inverseEnumerationMatchesBruteForceOnIglooFixture() {
        List<StructureObservation> obs = observations(StructureKind.IGLOO, SEED, 5);
        List<StructureData> data = data(obs);
        LiftingSolver.WorkPlan plan = LiftingSolver.plan(data);
        assertTrue(plan.lowCandidates().length <= 4);
        Set<Long> expected = new HashSet<>();
        for (long low : plan.lowCandidates()) expected.addAll(bruteForceByD1(data, low));
        LiftingSolver.DetailedSolveReport report = LiftingSolver.solveDetailed(
                new LiftingSolver.LiftingSearchRequest(obs, VERSION, null, new AtomicBoolean(), 2, false, 100_000));
        assertEquals(expected, new HashSet<>(report.candidates()), "完整候选集合必须与独立暴力一致");
        assertEquals(report.candidates().size(), new HashSet<>(report.candidates()).size(), "不允许重复候选");
        assertTrue(report.candidates().contains(SEED));
    }

    @Test
    void inverseEnumerationMatchesBruteForceOnMixedFixture() {
        List<StructureObservation> obs = new ArrayList<>();
        obs.addAll(observations(StructureKind.IGLOO, SEED, 2));
        obs.addAll(observations(StructureKind.SHIPWRECK, SEED, 2));
        obs.addAll(observations(StructureKind.DESERT_PYRAMID, SEED, 2));
        List<StructureData> data = data(obs);
        LiftingSolver.WorkPlan plan = LiftingSolver.plan(data);
        assertEquals(StructureKind.SHIPWRECK, plan.enumerationKind(), "应按最小 M 选中沉船约束");
        assertTrue(plan.lowCandidates().length <= 4);
        Set<Long> expected = new HashSet<>();
        for (long low : plan.lowCandidates()) expected.addAll(bruteForceByD1(data, low));
        LiftingSolver.DetailedSolveReport report = LiftingSolver.solveDetailed(
                new LiftingSolver.LiftingSearchRequest(obs, VERSION, null, new AtomicBoolean(), 2, false, 100_000));
        assertEquals(expected, new HashSet<>(report.candidates()));
        assertTrue(report.candidates().contains(SEED));
    }

    @Test
    void enumerationTieBreakPrefersLargerOffsetAndIsStable() {
        List<StructureObservation> obs = new ArrayList<>();
        obs.addAll(observations(StructureKind.IGLOO, SEED, 5));       // offset 24, k=3
        obs.addAll(observations(StructureKind.OCEAN_RUIN, SEED, 5));  // offset 12, k=2
        List<StructureData> data = data(obs);
        assertEquals(LiftingSolver.workPerLowCandidate(data.get(0), 3),
                LiftingSolver.workPerLowCandidate(data.get(5), 3),
                "offset 24 与 12 在 e=3 下 M 必须相等（step 都是 24）");
        LiftingSolver.WorkPlan first = LiftingSolver.plan(data);
        LiftingSolver.WorkPlan second = LiftingSolver.plan(data);
        assertEquals(StructureKind.IGLOO, first.enumerationKind(), "M 并列时应取 offset 较大的约束");
        assertEquals(first.enumerationSlot(), second.enumerationSlot(), "并列规则必须确定");
        assertEquals(first.step(), second.step());
        assertEquals(StructureKind.IGLOO, data.get(first.enumerationSlot()).kind);
        // 选槽位只依赖 M 与 offset，与约束顺序无关：打乱输入顺序后仍选冰屋。
        List<StructureData> reversed = new ArrayList<>(data);
        java.util.Collections.reverse(reversed);
        assertEquals(StructureKind.IGLOO, LiftingSolver.plan(reversed).enumerationKind());
    }

    @Test
    void inverseEnumerationHandlesMultipleLowCandidates() {
        // offset = 131088 = 16 * 8193（k=4，非 2 幂），2^31 mod offset = 32，M = 16384。
        // 官方 offset 都 <= 32（M 约 9e7），这里用自定义配置把 M 压到 1.6e4 才能快速跑完整扫描。
        StructureConfig cfg = new StructureConfig(131096, 8, 12345);
        assertEquals(131088, cfg.offset());
        assertEquals(4, StructureConfig.lowStageFactorBits(cfg.offset()));
        List<StructureData> data = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            JavaRandom random = new JavaRandom(0L);
            random.setRegionSeed(SEED, i, i + 7, cfg.salt);
            int cx = i * cfg.spacing + random.nextInt(cfg.offset());
            int cz = (i + 7) * cfg.spacing + random.nextInt(cfg.offset());
            data.add(new StructureData(new StructureObservation(StructureKind.VILLAGE, cx, cz), cfg));
        }
        ConstraintCheck[] checks = checks(data);
        LiftingSolver.WorkPlan plan = LiftingSolver.plan(data);
        assertEquals(21, plan.lowBits());
        assertEquals(4, plan.effectiveMaxK());
        assertEquals(131088, plan.step());
        int lowCount = plan.lowCandidates().length;
        assertTrue(lowCount >= 2 && lowCount <= 256,
                "低位候选数应在期望值 32 附近，实际 " + lowCount);
        assertEquals(plan.acceptedBound() + plan.rejectedBound(), plan.workPerLowCandidate());
        assertEquals((long) lowCount * plan.workPerLowCandidate(), plan.totalWork());
        assertTrue(plan.workPerLowCandidate() <= 20_000,
                "M 应约为 16384，实际 " + plan.workPerLowCandidate());

        Set<Long> expected = new HashSet<>();
        for (long low : plan.lowCandidates()) expected.addAll(bruteForceByD1(data, low));
        assertEquals(expected, enumerate(plan, checks), "参考枚举必须与独立暴力一致");
        List<Long> scanned = scanAll(plan, checks);
        assertEquals(expected, new HashSet<>(scanned), "scanRange 的块解码/回绕必须与独立暴力一致");
        assertEquals(scanned.size(), new HashSet<>(scanned).size(), "不允许重复候选");
        assertTrue(scanned.contains(SEED), "真实种子必须被找到");
    }

    /** 直接驱动 solveDetailed 用的同一扫描循环（区间 [0, totalWork)）。 */
    private static List<Long> scanAll(LiftingSolver.WorkPlan plan, ConstraintCheck[] checks) {
        List<Long> out = new ArrayList<>();
        LiftingSolver.scanRange(0, plan.totalWork(), plan, checks, null, false, 1_000_000L,
                new AtomicBoolean(), new AtomicBoolean(), new AtomicBoolean(), new AtomicBoolean(),
                new AtomicLong(), new AtomicLong(), new AtomicLong(), new AtomicLongArray(checks.length),
                out, new AtomicReference<>(), new AtomicLong(), new SearchListener() {}, null, 0);
        return out;
    }

    @Test
    void stateAfterXIsTheStateThatProducedTheDraw() {
        int[] offsets = {12, 16, 20, 24, 25, 26, 32};
        JavaRandom random = new JavaRandom(2024L);
        for (int offset : offsets) {
            for (int i = 0; i < 200; i++) {
                long seed = random.nextLong() & M48;
                long base = random.nextLong() & M48;
                JavaRandom jr = new JavaRandom(0L);
                jr.setSeed(base + seed);
                int x = jr.nextInt(offset);
                long afterX = jr.internalSeed();
                int z = jr.nextInt(offset);
                long s1 = SeedInversion.firstState(seed, base);
                long stateAfterX = SeedInversion.firstCoordinateState(s1, offset, x);
                assertEquals(afterX, stateAfterX, "offset " + offset);
                assertTrue(SeedInversion.matchesSecondCoordinate(stateAfterX, offset, z));
                // 状态约定：z 是 afterX 之后的下一次抽取；matchesSecondCoordinate 内部先步进一次。
                JavaRandom probe = new JavaRandom(0L);
                probe.setSeedInternal(afterX);
                assertEquals(z, probe.nextInt(offset), "z 必须从 afterX 的下一次抽取开始");
            }
        }
    }

    @Test
    void matchesOverloadsAgreeAndScratchNotRequired() {
        List<StructureData> data = data(observations(StructureKind.VILLAGE, SEED, 3));
        JavaRandom random = new JavaRandom(42L);
        for (StructureData d : data) {
            ConstraintCheck check = new ConstraintCheck(d);
            for (int i = 0; i < 2000; i++) {
                long seed = random.nextLong() & M48;
                boolean local = check.matches(seed);
                assertEquals(local, check.matches(seed, new JavaRandom(0L)));
                assertEquals(d.canStart(seed), local);
            }
        }
    }
}
