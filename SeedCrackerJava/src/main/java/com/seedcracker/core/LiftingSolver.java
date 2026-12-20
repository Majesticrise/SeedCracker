package com.seedcracker.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.concurrent.atomic.AtomicReference;

public final class LiftingSolver {
    private static final int BASE_LOW_BITS = 17;
    private static final double WANTED_EFFECTIVE_BITS = 40.0;
    private static final double LOG2 = Math.log(2.0);
    private static final int MAX_RESULTS = 1000;
    private static final int MAX_THREADS = 32;
    private static final int PROFILE_SAMPLE_COUNT = 1 << 12;
    private static final int PROFILE_SAMPLE_REDUCED = 1 << 10;
    private static final int PROFILE_SAMPLE_LIMIT = 1 << 16;
    private static final long PROGRESS_THROTTLE_NANOS = 100_000_000L;
    private static final long CHECKPOINT_SAVE_INTERVAL_NANOS = 5_000_000_000L;
    private static final long WORK_STEAL_CHUNK = 1L << 16;

    private LiftingSolver() {}

    public record SolveReport(
            List<Long> candidates,
            int lowCandidates,
            double declaredBits,
            double effectiveBits,
            double lowStageBits,
            long elapsedNanos
    ) {
        public long elapsedMillis() { return elapsedNanos / 1_000_000L; }

        public static SolveReport from(DetailedSolveReport detailed) {
            return new SolveReport(detailed.candidates(), detailed.lowCandidates(),
                    detailed.declaredBits(), detailed.effectiveBits(), detailed.lowStageBits(), detailed.elapsedNanos());
        }
    }

    public record LiftingSearchRequest(
            List<StructureObservation> observations,
            String version,
            Long expectedStructureSeed,
            AtomicBoolean cancelToken,
            AtomicLong progressCounter,
            int threads,
            boolean stopAfterFirst,
            long maxResults,
            boolean includeEstimated,
            Path checkpointFile,
            boolean workSteal
    ) {
        public LiftingSearchRequest(List<StructureObservation> observations, String version,
                                    Long expectedStructureSeed, AtomicBoolean cancelToken,
                                    int threads, boolean stopAfterFirst, long maxResults) {
            this(observations, version, expectedStructureSeed, cancelToken, new AtomicLong(),
                    threads, stopAfterFirst, maxResults, false, null, true);
        }

        public LiftingSearchRequest(List<StructureObservation> observations, String version,
                                    Long expectedStructureSeed, AtomicBoolean cancelToken,
                                    AtomicLong progressCounter, int threads, boolean stopAfterFirst,
                                    long maxResults) {
            this(observations, version, expectedStructureSeed, cancelToken, progressCounter,
                    threads, stopAfterFirst, maxResults, false, null, true);
        }

        public LiftingSearchRequest(List<StructureObservation> observations, String version,
                                    Long expectedStructureSeed, AtomicBoolean cancelToken,
                                    int threads, boolean stopAfterFirst, long maxResults,
                                    boolean includeEstimated) {
            this(observations, version, expectedStructureSeed, cancelToken, new AtomicLong(),
                    threads, stopAfterFirst, maxResults, includeEstimated, null, true);
        }

        /** 传 checkpoint 时自动使用 FIXED 分片（动态领取无法安全保存完成区间）。 */
        public LiftingSearchRequest(List<StructureObservation> observations, String version,
                                    Long expectedStructureSeed, AtomicBoolean cancelToken,
                                    AtomicLong progressCounter, int threads, boolean stopAfterFirst,
                                    long maxResults, boolean includeEstimated, Path checkpointFile) {
            this(observations, version, expectedStructureSeed, cancelToken, progressCounter,
                    threads, stopAfterFirst, maxResults, includeEstimated, checkpointFile,
                    checkpointFile == null);
        }


        public static LiftingSearchRequest of(List<StructureObservation> observations, String version) {
            return new LiftingSearchRequest(observations, version, null, new AtomicBoolean(), new AtomicLong(),
                    0, false, MAX_RESULTS, false, null, true);
        }
    }

    public record DetailedSolveReport(
            List<Long> candidates,
            int lowCandidates,
            double declaredBits,
            double effectiveBits,
            double lowStageBits,
            int lowBits,
            long elapsedNanos,
            long highCandidatesScanned,
            long constraintChecks,
            /** Per-kind eliminations during high-seed verification only. Pillager Outpost is
             * declared-only, never participates in validation, and is therefore absent. */
            Map<StructureKind, Long> rejectedByKind,
            int threads,
            boolean cancelled,
            boolean stoppedEarly,
            long lowStageNanos,
            long highStageNanos,
            List<ConstraintProfile> profiles,
            int excludedEstimated,
            /** 本次搜索的工作项总数：低位候选数 × 每低位候选工作项数。 */
            long totalWork,
            /** 被选作逆向枚举基准的约束在 profiles 里的槽位；验证快路径为 -1。 */
            int enumerationSlot,
            /** 每个低位候选分配的固定工作项数（接受分支 + 拒绝分支的上界）。 */
            long workPerLowCandidate,
            /** 被选作逆向枚举基准的结构类型；验证快路径为 null。 */
            StructureKind enumerationKind
    ) {
        public long elapsedMillis() { return elapsedNanos / 1_000_000L; }

        public long lowStageMillis() { return lowStageNanos / 1_000_000L; }

        public long highStageMillis() { return highStageNanos / 1_000_000L; }

        /** 高位阶段吞吐（候选/秒）。 */
        public double throughputPerSecond() {
            if (highStageNanos <= 0L) return 0.0;
            return highCandidatesScanned / (highStageNanos / 1_000_000_000.0);
        }

        /** 本次搜索需要扫描的工作项总数（低位候选数 × 每低位候选工作项数）。 */
        public long totalHighCandidates() {
            return totalWork;
        }

        /** 按当前吞吐估算剩余时间；无法估算时返回 -1。 */
        public long estimatedRemainingMillis() {
            double throughput = throughputPerSecond();
            if (throughput <= 0.0) return -1L;
            long remaining = totalHighCandidates() - highCandidatesScanned;
            if (remaining <= 0L) return 0L;
            return (long) (remaining / throughput * 1000.0);
        }

        /** 因坐标被判定为代理估算而默认排除的观测条数。 */
        public int excludedEstimated() { return excludedEstimated; }
    }

