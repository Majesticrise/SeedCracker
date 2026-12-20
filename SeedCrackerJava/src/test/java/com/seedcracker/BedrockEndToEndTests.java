package com.seedcracker;

import com.seedcracker.core.BedrockMath;
import com.seedcracker.core.BedrockSolver;
import com.seedcracker.core.McaBedrockScanner;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Regression over the real 1.21.4 Nether world generated in test-worlds/. */
class BedrockEndToEndTests {
    private static final long WORLD_SEED = 765906787396911863L;
    private static final Path WORLD = Path.of("..", "test-worlds", "worlds", "Seed_765906787396911863");

    private static Path netherDir() {
        Path dim = WORLD.resolve("DIM-1");
        Assumptions.assumeTrue(Files.isDirectory(dim.resolve("region")),
                "真实下界存档不存在，跳过端到端回归");
        return dim;
    }

    @Test
    void realNetherScanProducesMixedSamples() throws Exception {
        McaBedrockScanner.ScanResult scan = McaBedrockScanner.scan(netherDir());
        assertTrue(scan.regionFiles() > 0);
        assertTrue(scan.chunksRead() > 0);
        assertTrue(scan.bedrockFound() > 0);
        assertFalse(scan.blocks().isEmpty());
        assertTrue(scan.blocks().size() <= McaBedrockScanner.MAX_BLOCKS);
        assertTrue(scan.bedrockSamples() > 0, "样本应包含基岩方块");
        assertTrue(scan.otherSamples() > 0, "混合配额应保留非基岩方块");
    }

    @Test
    void flatSearchAcceptsLabeledWorldSeed() throws Exception {
        McaBedrockScanner.ScanResult scan = McaBedrockScanner.scan(netherDir());
        List<Long> found = new ArrayList<>();
        BedrockSolver.searchSeedList(scan.blocks(), List.of(WORLD_SEED),
                BedrockSolver.Generation.NORMAL, found::add);
        assertTrue(found.contains(WORLD_SEED));
    }

    @Test
    void filterTreeRecoversWorldSeedFromRealSamples() throws Exception {
        McaBedrockScanner.ScanResult scan = McaBedrockScanner.scan(netherDir());
        long init = BedrockMath.nextLong(WORLD_SEED);
        long roofState = BedrockMath.roofSeed(init) & 0xFFFF_FFFF_F000L;
        long floorState = BedrockMath.floorSeed(init) & 0xFFFF_FFFF_F000L;
        List<Long> found = new ArrayList<>();
        BedrockSolver.searchSingleState(roofState, scan.blocks(),
                BedrockSolver.Generation.NORMAL, BedrockSolver.OutputMode.WORLD_SEED, found::add);
        BedrockSolver.searchSingleState(floorState, scan.blocks(),
                BedrockSolver.Generation.NORMAL, BedrockSolver.OutputMode.WORLD_SEED, found::add);
        assertTrue(found.contains(WORLD_SEED),
                "真实样本过滤树应命中世界种子，got " + found.stream().limit(20).toList());
    }
}
