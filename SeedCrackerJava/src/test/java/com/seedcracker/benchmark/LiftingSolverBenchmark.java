package com.seedcracker.benchmark;

import com.seedcracker.core.*;
import org.openjdk.jmh.annotations.*;
import org.openjdk.jmh.infra.Blackhole;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 3, time = 1, timeUnit = TimeUnit.SECONDS)
@Measurement(iterations = 5, time = 2, timeUnit = TimeUnit.SECONDS)
@Fork(1)
@Threads(1)
public class LiftingSolverBenchmark {
    private static final String VERSION = "1.21.4";
    private static final long SEED = 114514191980L & ((1L << 48) - 1);

    private StructureData[] data;
    private ConstraintCheck[] checks;
    private long[] seeds;

    @Setup(Level.Trial)
    public void setup() {
        List<StructureData> list = new ArrayList<>();
        list.add(data(StructureKind.VILLAGE, 0, 0));       // offset 26, magic
        list.add(data(StructureKind.SHIPWRECK, 1, 0));     // offset 20, magic
        list.add(data(StructureKind.IGLOO, 2, 0));         // offset 24, magic
        list.add(data(StructureKind.OCEAN_RUIN, 0, 1));    // offset 12, magic
        list.add(data(StructureKind.TRIAL_CHAMBERS, 1, 1));// offset 22, magic
        list.add(data(StructureKind.DESERT_PYRAMID, 2, 1));// offset 24, magic
        data = list.toArray(StructureData[]::new);
        checks = list.stream().map(ConstraintCheck::new).toArray(ConstraintCheck[]::new);
        seeds = new long[8192];
        long x = SEED;
        for (int i = 0; i < seeds.length; i++) {
            x = x * 6364136223846793005L + 1442695040888963407L;
            seeds[i] = x & ((1L << 48) - 1);
        }
    }

    private static StructureData data(StructureKind kind, int regionX, int regionZ) {
        StructureConfig cfg = StructureConfig.forStructure(kind, VERSION);
        JavaRandom random = new JavaRandom(0L);
        random.setRegionSeed(SEED, regionX, regionZ, cfg.salt);
        int chunkX = regionX * cfg.spacing + random.nextInt(cfg.offset());
        int chunkZ = regionZ * cfg.spacing + random.nextInt(cfg.offset());
        return new StructureData(new StructureObservation(kind, chunkX, chunkZ), cfg);
    }

    @Benchmark
    public void constraintOriginalCanStart(Blackhole hole) {
        JavaRandom scratch = new JavaRandom(0L);
        for (long seed : seeds) {
            boolean any = false;
            for (StructureData d : data) any |= d.canStart(seed, scratch);
            hole.consume(any);
        }
    }

    @Benchmark
    public void constraintLocalStateCheck(Blackhole hole) {
        for (long seed : seeds) {
            boolean any = false;
            for (ConstraintCheck c : checks) any |= c.matches(seed);
            hole.consume(any);
        }
    }

    /** 旧签名现在委托 matches(seed)，用于量化包装开销。 */
    @Benchmark
    public void constraintLegacyScratchCheck(Blackhole hole) {
        JavaRandom scratch = new JavaRandom(0L);
        for (long seed : seeds) {
            boolean any = false;
            for (ConstraintCheck c : checks) any |= c.matches(seed, scratch);
            hole.consume(any);
        }
    }
}