    public static double declaredBits(StructureKind kind, String version) {
        int offset = StructureConfig.forStructure(kind, version).offset();
        return 2.0 * Math.log(offset) / LOG2;
    }

    public static Map<StructureKind, Double> declaredBitsByKind(List<StructureObservation> observations, String version) {
        Map<StructureKind, Double> bits = new LinkedHashMap<>();
        if (observations == null) return bits;
        for (StructureObservation obs : observations) {
            if (obs == null || obs.kind() == null) continue;
            bits.merge(obs.kind(), declaredBits(obs.kind(), version), Double::sum);
        }
        return bits;
    }

    /** Pillager Outpost contributes via OldStructure inheritance. */
    public static double declaredLiftingBits(List<StructureObservation> observations, String version) {
        double bits = 0.0;
        if (observations == null) return bits;
        for (StructureObservation obs : observations) {
            if (obs != null && obs.kind() != null) bits += declaredBits(obs.kind(), version);
        }
        return bits;
    }

    /** Pillager Outpost is excluded from TimeMachine validation caches. */
    public static double effectiveLiftingConstraintBits(List<StructureObservation> observations, String version) {
        double bits = 0.0;
        if (observations == null) return bits;
        for (StructureObservation obs : observations) {
            if (obs == null || obs.kind() == null || obs.kind() == StructureKind.PILLAGER_OUTPOST) continue;
            bits += declaredBits(obs.kind(), version);
        }
        return bits;
    }

    /** Bits that can constrain the adaptive low-stage filter: 2 per trailing factor of 2 in non-power-of-two offsets. */
    public static double lowStageLiftingBits(List<StructureObservation> observations, String version) {
        double bits = 0.0;
        if (observations == null) return bits;
        for (StructureObservation obs : observations) {
            if (obs == null || obs.kind() == null || obs.kind() == StructureKind.PILLAGER_OUTPOST) continue;
            StructureConfig config = StructureConfig.forStructure(obs.kind(), version);
            bits += 2.0 * StructureConfig.lowStageFactorBits(config.offset());
        }
        return bits;
    }

    /** Remove exact duplicate constraints; duplicate checks cannot narrow the solution set. */
    private static List<StructureData> dedupeConstraints(List<StructureData> data) {
        Map<String, StructureData> unique = new LinkedHashMap<>();
        for (StructureData item : data) {
            String key = item.kind + ":" + item.baseRegionSeed + ":"
                    + item.config.offset() + ":" + item.offsetX + ":" + item.offsetZ;
            unique.putIfAbsent(key, item);
        }
        return List.copyOf(unique.values());
    }

    /** Low-stage factor bits are zero for odd and power-of-two offsets: those constraints are neutral. */
    private static List<StructureData> activeLowStageConstraints(List<StructureData> data) {
        List<StructureData> active = new ArrayList<>();
        for (StructureData item : data) {
            if (StructureConfig.lowStageFactorBits(item.config.offset()) > 0) active.add(item);
        }
        return active;
    }

    /**
     * Adaptive lifting low-bit filter. Only non-power-of-two offsets with a trailing factor 2^k
     * can constrain low seed bits; odd and power-of-two offsets stay neutral. Bits are clamped to
     * [17, 22]; k=0 contributes no low-stage acceleration. {@code effectiveMaxK = lowBits - 17}
     * is the number of high bits of the first draw that the low candidate really determines.
     */
    private static int lowBitsFor(List<StructureData> effective) {
        int maxK = 0;
        for (StructureData data : effective) {
            maxK = Math.max(maxK, StructureConfig.lowStageFactorBits(data.config.offset()));
        }
        return Math.min(22, BASE_LOW_BITS + maxK);
    }

    /** 按低位过滤收集候选低位；{@code maxBits} 钳制每条约束实际检查的位数。 */
    private static long[] collectLowCandidates(List<StructureData> effective, int lowBits, int maxBits,
                                               AtomicBoolean requestToken, AtomicBoolean sessionToken) {
        int lowCount = 1 << lowBits;
        long lowMask = lowCount - 1L;
        long[] lowCandidatesBuffer = new long[Math.min(lowCount, 1 << 16)];
        int lowCandidateCount = 0;
        JavaRandom lowScratch = new JavaRandom(0L);
        // Check the strongest low-stage constraints first; this only changes evaluation order.
        List<StructureData> lowOrder = activeLowStageConstraints(effective);
        lowOrder.sort((a, b) -> {
            int byFactor = Integer.compare(StructureConfig.lowStageFactorBits(b.config.offset()),
                    StructureConfig.lowStageFactorBits(a.config.offset()));
            if (byFactor != 0) return byFactor;
            return Integer.compare(a.config.offset(), b.config.offset());
        });
        for (int lower = 0; lower < lowCount; lower++) {
            if (isCancelled(requestToken, sessionToken)) break;
            long lowerBits = lower & lowMask;
            boolean ok = true;
            for (StructureData data : lowOrder) {
                if (!data.liftingLowBitsMatch(lowerBits, lowScratch, maxBits)) { ok = false; break; }
            }
            if (ok) {
                if (lowCandidateCount == lowCandidatesBuffer.length) {
                    lowCandidatesBuffer = Arrays.copyOf(lowCandidatesBuffer, lowCandidatesBuffer.length * 2);
                }
                lowCandidatesBuffer[lowCandidateCount++] = lowerBits;
            }
        }
        return Arrays.copyOf(lowCandidatesBuffer, lowCandidateCount);
    }

