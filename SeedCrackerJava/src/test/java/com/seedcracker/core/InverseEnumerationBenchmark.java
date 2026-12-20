package com.seedcracker.core;

import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Threads;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.Blackhole;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 对比逆向枚举循环与旧的“高位暴力”循环的每工作项成本（各 2^20 个工作项）。
 * 注意：枚举循环每项只做所选约束的 z 检查，暴力循环每项做一次完整 matches，
 * 所以这里比较的是“每工作项”成本（实测两者同量级）；总收益来自工作项数量的下降
 * （5 村庄约 13×、5 冰屋约 3×、5 废弃传送门约 25×，见 WorkPlan）。
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 3, time = 1, timeUnit = TimeUnit.SECONDS)
@Measurement(iterations = 5, time = 2, timeUnit = TimeUnit.SECONDS)
@Fork(1)
@Threads(1)
public class InverseEnumerationBenchmark {
    private static final String VERSION = "1.21.4";
    private static final long SEED = 114514191980L & ((1L << 48) - 1);
    private static final long ITEMS = 1L << 20;

    private LiftingSolver.WorkPlan plan;
    private ConstraintCheck[] checks;
    private long low;
    private long r;
    private long d0;
    private long step;
    private int lowBits;

    @Setup(Level.Trial)
    public void setup() {
        StructureConfig cfg = StructureConfig.forStructure(StructureKind.IGLOO, VERSION);
        List<StructureData> data = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            JavaRandom random = new JavaRandom(0L);
            random.setRegionSeed(SEED, i, i + 7, cfg.salt);
            int cx = i * cfg.spacing + random.nextInt(cfg.offset());
            int cz = (i + 7) * cfg.spacing + random.nextInt(cfg.offset());
            data.add(new StructureData(new StructureObservation(StructureKind.IGLOO, cx, cz), cfg));
        }
        plan = LiftingSolver.plan(data);
        checks = data.stream().map(ConstraintCheck::new).toArray(ConstraintCheck[]::new);
        low = plan.lowCandidates()[0];
        lowBits = plan.lowBits();
        step = plan.step();
        long s1 = SeedInversion.firstState(low, plan.enumerationBase());
        r = s1 & SeedInversion.LOW_STATE_MASK;
        int rho = (int) ((s1 >>> 17) & ((1L << plan.effectiveMaxK()) - 1));
        d0 = plan.acceptedFirst()[rho];
    }

    @Benchmark
    public void inverseEnumerationLoop(Blackhole hole) {
        int enumSlot = plan.enumerationSlot();
        ConstraintCheck enumCheck = checks[enumSlot];
        long found = 0;
        for (long sub = 0; sub < ITEMS; sub++) {
            long d1 = d0 + sub * step;
            long s1 = (d1 << SeedInversion.LOW_STATE_BITS) | r;
            if (enumCheck.matchesSecondCoordinate(s1)) {
                long seed = SeedInversion.seedFromFirstState(s1, plan.enumerationBase());
                boolean ok = true;
                for (int i = 0; i < checks.length; i++) {
                    if (i == enumSlot) continue;
                    if (!checks[i].matches(seed)) { ok = false; break; }
                }
                if (ok) found++;
            }
        }
        hole.consume(found);
    }

    @Benchmark
    public void bruteForceLoop(Blackhole hole) {
        ConstraintCheck first = checks[0];
        long found = 0;
        for (long upper = 0; upper < ITEMS; upper++) {
            long seed = (upper << lowBits) | low;
            if (first.matches(seed)) {
                boolean ok = true;
                for (int i = 1; i < checks.length; i++) {
                    if (!checks[i].matches(seed)) { ok = false; break; }
                }
                if (ok) found++;
            }
        }
        hole.consume(found);
    }
}
