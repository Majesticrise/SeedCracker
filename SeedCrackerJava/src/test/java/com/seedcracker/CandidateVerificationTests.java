package com.seedcracker;

import com.seedcracker.core.*;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** M2.5：增量候选验证的阶段计数、兼容性与过滤正确性。 */
class CandidateVerificationTests {
    private static final String VERSION = "1.21.4";
    private static final long WORLD = 765906787396911863L;
    private static final long STRUCTURE = WORLD & HashedSeeds.MASK48;
    private static final long HASHED = HashedSeeds.toHash(WORLD);

    /** 用真实结构种子生成若干合法观测（与 lifting fixture 同手法）。 */
    private static List<StructureObservation> observations(StructureKind kind, int count) {
        StructureConfig cfg = StructureConfig.forStructure(kind, VERSION);
        List<StructureObservation> out = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            JavaRandom random = new JavaRandom(0L);
            random.setRegionSeed(STRUCTURE, i, i + 7, cfg.salt);
            out.add(new StructureObservation(kind,
                    i * cfg.spacing + random.nextInt(cfg.offset()),
                    (i + 7) * cfg.spacing + random.nextInt(cfg.offset())));
        }
        return out;
    }

    @Test
    void finalWorldSeedSetMatchesLegacy() {
        List<Long> structures = List.of(STRUCTURE, 0L);
        List<CrackPipeline.WorldSeedResult> legacy = CrackPipeline.recoverWorldSeeds(structures, HASHED);
        List<CrackPipeline.WorldSeedResult> viaPipeline = CrackPipeline.verifyCandidates(
                structures, List.of(), HASHED, VERSION, false).results();
        assertEquals(new HashSet<>(legacy), new HashSet<>(viaPipeline),
                "无观测上下文时新旧方法的世界种子集合必须一致");
        assertTrue(viaPipeline.stream().anyMatch(r -> r.worldSeed() == WORLD));
    }

    @Test
    void twoCandidatesOnlyOnePassesWithStageCounts() {
        List<StructureObservation> obs = observations(StructureKind.IGLOO, 4);
        // 真结构种子 + 一个随机假种子（48 位），只有真的能通过结构回放。
        long fake = STRUCTURE ^ 0x5A5A5A5A5AL;
        CandidateVerification.VerificationReport report = CrackPipeline.verifyCandidates(
                List.of(STRUCTURE, fake), obs, HASHED, VERSION, false);

        assertEquals(2, report.inputStructureSeeds());
        assertEquals(1, report.structureReplaySurvivors(),
                "结构回放后应只剩真实结构种子");
        assertEquals(1, report.structureReplayRejected());
        assertEquals(1, report.hashSurvivors());
        assertEquals(1, report.fullReplaySurvivors());
        assertEquals(obs.size(), report.observationsUsed());
        assertFalse(report.hashSkipped());
        assertTrue(report.results().stream().anyMatch(r -> r.worldSeed() == WORLD),
                "真实世界种子必须在最终结果中");
        assertTrue(report.results().stream().noneMatch(r -> r.structureSeed() == (fake & HashedSeeds.MASK48)),
                "假种子不得出现在结果中");
    }

    @Test
    void noHashedSeedSkipsHashStage() {
        List<StructureObservation> obs = observations(StructureKind.IGLOO, 3);
        CandidateVerification.VerificationReport report = CrackPipeline.verifyCandidates(
                List.of(STRUCTURE), obs, null, VERSION, false);
        assertTrue(report.hashSkipped());
        assertEquals(1, report.structureReplaySurvivors());
        assertEquals(1, report.hashSurvivors(), "跳过 hash 时结构种子原样透传");
        assertEquals(1, report.results().size());
        assertEquals(STRUCTURE, report.results().get(0).worldSeed());
    }

    @Test
    void emptyCandidatesAndDedup() {
        CandidateVerification.VerificationReport empty = CrackPipeline.verifyCandidates(
                List.of(), List.of(), HASHED, VERSION, false);
        assertEquals(0, empty.inputStructureSeeds());
        assertTrue(empty.results().isEmpty());

        // 重复结构种子应去重（输入计数为 1）。
        CandidateVerification.VerificationReport dedup = CrackPipeline.verifyCandidates(
                List.of(STRUCTURE, STRUCTURE, STRUCTURE), List.of(), HASHED, VERSION, false);
        assertEquals(1, dedup.inputStructureSeeds());
    }

    @Test
    void singleObservationStillWorks() {
        List<StructureObservation> obs = observations(StructureKind.IGLOO, 1);
        CandidateVerification.VerificationReport report = CrackPipeline.verifyCandidates(
                List.of(STRUCTURE), obs, HASHED, VERSION, false);
        assertEquals(1, report.observationsUsed());
        assertEquals(1, report.fullReplaySurvivors());
        assertTrue(report.results().stream().anyMatch(r -> r.worldSeed() == WORLD));
    }
}
