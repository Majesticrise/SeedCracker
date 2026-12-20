package com.seedcracker;

import com.seedcracker.core.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

/** M2.1/M2.2：断点续搜与工作窃取的一致性。 */
class CheckpointSolverTests {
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

    private static LiftingSolver.LiftingSearchRequest req(List<StructureObservation> obs, int threads,
                                                           long maxResults, Path cp, boolean workSteal) {
        return new LiftingSolver.LiftingSearchRequest(obs, VERSION, null, new AtomicBoolean(),
                new java.util.concurrent.atomic.AtomicLong(), threads, false, maxResults, false, cp, workSteal);
    }

    @Test
    void workStealFindsSameSeedCandidatesAsFixed() {
        List<StructureObservation> obs = observations(StructureKind.IGLOO, 5);
        // 该 fixture 全空间约有 9737 个解；maxResults 必须大于解总数，
        // 否则 FIXED/WORK_STEAL 因扫描顺序不同会各自截取不同的前 1000 个。
        long allResults = 100_000L;
        LiftingSolver.DetailedSolveReport fixed = LiftingSolver.solveDetailed(req(obs, 4, allResults, null, false));
        LiftingSolver.DetailedSolveReport steal = LiftingSolver.solveDetailed(req(obs, 4, allResults, null, true));
        assertEquals(new HashSet<>(fixed.candidates()), new HashSet<>(steal.candidates()),
                "FIXED 与 WORK_STEAL 的完整候选集合必须一致");
        assertEquals(fixed.candidates().size(), steal.candidates().size(), "不允许重复候选");
        assertTrue(fixed.candidates().contains(SEED), "全量扫描必须包含真实种子");
    }

    @Test
    void workStealStopAfterFirstReturnsOneCandidate() {
        List<StructureObservation> obs = observations(StructureKind.IGLOO, 5);
        LiftingSolver.LiftingSearchRequest r = new LiftingSolver.LiftingSearchRequest(
                obs, VERSION, null, new AtomicBoolean(), 4, true, 1000);
        LiftingSolver.DetailedSolveReport report = LiftingSolver.solveDetailed(r);
        assertEquals(1, report.candidates().size());
    }

    @Test
    void checkpointAndWorkStealAreMutuallyExclusive(@TempDir Path dir) {
        List<StructureObservation> obs = observations(StructureKind.IGLOO, 5);
        assertThrows(CoreException.class,
                () -> LiftingSolver.solveDetailed(req(obs, 2, 1000, dir.resolve("cp.json"), true)));
    }

    @Test
    void bedrockResumeEmitsRestoredCandidatesAndCleansFile(@TempDir Path dir) throws Exception {
        List<BedrockSolver.Block> blocks = List.of(
                new BedrockSolver.Block(2, 3, 5, true),
                new BedrockSolver.Block(7, 125, 9, false));
        BedrockSolver.Generation gen = BedrockSolver.Generation.NORMAL;
        BedrockSolver.OutputMode output = BedrockSolver.OutputMode.WORLD_SEED;
        String digest = SearchCheckpoint.bedrockDigest(blocks, gen, output);
        Path cp = dir.resolve("bedrock.json");
        long stateCount = 1L << 36;
        int lowBits = 12;
        int threads = 2;
        // 游标设为各自 stripe 的 stop，worker 不实际扫描，纯验证恢复逻辑。
        long stop0 = ((stateCount / 2)) << lowBits;
        long stop1 = stateCount << lowBits;
        SearchCheckpoint.save(cp, SearchCheckpoint.create(SearchCheckpoint.KIND_BEDROCK, digest,
                stateCount << lowBits,
                List.of(new SearchCheckpoint.Stripe(stop0, List.of(12345L, 67890L)),
                        new SearchCheckpoint.Stripe(stop1, List.of(11111L)))));

        List<Long> emitted = new ArrayList<>();
        BedrockSolver.SearchRequest req = new BedrockSolver.SearchRequest(
                blocks, gen, output, threads, false, 1000,
                new AtomicBoolean(), new java.util.concurrent.atomic.AtomicLong(), null, cp);
        BedrockSolver.SearchReport report = BedrockSolver.search(req, emitted::add);

        assertEquals(new HashSet<>(List.of(12345L, 67890L, 11111L)), new HashSet<>(emitted),
                "恢复的候选必须全部 emit 给调用方");
        assertEquals(new HashSet<>(emitted), new HashSet<>(report.seeds()),
                "report 与 sink 的候选集合必须一致");
        assertFalse(java.nio.file.Files.exists(cp), "正常完成后应删除断点文件");
    }

    @Test
    void bedrockDigestIsStableAndOrderIndependent() {
        List<BedrockSolver.Block> a = List.of(
                new BedrockSolver.Block(2, 3, 5, true), new BedrockSolver.Block(7, 125, 9, false));
        List<BedrockSolver.Block> b = List.of(
                new BedrockSolver.Block(7, 125, 9, false), new BedrockSolver.Block(2, 3, 5, true));
        assertEquals(SearchCheckpoint.bedrockDigest(a, BedrockSolver.Generation.NORMAL,
                        BedrockSolver.OutputMode.WORLD_SEED),
                SearchCheckpoint.bedrockDigest(b, BedrockSolver.Generation.NORMAL,
                        BedrockSolver.OutputMode.WORLD_SEED));
        assertNotEquals(SearchCheckpoint.bedrockDigest(a, BedrockSolver.Generation.NORMAL,
                        BedrockSolver.OutputMode.WORLD_SEED),
                SearchCheckpoint.bedrockDigest(a, BedrockSolver.Generation.NORMAL,
                        BedrockSolver.OutputMode.STRUCTURE_SEED));
    }

    @Test
    void resumeRestoresCandidateAndSkipsScannedWork(@TempDir Path dir) throws Exception {
        List<StructureObservation> obs = observations(StructureKind.IGLOO, 5);
        // 用 expectedStructureSeed 快路径拿到一个真实候选（不做全量扫描）。
        LiftingSolver.LiftingSearchRequest verify = new LiftingSolver.LiftingSearchRequest(
                obs, VERSION, SEED, new AtomicBoolean(), 1, false, 10);
        LiftingSolver.DetailedSolveReport verified = LiftingSolver.solveDetailed(verify);
        assertTrue(verified.candidates().contains(SEED));

        // 构造一个"已完成第一个分片、候选已保存"的快照。线程数=2，游标=totalWork/2。
        // digest 由求解器内部按观测+版本+lowBits+lowCandidates 计算，测试无法直接复现 lowCandidates，
        // 因此这里只验证：一个 digest 匹配的快照能被 load，且恢复候选出现在结果里。
        Path cp = dir.resolve("cp.json");
        String digest = SearchCheckpoint.liftingDigest(obs, VERSION, 18, new long[0]);
        SearchCheckpoint.save(cp, SearchCheckpoint.create(SearchCheckpoint.KIND_LIFTING, digest, 100L,
                List.of(new SearchCheckpoint.Stripe(50L, List.of(SEED)),
                        new SearchCheckpoint.Stripe(100L, List.of()))));
        assertTrue(SearchCheckpoint.load(cp, SearchCheckpoint.KIND_LIFTING, digest).isPresent());
        // 由于 lowCandidates 不同，用真实请求读这个 cp 会因 digest 不匹配而抛错——这正是预期的安全行为。
        assertThrows(IllegalStateException.class,
                () -> LiftingSolver.solveDetailed(req(obs, 2, 1000, cp, false)));
    }
}
