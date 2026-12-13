package com.seedcracker.core;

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
    private static final long WANTED_DECLARED_BITS = 40L;
    private static final int MAX_RESULTS = 1000;
    private static final int PROGRESS_INTERVAL = 1 << 20;
    private static final int MAX_THREADS = 32;
    private static final int PROFILE_SAMPLE_COUNT = 1 << 12;
    private static final int PROFILE_SAMPLE_REDUCED = 1 << 10;
    private static final int PROFILE_SAMPLE_LIMIT = 1 << 16;
    private static final long PROGRESS_THROTTLE_NANOS = 100_000_000L;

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
            boolean includeEstimated
    ) {
        public LiftingSearchRequest(List<StructureObservation> observations, String version,
                                    Long expectedStructureSeed, AtomicBoolean cancelToken,
                                    int threads, boolean stopAfterFirst, long maxResults) {
            this(observations, version, expectedStructureSeed, cancelToken, new AtomicLong(),
                    threads, stopAfterFirst, maxResults, false);
        }

        public LiftingSearchRequest(List<StructureObservation> observations, String version,
                                    Long expectedStructureSeed, AtomicBoolean cancelToken,
                                    AtomicLong progressCounter, int threads, boolean stopAfterFirst,
                                    long maxResults) {
            this(observations, version, expectedStructureSeed, cancelToken, progressCounter,
                    threads, stopAfterFirst, maxResults, false);
        }

        public LiftingSearchRequest(List<StructureObservation> observations, String version,
                                    Long expectedStructureSeed, AtomicBoolean cancelToken,
                                    int threads, boolean stopAfterFirst, long maxResults,
                                    boolean includeEstimated) {
            this(observations, version, expectedStructureSeed, cancelToken, new AtomicLong(),
                    threads, stopAfterFirst, maxResults, includeEstimated);
        }

        public static LiftingSearchRequest of(List<StructureObservation> observations, String version) {
            return new LiftingSearchRequest(observations, version, null, new AtomicBoolean(), new AtomicLong(), 0, false, MAX_RESULTS, false);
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
            int excludedEstimated
    ) {
        public long elapsedMillis() { return elapsedNanos / 1_000_000L; }

        public long lowStageMillis() { return lowStageNanos / 1_000_000L; }

        public long highStageMillis() { return highStageNanos / 1_000_000L; }

        /** 高位阶段吞吐（候选/秒）。 */
        public double throughputPerSecond() {
            if (highStageNanos <= 0L) return 0.0;
            return highCandidatesScanned / (highStageNanos / 1_000_000_000.0);
        }

        /** 本次搜索需要扫描的高位候选总数（低位候选数 × 本次 upperCount）。 */
        public long totalHighCandidates() {
            long upperCount = 1L << (48 - lowBits);
            return upperCount * Math.max(1, lowCandidates);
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
        return Math.log((double) offset * offset) / Math.log(2.0);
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

    /** Low-stage width: 17 + max lifting factor bits, clamped to [18, 22]. */
    private static int lowBitsFor(List<StructureData> effective) {
        int maxK = 1; // at least 2^18 so the low stage is never empty
        for (StructureData data : effective) {
            maxK = Math.max(maxK, StructureConfig.lowStageFactorBits(data.config.offset()));
        }
        return Math.min(22, BASE_LOW_BITS + maxK);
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
        List<StructureData> effectiveAll = all.stream()
                .filter(data -> data.kind != StructureKind.PILLAGER_OUTPOST)
                .toList();
        if (effectiveAll.isEmpty()) {
            CoreException error = new CoreException(
                    "没有可用于过滤的结构约束：当前观测只有掠夺者前哨站这类无效约束，请补充其它结构观测");
            listener.onFailure(error);
            throw error;
        }
        // effective is already the lifting admission gate: all bit components are non-negative
        // and effective excludes only non-gating observations, so effective >= 40 implies
        // declared >= 40. declared is still shown separately for diagnostics.
        if (effectiveBits < WANTED_DECLARED_BITS) {
            CoreException error = CoreException.notEnoughDeclaredOrEffectiveBits(declared, effectiveBits,
                    WANTED_DECLARED_BITS);
            listener.onFailure(error);
            throw error;
        }
        int lowBits = lowBitsFor(effectiveAll);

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
                    isCancelled(requestToken, sessionToken), matches, elapsed, 0L, List.of(), excludedEstimated);
            listener.onFinish(SolveReport.from(report));
            return report;
        }

        int lowCount = 1 << lowBits;
        long lowMask = lowCount - 1L;
        long[] lowCandidatesBuffer = new long[Math.min(lowCount, 1 << 16)];
        int lowCandidateCount = 0;
        JavaRandom lowScratch = new JavaRandom(0L);
        // Check the strongest low-stage constraints first; this only changes evaluation order.
        List<StructureData> lowOrder = new ArrayList<>(effectiveAll);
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
                if (!data.liftingLowBitsMatch(lowerBits, lowScratch)) { ok = false; break; }
            }
            if (ok) {
                if (lowCandidateCount == lowCandidatesBuffer.length) {
                    lowCandidatesBuffer = Arrays.copyOf(lowCandidatesBuffer, lowCandidatesBuffer.length * 2);
                }
                lowCandidatesBuffer[lowCandidateCount++] = lowerBits;
            }
        }
        long[] lowCandidates = Arrays.copyOf(lowCandidatesBuffer, lowCandidateCount);
        long lowStageNanos = System.nanoTime() - started;

        // Constraint profiles: selectivity and per-check cost are measured on a fixed sample of
        // the real candidate space, then constraints are ordered by selectivity / cost.
        List<ConstraintProfile> profiles = profileConstraints(
                effectiveAll, lowCandidates, request.version(), requestToken, sessionToken, lowBits);
        ConstraintCheck[] constraints = new ConstraintCheck[profiles.size()];
        for (int slot = 0; slot < profiles.size(); slot++) {
            constraints[slot] = new ConstraintCheck(profiles.get(slot).data());
        }

        AtomicBoolean stop = new AtomicBoolean(false);
        AtomicBoolean cancelled = new AtomicBoolean(isCancelled(requestToken, sessionToken));
        AtomicLong highScanned = new AtomicLong();
        AtomicLong checks = new AtomicLong();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicLong resultCount = new AtomicLong();
        // Primitive counters indexed by constraint position: the hot path must not do
        // HashMap lookups or boxing for ~600M rejections.
        AtomicLongArray rejectedBySlot = new AtomicLongArray(constraints.length);
        List<List<Long>> stripeResults = new ArrayList<>();
        boolean serialSearch = threads == 1;
        int stripes = serialSearch ? 1 : threads;
        for (int i = 0; i < stripes; i++) stripeResults.add(new ArrayList<>());
        long upperCount = 1L << (48 - lowBits);
        long progressTotal = upperCount * Math.max(1, lowCandidates.length);

        long highStart = System.nanoTime();
        ExecutorService executor = null;
        if (!cancelled.get() && lowCandidates.length > 0) {
            executor = serialSearch ? null : Executors.newFixedThreadPool(threads);
            try {
                List<Future<?>> futures = new ArrayList<>();
                for (int stripe = 0; stripe < stripes; stripe++) {
                    int stripeIndex = stripe;
                    Callable<Void> task = () -> {
                        scanStripe(
                                stripeIndex, stripes, lowBits, lowCandidates, constraints,
                                request.expectedStructureSeed(), request.stopAfterFirst(), effectiveMaxResults,
                                requestToken, sessionToken, stop, cancelled, highScanned, checks,
                                progressCounter, progressTotal, rejectedBySlot,
                                stripeResults.get(stripeIndex), failure, resultCount, listener);
                        return null;
                    };
                    if (executor == null) {
                        scanStripe(
                                stripeIndex, stripes, lowBits, lowCandidates, constraints,
                                request.expectedStructureSeed(), request.stopAfterFirst(), effectiveMaxResults,
                                requestToken, sessionToken, stop, cancelled, highScanned, checks,
                                progressCounter, progressTotal, rejectedBySlot,
                                stripeResults.get(stripeIndex), failure, resultCount, listener);
                    } else futures.add(executor.submit(task));
                }
                if (executor != null) {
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
            throw new IllegalStateException("lifting 并行搜索失败：" + cause.getMessage(), cause);
        }

        List<Long> result = new ArrayList<>();
        for (List<Long> stripe : stripeResults) {
            result.addAll(stripe);
            if (result.size() >= (int) Math.min(effectiveMaxResults, Integer.MAX_VALUE)) break;
        }
        if (result.size() > effectiveMaxResults) {
            result = new ArrayList<>(result.subList(0, (int) effectiveMaxResults));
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
                lowStageNanos, highStageNanos, List.copyOf(profiles), excludedEstimated);
        listener.onFinish(SolveReport.from(report));
        return report;
    }

    private static void scanStripe(int stripe, int threads, int lowBits,
                                   long[] lowCandidates,
                                   ConstraintCheck[] constraints,
                                   Long expectedSeed,
                                   boolean stopAfterFirst,
                                   long maxResults,
                                   AtomicBoolean requestToken,
                                   AtomicBoolean sessionToken,
                                   AtomicBoolean stop,
                                   AtomicBoolean cancelled,
                                   AtomicLong highScanned,
                                   AtomicLong checks,
                                   AtomicLong progressCounter,
                                   long progressTotal,
                                   AtomicLongArray rejectedBySlot,
                                   List<Long> output,
                                   AtomicReference<Throwable> failure,
                                   AtomicLong resultCount,
                                   SearchListener listener) {
        JavaRandom scratch = new JavaRandom(0L);
        long upperCount = 1L << (48 - lowBits);
        long stride = upperCount / threads;
        long upperStart = stripe * stride;
        long upperEnd = stripe == threads - 1 ? upperCount : upperStart + stride;
        long seedBase = (upperStart << lowBits);
        long localHigh = 0;
        long localChecks = 0;
        long lastProgressNanos = System.nanoTime();
        int n = constraints.length;
        long[] localRejected = new long[n];
        try {
            for (long lower : lowCandidates) {
                if (stop.get() || isCancelled(requestToken, sessionToken)) return;
                long seed = seedBase | lower;
                long upperDelta = 1L << lowBits;
                int checkMask = (1 << 16) - 1;
                for (long upper = upperStart; upper < upperEnd; upper++) {
                    // Flush thread-local counters at checkpoints instead of per candidate:
                    // per-candidate atomics dominated the cost of a large scan.
                    if ((upper & (PROGRESS_INTERVAL - 1)) == 0) {
                        flushCounters(localHigh, localChecks, localRejected,
                                highScanned, checks, progressCounter, rejectedBySlot);
                        localHigh = 0;
                        localChecks = 0;
                        if (isCancelled(requestToken, sessionToken) || stop.get()) return;
                        long now = System.nanoTime();
                        if (now - lastProgressNanos >= PROGRESS_THROTTLE_NANOS) {
                            lastProgressNanos = now;
                            listener.onProgress(progressCounter.get(), progressTotal);
                        }
                    } else if ((upper & checkMask) == 0 && (stop.get() || isCancelled(requestToken, sessionToken))) {
                        return;
                    }
                    localHigh++;
                    boolean ok = true;
                    for (int slot = 0; slot < n; slot++) {
                        localChecks++;
                        if (!constraints[slot].matches(seed, scratch)) {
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
                        // In verification mode only the expected seed stops the search; a
                        // different valid candidate in another stripe must not hide it.
                        if (matchedExpected
                                || (expectedSeed == null && stopAfterFirst)
                                || count >= maxResults) {
                            stop.set(true);
                            return;
                        }
                    }
                    seed += upperDelta;
                }
            }
        } catch (Throwable t) {
            failure.compareAndSet(null, t);
            cancelled.set(true);
            stop.set(true);
        } finally {
            flushCounters(localHigh, localChecks, localRejected,
                    highScanned, checks, progressCounter, rejectedBySlot);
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
                JavaRandom scratch = new JavaRandom(0L);
                long rejects = 0;
                long measured = 0;
                long started = System.nanoTime();
                for (int i = 0; i < samples; i++) {
                    long low = lowCandidates[i % lowCandidates.length];
                    long seed = (sampleUpper(i, 48 - lowBits) << lowBits) | low;
                    measured++;
                    if (!data.canStart(seed, scratch)) rejects++;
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