    /**
     * 逆向枚举的工作规划：给定低位候选，枚举所选约束的第一次 next(31) 抽取值 d1，
     * 而不是枚举种子的高位。
     *
     * <p>对所选约束（offset = o，目标 x = ox，k = v2(o)，e = effectiveMaxK）：
     * <ul>
     *   <li>接受分支：d1 ≡ ox (mod o) 且 d1 ≡ rho (mod 2^e)，步长 {@code step = lcm(o, 2^e)}，
     *       兼容条件 {@code rho ≡ ox (mod 2^min(k, e))}。</li>
     *   <li>拒绝分支（非 2 幂）：d1 ∈ [2^31 - (2^31 mod o), 2^31) 且 d1 ≡ rho (mod 2^e)。</li>
     *   <li>2 的幂：d1 ∈ [lo, hi) 且 d1 ≡ rho (mod 2^e)，无拒绝分支。</li>
     * </ul>
     * 每个低位候选分配固定上界 {@code M = acceptedBound + rejectedBound} 个工作项，
     * 越界的 sub 直接跳过但计入进度。
     */
    record WorkPlan(
            int lowBits,
            int effectiveMaxK,
            long[] lowCandidates,
            long workPerLowCandidate,
            long totalWork,
            int enumerationSlot,
            StructureKind enumerationKind,
            long enumerationBase,
            long step,
            long acceptedBound,
            long rejectedBound,
            long[] acceptedFirst,
            long[] acceptedCount,
            long[] rejectedFirst,
            long[] rejectedCount,
            int[] otherSlots
    ) {}

    /** 测试/诊断用：按约束原顺序直接构造工作规划（不做 profile 排序）。 */
    static WorkPlan plan(List<StructureData> effective) {
        int lowBits = lowBitsFor(effective);
        int effectiveMaxK = lowBits - BASE_LOW_BITS;
        long[] lowCandidates = collectLowCandidates(effective, lowBits, effectiveMaxK,
                new AtomicBoolean(), new AtomicBoolean());
        StructureData[] ordered = effective.toArray(StructureData[]::new);
        ConstraintCheck[] constraints = new ConstraintCheck[ordered.length];
        for (int i = 0; i < ordered.length; i++) constraints[i] = new ConstraintCheck(ordered[i]);
        return buildWorkPlan(ordered, constraints, lowBits, effectiveMaxK, lowCandidates);
    }

    /** 每个低位候选的固定工作项上界（接受分支 + 拒绝分支）。 */
    static long workPerLowCandidate(StructureData data, int effectiveMaxK) {
        int offset = data.config.offset();
        if (offset <= 0) return Long.MAX_VALUE;
        long mod = 1L << effectiveMaxK;
        if (SeedInversion.isPowerOfTwo(offset)) {
            int p = 31 - Integer.numberOfLeadingZeros(offset);
            long lo = (long) data.offsetX << (31 - p);
            long hi = (long) (data.offsetX + 1) << (31 - p);
            return ceilDiv(hi - lo, mod);
        }
        long rej = SeedInversion.DRAW_LIMIT % offset;
        long step = SeedInversion.acceptedStep(offset, effectiveMaxK);
        return ceilDiv(SeedInversion.DRAW_LIMIT - rej, step) + ceilDiv(rej, mod);
    }

    private static long ceilDiv(long a, long b) {
        return (a + b - 1L) / b;
    }

    private static WorkPlan buildWorkPlan(StructureData[] ordered, ConstraintCheck[] constraints,
                                          int lowBits, int effectiveMaxK, long[] lowCandidates) {
        int bestSlot = 0;
        long bestWork = Long.MAX_VALUE;
        int bestOffset = Integer.MIN_VALUE;
        for (int i = 0; i < ordered.length; i++) {
            long work = workPerLowCandidate(ordered[i], effectiveMaxK);
            if (work < bestWork || (work == bestWork && ordered[i].config.offset() > bestOffset)) {
                bestWork = work;
                bestOffset = ordered[i].config.offset();
                bestSlot = i;
            }
        }
        StructureData chosen = ordered[bestSlot];
        int offset = chosen.config.offset();
        int ox = chosen.offsetX;
        boolean powerOfTwo = SeedInversion.isPowerOfTwo(offset);
        int rhoCount = 1 << effectiveMaxK;
        long mod = 1L << effectiveMaxK;
        long step = SeedInversion.acceptedStep(offset, effectiveMaxK);
        long lo;
        long hi;
        long acceptedLimit;
        long rejectedBound;
        long rejectedStart;
        if (powerOfTwo) {
            int p = 31 - Integer.numberOfLeadingZeros(offset);
            lo = (long) ox << (31 - p);
            hi = (long) (ox + 1) << (31 - p);
            acceptedLimit = hi;
            rejectedBound = 0L;
            rejectedStart = SeedInversion.DRAW_LIMIT;
        } else {
            rejectedStart = SeedInversion.rejectedStart(offset);
            acceptedLimit = rejectedStart;
            rejectedBound = ceilDiv(SeedInversion.DRAW_LIMIT - rejectedStart, mod);
            lo = 0L;
            hi = 0L;
        }
        long acceptedBound = powerOfTwo ? ceilDiv(hi - lo, mod) : ceilDiv(acceptedLimit, step);
        long[] acceptedFirst = new long[rhoCount];
        long[] acceptedCount = new long[rhoCount];
        long[] rejectedFirst = new long[rhoCount];
        long[] rejectedCount = new long[rhoCount];
        for (int rho = 0; rho < rhoCount; rho++) {
            long first = SeedInversion.acceptedResidue(offset, ox, effectiveMaxK, rho);
            acceptedFirst[rho] = first;
            if (first >= 0 && first < acceptedLimit) {
                acceptedCount[rho] = (acceptedLimit - 1 - first) / step + 1;
            }
            if (powerOfTwo) {
                rejectedFirst[rho] = -1L;
            } else {
                long rejFirst = rejectedStart + ((rho - rejectedStart) & (mod - 1));
                if (rejFirst < SeedInversion.DRAW_LIMIT) {
                    rejectedFirst[rho] = rejFirst;
                    rejectedCount[rho] = (SeedInversion.DRAW_LIMIT - 1 - rejFirst) / mod + 1;
                } else {
                    rejectedFirst[rho] = -1L;
                }
            }
        }
        int[] otherSlots = new int[constraints.length - 1];
        int cursor = 0;
        for (int slot = 0; slot < constraints.length; slot++) {
            if (slot != bestSlot) otherSlots[cursor++] = slot;
        }
        long workPerLow = acceptedBound + rejectedBound;
        long totalWork = lowCandidates.length * workPerLow;
        return new WorkPlan(lowBits, effectiveMaxK, lowCandidates, workPerLow, totalWork, bestSlot,
                chosen.kind, chosen.baseRegionSeed, step, acceptedBound, rejectedBound, acceptedFirst,
                acceptedCount, rejectedFirst, rejectedCount, otherSlots);
    }

