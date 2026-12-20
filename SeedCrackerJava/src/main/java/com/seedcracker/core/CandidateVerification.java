package com.seedcracker.core;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * M2.5 增量候选验证：对求解得到的 48 位结构种子候选逐条回放验证，再与 hashed seed
 * 交叉过滤恢复 64 位世界种子。
 *
 * <p>三阶段：① 按实测选择性降序排列结构约束，用廉价的 {@link StructureData#canStart}
 * 淘汰不成立的结构种子；② 用 {@link HashedSeeds#fromHash} 从存活结构种子恢复世界种子；
 * ③ 对存活世界种子做一次全量回放验证。每阶段输入输出数量写入 {@link VerificationReport}。</p>
 *
 * <p>排序只改变检查顺序，不改变最终解集合；无观测或单条观测都能工作。</p>
 */
public final class CandidateVerification {

    public record VerificationReport(
            List<CrackPipeline.WorldSeedResult> results,
            int inputStructureSeeds,
            int structureReplaySurvivors,
            int hashSurvivors,
            int fullReplaySurvivors,
            int observationsUsed,
            boolean hashSkipped
    ) {
        public int structureReplayRejected() { return inputStructureSeeds - structureReplaySurvivors; }
        public int hashRejected() { return hashSkipped ? 0 : structureReplaySurvivors - hashSurvivors; }
        public int fullReplayRejected() { return Math.max(0, hashSurvivors - fullReplaySurvivors); }

        public String summary() {
            return String.format(Locale.ROOT,
                    "候选验证：输入 %d 个结构种子 → 结构回放存活 %d（淘汰 %d） → %s世界种子 %d（淘汰 %d） → 全量回放存活 %d（淘汰 %d），观测 %d 条",
                    inputStructureSeeds, structureReplaySurvivors, structureReplayRejected(),
                    hashSkipped ? "跳过 hash 阶段，" : "",
                    hashSurvivors, hashRejected(), fullReplaySurvivors, fullReplayRejected(),
                    observationsUsed);
        }
    }

    private final List<Long> structureSeeds;
    private final List<StructureObservation> observations;
    private final Long hashedSeed;
    private final String mcVersion;
    private final boolean includeEstimated;

    public CandidateVerification(List<Long> structureSeeds, List<StructureObservation> observations,
                                 Long hashedSeed, String mcVersion, boolean includeEstimated) {
        this.structureSeeds = structureSeeds == null ? List.of() : List.copyOf(structureSeeds);
        this.observations = observations == null ? List.of() : List.copyOf(observations);
        this.hashedSeed = hashedSeed;
        this.mcVersion = mcVersion;
        this.includeEstimated = includeEstimated;
    }

    /** 无观测的便捷入口：等价于只做 hash 过滤，用于兼容旧调用。 */
    public CandidateVerification(List<Long> structureSeeds, Long hashedSeed) {
        this(structureSeeds, List.of(), hashedSeed, null, false);
    }

    public VerificationReport verify() {
        // 48 位规范化去重，保持首次出现顺序。
        LinkedHashSet<Long> unique = new LinkedHashSet<>();
        for (long seed : structureSeeds) unique.add(seed & HashedSeeds.MASK48);
        List<Long> candidates = new ArrayList<>(unique);
        int input = candidates.size();

        List<StructureData> constraints = buildConstraints();
        List<StructureData> ranked = rankConstraints(candidates, constraints);

        // 阶段 1：结构回放（廉价 canStart，按选择性降序短路）。
        List<Long> afterReplay = new ArrayList<>();
        JavaRandom scratch = new JavaRandom(0L);
        for (long seed : candidates) {
            boolean ok = true;
            for (StructureData data : ranked) {
                if (!data.canStart(seed, scratch)) { ok = false; break; }
            }
            if (ok) afterReplay.add(seed);
        }

        // 阶段 2：hash 过滤；无 hashed seed 时跳过，把结构种子原样透传给回放阶段。
        boolean hashSkipped = hashedSeed == null;
        List<long[]> pairs = new ArrayList<>();
        if (hashSkipped) {
            for (long seed : afterReplay) pairs.add(new long[]{seed, seed});
        } else {
            for (long seed : afterReplay) {
                for (long worldSeed : HashedSeeds.fromHash(seed, hashedSeed)) {
                    pairs.add(new long[]{worldSeed, seed});
                }
            }
        }

        // 阶段 3：对存活世界种子做全量回放（结构种子 = worldSeed & MASK48）。
        List<CrackPipeline.WorldSeedResult> results = new ArrayList<>();
        for (long[] pair : pairs) {
            long worldSeed = pair[0];
            long structureSeed = pair[1];
            boolean ok = true;
            for (StructureData data : ranked) {
                if (!data.canStart(worldSeed & HashedSeeds.MASK48, scratch)) { ok = false; break; }
            }
            if (ok) results.add(new CrackPipeline.WorldSeedResult(worldSeed, structureSeed));
        }

        return new VerificationReport(List.copyOf(results), input, afterReplay.size(),
                pairs.size(), results.size(), constraints.size(), hashSkipped);
    }

    /** 构建回放约束；默认排除代理估算坐标（与 lifting 求解器一致）。 */
    private List<StructureData> buildConstraints() {
        if (observations.isEmpty() || mcVersion == null) return List.of();
        List<StructureData> out = new ArrayList<>();
        for (StructureObservation o : observations) {
            if (o == null || o.kind() == null) continue;
            if (!includeEstimated && o.origin() == StructureObservation.Origin.PROXY_ESTIMATE) continue;
            out.add(new StructureData(o, StructureConfig.forStructure(o.kind(), mcVersion)));
        }
        return out;
    }

    /**
     * 按在候选集上的实测淘汰率降序排列约束（复用 profileComparator 的思路）：
     * 淘汰率高的先检查，靠后的候选更早被短路；平手时沿用 lowStageFactorBits / offset 顺序。
     */
    private List<StructureData> rankConstraints(List<Long> candidates, List<StructureData> constraints) {
        if (constraints.size() <= 1) return constraints;
        List<StructureData> ranked = new ArrayList<>(constraints);
        Map<StructureData, Long> rejects = new IdentityHashMap<>();
        JavaRandom scratch = new JavaRandom(0L);
        int sampleLimit = Math.min(candidates.size(), 256);
        for (StructureData data : ranked) {
            long rejected = 0L;
            for (int i = 0; i < sampleLimit; i++) {
                if (!data.canStart(candidates.get(i), scratch)) rejected++;
            }
            rejects.put(data, rejected);
        }
        ranked.sort((a, b) -> {
            int byReject = Long.compare(rejects.get(b), rejects.get(a));
            if (byReject != 0) return byReject;
            int byFactor = Integer.compare(StructureConfig.lowStageFactorBits(b.config.offset()),
                    StructureConfig.lowStageFactorBits(a.config.offset()));
            if (byFactor != 0) return byFactor;
            return Integer.compare(a.config.offset(), b.config.offset());
        });
        return ranked;
    }
}