    /** 每个低位候选的预计算状态：r、rho、接受/拒绝分支的首项与计数。 */
    private static void prepareLow(long lowerBits, WorkPlan plan, int rhoMask, long[] out) {
        long s1 = SeedInversion.firstState(lowerBits, plan.enumerationBase());
        out[0] = s1 & SeedInversion.LOW_STATE_MASK;
        int rho = (int) ((s1 >>> 17) & rhoMask);
        out[1] = rho;
        out[2] = plan.acceptedFirst()[rho];
        out[3] = plan.acceptedCount()[rho];
        out[4] = plan.rejectedFirst()[rho];
        out[5] = plan.rejectedCount()[rho];
    }

    public static List<Long> solve(List<StructureObservation> observations, String version) {
        return solveWithReport(observations, version).candidates();
    }

    public static SolveReport solveWithReport(List<StructureObservation> observations, String version) {
        return SolveReport.from(solveDetailed(LiftingSearchRequest.of(observations, version)));
    }

    public static DetailedSolveReport solveDetailed(LiftingSearchRequest request) {
        return solveDetailed(request, SearchSession.none());
    }

    public static DetailedSolveReport solveDetailed(LiftingSearchRequest request, SearchSession session) {
        long started = System.nanoTime();
        if (request == null) throw new IllegalArgumentException("搜索请求不能为空");
        SearchSession activeSession = session == null ? SearchSession.none() : session;
        SearchListener listener = activeSession.listener();
        if (request.checkpointFile() != null && request.workSteal()) {
            CoreException error = new CoreException("断点续搜与工作窃取模式互斥：启用断点时必须使用 FIXED 分片");
            listener.onFailure(error);
            throw error;
        }

        List<StructureObservation> candidates = request.observations() == null ? List.of()
                : request.observations().stream().filter(obs -> obs != null && obs.kind() != null).toList();
        long excludedCount = request.includeEstimated() ? 0L : candidates.stream()
                .filter(obs -> obs.origin() == StructureObservation.Origin.PROXY_ESTIMATE).count();
        List<StructureObservation> filtered = request.includeEstimated() ? candidates : candidates.stream()
                .filter(obs -> obs.origin() != StructureObservation.Origin.PROXY_ESTIMATE).toList();
        int excludedEstimated = (int) Math.min(Integer.MAX_VALUE, excludedCount);
        double declared = declaredLiftingBits(filtered, request.version());
        double effectiveBits = effectiveLiftingConstraintBits(filtered, request.version());
        double lowStageBits = lowStageLiftingBits(filtered, request.version());
        List<StructureData> all = filtered.stream()
                .map(obs -> new StructureData(obs, StructureConfig.forStructure(obs.kind(), request.version())))
                .toList();
        List<StructureData> effectiveAll = dedupeConstraints(all.stream()
                .filter(data -> data.kind != StructureKind.PILLAGER_OUTPOST)
                .toList());
        if (effectiveAll.isEmpty()) {
            CoreException error = new CoreException(
                    "没有可用于过滤的结构约束：当前观测只有掠夺者前哨站这类无效约束，请补充其它结构观测");
            listener.onFailure(error);
            throw error;
        }
        // effective is already the lifting admission gate: all bit components are non-negative
        // and effective excludes only non-gating observations, so effective >= 40 implies
        // declared >= 40. declared is still shown separately for diagnostics.
        if (effectiveBits < WANTED_EFFECTIVE_BITS) {
            CoreException error = CoreException.notEnoughDeclaredOrEffectiveBits(declared, effectiveBits,
                    WANTED_EFFECTIVE_BITS);
            listener.onFailure(error);
            throw error;
        }
        int lowBits = lowBitsFor(effectiveAll);
        int effectiveMaxK = lowBits - BASE_LOW_BITS;

        AtomicBoolean requestToken = request.cancelToken() == null ? new AtomicBoolean() : request.cancelToken();
        AtomicBoolean sessionToken = activeSession.cancelToken();
        AtomicLong progressCounter = request.progressCounter() == null
                ? activeSession.progressCounter() : request.progressCounter();
        if (request.progressCounter() == null) activeSession.resetProgress();
        int threads = normalizeThreads(request.threads());
        long maxResults = request.maxResults() <= 0 ? MAX_RESULTS : request.maxResults();
        // stopAfterFirst 在并行下是"尽快停止"：多个 stripe 可能同时命中。这里把上限压到 1，
        // 保证调用方拿到的仍然是"第一个候选"，而不是随 stripe 竞态变化的 2~N 个。
        long effectiveMaxResults = (request.stopAfterFirst() && request.expectedStructureSeed() == null)
                ? 1L : maxResults;

        // Verification fast path: when the caller already knows the structure seed it wants
        if (request.expectedStructureSeed() != null) {
            long candidate = request.expectedStructureSeed() & HashedSeeds.MASK48;
            JavaRandom scratch = new JavaRandom(0L);
            long checks = 0;
            Map<StructureKind, Long> rejected = new LinkedHashMap<>();
            for (StructureData data : effectiveAll) rejected.put(data.kind, 0L);
            boolean matches = !isCancelled(requestToken, sessionToken);
            if (matches) {
                for (StructureData data : effectiveAll) {
                    checks++;
                    if (!data.canStart(candidate, scratch)) {
                        rejected.merge(data.kind, 1L, Long::sum);
                        matches = false;
                        break;
                    }
                }
            }
            List<Long> result = matches ? List.of(candidate) : List.of();
            long elapsed = System.nanoTime() - started;
            DetailedSolveReport report = new DetailedSolveReport(result, matches ? 1 : 0, declared,
                    effectiveBits, lowStageBits, lowBits, elapsed,
                    matches ? 1 : 0, checks, Map.copyOf(rejected), 1,
                    isCancelled(requestToken, sessionToken), matches, elapsed, 0L, List.of(), excludedEstimated,
                    1L, -1, 0L, null);
            listener.onFinish(SolveReport.from(report));
            return report;
        }

        long[] lowCandidates = collectLowCandidates(effectiveAll, lowBits, effectiveMaxK,
                requestToken, sessionToken);
        long lowStageNanos = System.nanoTime() - started;

        // Constraint profiles: selectivity and per-check cost are measured on a fixed sample of
        // the real candidate space, then constraints are ordered by selectivity / cost.
        List<ConstraintProfile> profiles = profileConstraints(
                effectiveAll, lowCandidates, request.version(), requestToken, sessionToken, lowBits);
        ConstraintCheck[] constraints = new ConstraintCheck[profiles.size()];
        StructureData[] ordered = new StructureData[profiles.size()];
        for (int slot = 0; slot < profiles.size(); slot++) {
            ordered[slot] = profiles.get(slot).data();
            constraints[slot] = new ConstraintCheck(ordered[slot]);
        }
        WorkPlan plan = buildWorkPlan(ordered, constraints, lowBits, effectiveMaxK, lowCandidates);

        AtomicBoolean stop = new AtomicBoolean(false);
        AtomicBoolean cancelled = new AtomicBoolean(isCancelled(requestToken, sessionToken));
        AtomicLong highScanned = new AtomicLong();
        AtomicLong checks = new AtomicLong();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicLong resultCount = new AtomicLong();
        Path checkpointFile = request.checkpointFile();
        long totalWork = plan.totalWork();
        String problemDigest = checkpointFile == null ? null : SearchCheckpoint.liftingProblemDigest(
                request.observations(), request.version(), request.includeEstimated());
        List<SearchCheckpoint.Stripe> restoredStripes = null;
        boolean restoring = false;
        if (checkpointFile != null) {
            try {
                restoredStripes = SearchCheckpoint.load(checkpointFile, SearchCheckpoint.KIND_LIFTING, problemDigest)
                        .map(SearchCheckpoint.Snapshot::stripes).orElse(null);
                restoring = restoredStripes != null;
            } catch (Exception e) {
                failure.set(e);
            }
        }
        final boolean resumedFromCheckpoint = restoring;
        AtomicLongArray rejectedBySlot = new AtomicLongArray(constraints.length);
        int stripes = threads;
        boolean workSteal = request.workSteal() && checkpointFile == null;
        // FIXED 模式（含断点续搜）按连续工作区间切分；WORK_STEAL 用全局游标动态领取。
        AtomicLong workCursor = new AtomicLong();
        AtomicLongArray stripeCursors = workSteal ? null : new AtomicLongArray(stripes);
        List<List<Long>> stripeResults = new ArrayList<>();
        List<Long> restoredCandidates = new ArrayList<>();
        for (int i = 0; i < stripes; i++) {
            stripeResults.add(java.util.Collections.synchronizedList(new ArrayList<>()));
        }
        if (restoredStripes != null) {
            if (restoredStripes.size() != stripes) {
                CoreException error = new CoreException("断点分片数与当前线程数不一致（断点="
                        + restoredStripes.size() + "，当前=" + stripes + "），请用相同线程数续搜");
                listener.onFailure(error);
                throw error;
            }
            for (int i = 0; i < stripes; i++) {
                long cursor = Math.max(0L, restoredStripes.get(i).cursor());
                stripeCursors.set(i, cursor);
                restoredCandidates.addAll(restoredStripes.get(i).candidates());
            }
        }
        long highStart = System.nanoTime();
        ExecutorService executor = null;
        if (!cancelled.get() && lowCandidates.length > 0) {
            executor = threads == 1 ? null : Executors.newFixedThreadPool(threads);
            try {
                List<Future<?>> futures = new ArrayList<>();
                for (int stripe = 0; stripe < stripes; stripe++) {
                    final int stripeIndex = stripe;
                    Callable<Void> task = () -> {
                        if (workSteal) {
                            while (!stop.get() && !isCancelled(requestToken, sessionToken)) {
                                long lo = workCursor.getAndAdd(WORK_STEAL_CHUNK);
                                if (lo >= totalWork) break;
                                scanRange(lo, Math.min(totalWork, lo + WORK_STEAL_CHUNK), plan, constraints,
                                        request.expectedStructureSeed(), request.stopAfterFirst(),
                                        effectiveMaxResults, requestToken, sessionToken, stop, cancelled,
                                        highScanned, checks, progressCounter, rejectedBySlot,
                                        stripeResults.get(stripeIndex), failure, resultCount, listener, null,
                                        stripeIndex);
                            }
                        } else {
                            long start = totalWork * stripeIndex / stripes;
                            long end = totalWork * (stripeIndex + 1L) / stripes;
                            if (resumedFromCheckpoint) start = Math.max(start, stripeCursors.get(stripeIndex));
                            stripeCursors.set(stripeIndex, start);
                            scanRange(start, end, plan, constraints, request.expectedStructureSeed(),
                                    request.stopAfterFirst(), effectiveMaxResults, requestToken, sessionToken,
                                    stop, cancelled, highScanned, checks, progressCounter, rejectedBySlot,
                                    stripeResults.get(stripeIndex), failure, resultCount, listener,
                                    stripeCursors, stripeIndex);
                        }
                        return null;
                    };
                    if (executor == null) {
                        try { task.call(); } catch (Exception e) { failure.compareAndSet(null, e); }
                    } else futures.add(executor.submit(task));
                }
                if (checkpointFile != null) {
                    saveCheckpointsPeriodically(checkpointFile, problemDigest, totalWork, stripeCursors,
                            stripeResults, executor, futures, cancelled, failure, listener, workCursor, workSteal);
                } else if (executor != null) {
                    for (Future<?> future : futures) future.get();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                cancelled.set(true);
            } catch (ExecutionException e) {
                cancelled.set(true);
                Throwable cause = e.getCause() == null ? e : e.getCause();
                if (failure.get() == null) failure.set(cause);
            } finally {
                if (executor != null) executor.shutdownNow();
            }
        }
        long highStageNanos = System.nanoTime() - highStart;

        if (failure.get() != null) {
            Throwable cause = failure.get();
            listener.onFailure(cause);
            if (cause instanceof RuntimeException runtime) throw runtime;
            if (cause instanceof IOException io) throw new IllegalStateException("断点读取失败：" + io.getMessage(), io);
            throw new IllegalStateException("lifting 搜索失败：" + cause.getMessage(), cause);
        }

        List<Long> result = new ArrayList<>();
        // 恢复的候选只上屏，不重放 onCandidate 回调。
        result.addAll(restoredCandidates);
        for (List<Long> stripe : stripeResults) {
            result.addAll(stripe);
            if (result.size() >= (int) Math.min(effectiveMaxResults, Integer.MAX_VALUE)) break;
        }
        if (result.size() > effectiveMaxResults) {
            result = new ArrayList<>(result.subList(0, (int) effectiveMaxResults));
        }
        if (isCancelled(requestToken, sessionToken)) cancelled.set(true);
        if (checkpointFile != null && !cancelled.get()) {
            try { java.nio.file.Files.deleteIfExists(checkpointFile); }
            catch (IOException e) { listener.onCheckpointWarning("断点清理失败：" + e.getMessage()); }
        }
        boolean stoppedEarly = stop.get() && !cancelled.get();
        Map<StructureKind, Long> rejected = new LinkedHashMap<>();
        for (int slot = 0; slot < constraints.length; slot++) {
            long count = rejectedBySlot.get(slot);
            if (count != 0) rejected.merge(constraints[slot].kind, count, Long::sum);
        }
        DetailedSolveReport report = new DetailedSolveReport(List.copyOf(result), lowCandidates.length, declared,
                effectiveBits, lowStageBits, lowBits, System.nanoTime() - started,
                highScanned.get(), checks.get(), Map.copyOf(rejected), stripes, cancelled.get(), stoppedEarly,
                lowStageNanos, highStageNanos, List.copyOf(profiles), excludedEstimated,
                totalWork, plan.enumerationSlot(), plan.workPerLowCandidate(), plan.enumerationKind());
        listener.onFinish(SolveReport.from(report));
        return report;
    }

    /**
     * 扫描扁平工作区间 [start, end)。每个块（最多 {@link #WORK_STEAL_CHUNK} 个工作项）开头做一次
     * 64 位除法解出 lowIndex = work / M、sub = work % M，块内只递增 sub（回绕时 lowIndex++ 并重算
     * r/rho/D0），热循环内没有除法或取模。sub 映射到所选约束的接受分支（d1 = D0 + sub*step）或
     * 拒绝分支（d1 ∈ 拒绝带）。
     * FIXED 模式每个 stripe 传自己的区间并用 cursorState 记录下一条已提交的工作，WORK_STEAL 传 null。
     * 包内可见：solveDetailed 之外的测试可以直接驱动同一扫描循环（配合 {@link #plan(List)}）。
     */
    static void scanRange(long start, long end, WorkPlan plan, ConstraintCheck[] constraints,
                          Long expectedSeed, boolean stopAfterFirst, long maxResults,
                          AtomicBoolean requestToken, AtomicBoolean sessionToken,
                          AtomicBoolean stop, AtomicBoolean cancelled, AtomicLong highScanned,
                          AtomicLong checks, AtomicLong progressCounter,
                          AtomicLongArray rejectedBySlot, List<Long> output,
                          AtomicReference<Throwable> failure, AtomicLong resultCount,
                          SearchListener listener, AtomicLongArray cursorState, int stripeIndex) {
        long workPerLow = plan.workPerLowCandidate();
        long totalWork = plan.totalWork();
        long[] lowCandidates = plan.lowCandidates();
        int enumSlot = plan.enumerationSlot();
        ConstraintCheck enumCheck = constraints[enumSlot];
        int[] otherSlots = plan.otherSlots();
        long acceptedBound = plan.acceptedBound();
        long step = plan.step();
        long rejectedStep = 1L << plan.effectiveMaxK();
        int rhoMask = (1 << plan.effectiveMaxK()) - 1;
        int n = constraints.length;
        long localHigh = 0;
        long localChecks = 0;
        long lastProgressNanos = System.nanoTime();
        long[] localRejected = new long[n];
        long[] lowState = new long[6];
        long work = start;
        try {
            while (work < end) {
                long blockEnd = Math.min(end, work + WORK_STEAL_CHUNK);
                long lowIndexLong = work / workPerLow;
                long sub = work - lowIndexLong * workPerLow;
                int lowIndex = (int) lowIndexLong;
                prepareLow(lowCandidates[lowIndex], plan, rhoMask, lowState);
                while (work < blockEnd) {
                    localHigh++;
                    long r = lowState[0];
                    long d1 = -1L;
                    boolean acceptedBranch = sub < acceptedBound;
                    if (acceptedBranch) {
                        long accepted = lowState[3];
                        long d0 = lowState[2];
                        if (sub < accepted && d0 >= 0) d1 = d0 + sub * step;
                    } else {
                        long rejCount = lowState[5];
                        long rejFirst = lowState[4];
                        long rejectedSub = sub - acceptedBound;
                        if (rejectedSub < rejCount && rejFirst >= 0) {
                            d1 = rejFirst + rejectedSub * rejectedStep;
                        }
                    }
                    if (d1 >= 0) {
                        long s1 = (d1 << SeedInversion.LOW_STATE_BITS) | r;
                        // s1 是“产生 d1 的状态”，即 nextInt(offset) 返回 x 之后的 internalSeed()。
                        // 接受分支 d1 已被接受，x 检查无需再做；拒绝分支从 s1 模拟拒绝链得到同一语义的末状态。
                        // matchesSecondCoordinate 会先步进一次再读 z，所以这里两种分支都传“产生 x 的状态”。
                        long stateAfterX = acceptedBranch ? s1 : enumCheck.firstCoordinateState(s1);
                        localChecks++;
                        if (stateAfterX < 0 || !enumCheck.matchesSecondCoordinate(stateAfterX)) {
                            localRejected[enumSlot]++;
                        } else {
                            long seed = SeedInversion.seedFromFirstState(s1, plan.enumerationBase());
                            boolean ok = true;
                            for (int i = 0; i < otherSlots.length; i++) {
                                int slot = otherSlots[i];
                                localChecks++;
                                if (!constraints[slot].matches(seed)) {
                                    localRejected[slot]++;
                                    ok = false;
                                    break;
                                }
                            }
                            if (ok) {
                                long count = resultCount.incrementAndGet();
                                if (count > maxResults) {
                                    stop.set(true);
                                    return;
                                }
                                output.add(seed);
                                if (!listener.onCandidate(seed)) {
                                    stop.set(true);
                                    return;
                                }
                                boolean matchedExpected = expectedSeed != null
                                        && seed == (expectedSeed & HashedSeeds.MASK48);
                                if (matchedExpected || (expectedSeed == null && stopAfterFirst)
                                        || count >= maxResults) {
                                    stop.set(true);
                                    return;
                                }
                            }
                        }
                    }
                    work++;
                    sub++;
                    if (sub == workPerLow) {
                        sub = 0;
                        lowIndex++;
                        if (lowIndex < lowCandidates.length) {
                            prepareLow(lowCandidates[lowIndex], plan, rhoMask, lowState);
                        }
                    }
                }
                flushCounters(localHigh, localChecks, localRejected, highScanned, checks,
                        progressCounter, rejectedBySlot);
                localHigh = 0;
                localChecks = 0;
                if (cursorState != null) cursorState.set(stripeIndex, work);
                if (stop.get() || isCancelled(requestToken, sessionToken)) return;
                long now = System.nanoTime();
                if (now - lastProgressNanos >= PROGRESS_THROTTLE_NANOS) {
                    lastProgressNanos = now;
                    listener.onProgress(progressCounter.get(), totalWork);
                }
            }
        } catch (Throwable t) {
            failure.compareAndSet(null, t);
            cancelled.set(true);
            stop.set(true);
        } finally {
            flushCounters(localHigh, localChecks, localRejected, highScanned, checks, progressCounter, rejectedBySlot);
            if (cursorState != null) {
                long old = cursorState.get(stripeIndex);
                if (work > old) cursorState.set(stripeIndex, work);
            }
        }
    }

    /** 周期性保存断点；主线程每隔 200ms 检查一次，每 ≥5s 写一次快照。 */
    private static void saveCheckpointsPeriodically(Path file, String digest, long totalWork,
                                                    AtomicLongArray cursors, List<List<Long>> results,
                                                    ExecutorService executor, List<Future<?>> futures,
                                                    AtomicBoolean cancelled, AtomicReference<Throwable> failure,
                                                    SearchListener listener, AtomicLong workCursor,
                                                    boolean workSteal) throws InterruptedException, ExecutionException {
        long lastSave = System.nanoTime();
        boolean running = true;
        while (running) {
            running = false;
            for (Future<?> future : futures) if (!future.isDone()) { running = true; break; }
            if (executor == null) running = false;
            long now = System.nanoTime();
            if (running && now - lastSave >= CHECKPOINT_SAVE_INTERVAL_NANOS) {
                lastSave = now;
                List<SearchCheckpoint.Stripe> stripes = new ArrayList<>(cursors.length());
                for (int i = 0; i < cursors.length(); i++) {
                    stripes.add(new SearchCheckpoint.Stripe(cursors.get(i), List.copyOf(results.get(i))));
                }
                try {
                    synchronized (SearchCheckpoint.lockFor(file)) {
                        SearchCheckpoint.save(file, SearchCheckpoint.create(
                                SearchCheckpoint.KIND_LIFTING, digest, totalWork, stripes));
                    }
                } catch (IOException e) {
                    listener.onCheckpointWarning("断点保存失败：" + e.getMessage());
                }
            }
            if (running) Thread.sleep(200);
        }
        for (Future<?> future : futures) future.get();
        // 无条件保存最终快照：正常完成后由 solveDetailed 外层删除；取消/异常时保留用于续搜。
        {
            List<SearchCheckpoint.Stripe> stripes = new ArrayList<>(cursors.length());
            for (int i = 0; i < cursors.length(); i++) {
                stripes.add(new SearchCheckpoint.Stripe(cursors.get(i), List.copyOf(results.get(i))));
            }
            try {
                synchronized (SearchCheckpoint.lockFor(file)) {
                    SearchCheckpoint.save(file, SearchCheckpoint.create(
                            SearchCheckpoint.KIND_LIFTING, digest, totalWork, stripes));
                }
            } catch (IOException e) {
                listener.onCheckpointWarning("断点保存失败：" + e.getMessage());
            }
        }
    }

    private static void flushCounters(long localHigh, long localChecks, long[] localRejected,
                                      AtomicLong highScanned, AtomicLong checks,
                                      AtomicLong progressCounter, AtomicLongArray rejectedBySlot) {
        if (localHigh != 0) {
            highScanned.addAndGet(localHigh);
            progressCounter.addAndGet(localHigh);
        }
        if (localChecks != 0) checks.addAndGet(localChecks);
        for (int slot = 0; slot < localRejected.length; slot++) {
            long value = localRejected[slot];
            if (value != 0) {
                rejectedBySlot.addAndGet(slot, value);
                localRejected[slot] = 0L;
            }
        }
    }

    /** Diagnostic/profile ordering used by the solver; exposed for deterministic-order tests. */
    public static Comparator<ConstraintProfile> profileComparator() {
        return Comparator
                .comparingDouble(ConstraintProfile::selectivity).reversed()
                .thenComparingInt(profile -> -StructureConfig.lowStageFactorBits(profile.data().config.offset()))
                .thenComparingInt(profile -> profile.data().config.offset())
                .thenComparing(ConstraintProfile::reliability)
                .thenComparingInt(ConstraintProfile::slot);
    }

    /**
     * 对每个有效约束在真实候选空间上做固定采样，测出 selectivity 与单次检查成本，
     * 再按 selectivity 降序排序。排序只改变检查顺序，不改变解集合。
     *
     * <p>排序键刻意不含实测耗时：同类检查的耗时差异在计时噪声量级，
     * 把它放进排序键会让 maxResults/stopAfterFirst 下的结果随运行波动。
     * 成本只作为画像字段参与诊断展示（见 {@link ConstraintProfile#priority()}）。
     */
    private static List<ConstraintProfile> profileConstraints(List<StructureData> effective,
                                                              long[] lowCandidates,
                                                              String version,
                                                              AtomicBoolean requestToken,
                                                              AtomicBoolean sessionToken, int lowBits) {
        List<ConstraintProfile> profiles = new ArrayList<>(effective.size());
        if (effective.isEmpty()) return profiles;
        boolean measurable = lowCandidates.length > 0 && !isCancelled(requestToken, sessionToken);
        int samples = lowCandidates.length > PROFILE_SAMPLE_LIMIT
                ? PROFILE_SAMPLE_REDUCED : PROFILE_SAMPLE_COUNT;
        for (int slot = 0; slot < effective.size(); slot++) {
            StructureData data = effective.get(slot);
            double selectivity = 0.0;
            double nanosPerCheck = 1.0;
            if (measurable) {
                ConstraintCheck check = new ConstraintCheck(data);
                long rejects = 0;
                long measured = 0;
                long started = System.nanoTime();
                for (int i = 0; i < samples; i++) {
                    long low = lowCandidates[i % lowCandidates.length];
                    long seed = (sampleUpper(i, 48 - lowBits) << lowBits) | low;
                    measured++;
                    if (!check.matches(seed)) rejects++;
                }
                long elapsed = Math.max(1L, System.nanoTime() - started);
                selectivity = measured == 0 ? 0.0 : (double) rejects / measured;
                nanosPerCheck = (double) elapsed / Math.max(1L, measured);
            }
            profiles.add(new ConstraintProfile(data, data.kind, declaredBits(data.kind, version),
                    selectivity, nanosPerCheck, reliabilityOf(data.kind), slot));
        }
        profiles.sort(profileComparator());
        List<ConstraintProfile> ordered = new ArrayList<>(profiles.size());
        for (int i = 0; i < profiles.size(); i++) ordered.add(profiles.get(i).withSlot(i));
        return ordered;
    }

    /** 确定性采样：把索引散列到高位空间，保证同一输入每次排序结果一致。 */
    private static long sampleUpper(int index, int highBits) {
        return (index * 0x9E3779B97F4A7C15L) >>> (64 - highBits);
    }

    private static ConstraintProfile.Reliability reliabilityOf(StructureKind kind) {
        return switch (kind) {
            case PILLAGER_OUTPOST -> ConstraintProfile.Reliability.LOW;
            case TRAIL_RUINS, TRIAL_CHAMBERS -> ConstraintProfile.Reliability.MEDIUM;
            default -> ConstraintProfile.Reliability.HIGH;
        };
    }

    private static boolean isCancelled(AtomicBoolean requestToken, AtomicBoolean sessionToken) {
        return requestToken.get() || sessionToken.get();
    }

    /** 0 或负数表示 auto：取可用核数并夹到 MAX_THREADS；1 表示串行。 */
    private static int normalizeThreads(int requested) {
        int processors;
        try {
            processors = Runtime.getRuntime().availableProcessors();
        } catch (Throwable t) {
            processors = 1;
        }
        int limit = Math.min(Math.max(1, processors), MAX_THREADS);
        if (requested <= 0) return limit;
        if (requested == 1) return 1;
        return Math.min(requested, limit);
    }
}
