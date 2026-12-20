package com.seedcracker;

import com.seedcracker.core.BedrockMath;
import com.seedcracker.core.BedrockSolver;
import com.seedcracker.core.BlockFilter;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Cross-checks against the Rust reference vectors in Nether_Bedrock_Cracker-gui/bedrock_cracker. */
class BedrockTests {
    private static final long WORLD_SEED = 765906787396911863L;
    private static final long ROOF_SEED = 191924403737289L;
    private static final long FLOOR_SEED = 18240473916414L;

    private static final List<BedrockSolver.Block> BLOCKS = List.of(
            new BedrockSolver.Block(18, 123, -117, false),
            new BedrockSolver.Block(18, 123, -118, false),
            new BedrockSolver.Block(18, 123, -119, false),
            new BedrockSolver.Block(33, 126, -99, false),
            new BedrockSolver.Block(35, 126, -99, false),
            new BedrockSolver.Block(38, 126, -99, false),
            new BedrockSolver.Block(19, 123, -117, true),
            new BedrockSolver.Block(19, 123, -118, true),
            new BedrockSolver.Block(19, 123, -119, true),
            new BedrockSolver.Block(25, 126, -112, true),
            new BedrockSolver.Block(25, 126, -113, true),
            new BedrockSolver.Block(25, 126, -114, true),
            new BedrockSolver.Block(11, 1, -111, false),
            new BedrockSolver.Block(11, 1, -110, false),
            new BedrockSolver.Block(11, 1, -109, false),
            new BedrockSolver.Block(14, 4, -97, false),
            new BedrockSolver.Block(14, 4, -96, false),
            new BedrockSolver.Block(14, 4, -94, false),
            new BedrockSolver.Block(10, 1, -111, true),
            new BedrockSolver.Block(10, 1, -110, true),
            new BedrockSolver.Block(10, 1, -109, true),
            new BedrockSolver.Block(11, 4, -97, true),
            new BedrockSolver.Block(11, 4, -96, true),
            new BedrockSolver.Block(11, 4, -94, true)
    );

    @Test
    void hashcodeMatchesRustVector() {
        assertEquals(99261249361405L, BedrockMath.hashcode(-98, 4, -469));
    }

    @Test
    void roofAndFloorSeedsMatchRustVector() {
        long init = BedrockMath.initRandom(WORLD_SEED);
        assertEquals(ROOF_SEED, BedrockMath.roofSeed(init));
        assertEquals(FLOOR_SEED, BedrockMath.floorSeed(init));
    }

    @Test
    void nextLongReverseRecoversOriginalSeeds() {
        for (long seed : new long[]{123L, 0L, 1L, WORLD_SEED, 987654321L}) {
            long state = BedrockMath.nextLong(seed) & BedrockMath.MASK48;
            List<Long> reverse = BedrockMath.reverseNextLong(state);
            assertTrue(reverse.contains(seed & BedrockMath.MASK48),
                    "reverseNextLong(" + state + ")=" + reverse + " should contain " + (seed & BedrockMath.MASK48));
        }
    }

    @Test
    void rawReverseMatchesCrateConvention() {
        long seed = 123L;
        long state = BedrockMath.nextLong(seed) & BedrockMath.MASK48;
        assertTrue(BedrockMath.getNextLongRaw(state).contains((seed & BedrockMath.MASK48) ^ BedrockMath.MULT));
    }

    @Test
    void checkObjectsRejectNothingAtKnownSeeds() {
        for (BedrockSolver.Block b : BLOCKS) {
            boolean roof = b.y() > 5;
            boolean bedrock = b.bedrock();
            BlockFilter filter = new BlockFilter(b.x(), b.y(), b.z(),
                    bedrock ? BlockFilter.Kind.BEDROCK : BlockFilter.Kind.OTHER,
                    BlockFilter.Generation.NORMAL);
            BlockFilter.CheckObject check = filter.createCheck(10);
            long known = (roof ? ROOF_SEED : FLOOR_SEED) & 0xFFFF_FFFF_FC00L;
            if (check.check(known)) {
                fail("check rejected known " + (roof ? "roof" : "floor") + " block " + b);
            }
        }
    }

    @Test
    void flatSearchFindsKnownWorldSeed() {
        List<BedrockSolver.Block> blocks = List.of(
                new BedrockSolver.Block(-1, 123, -7, true),
                new BedrockSolver.Block(-1, 123, -9, true),
                new BedrockSolver.Block(-2, 123, -11, true),
                new BedrockSolver.Block(-3, 123, -10, true),
                new BedrockSolver.Block(-5, 123, -10, true));
        List<Long> found = new ArrayList<>();
        BedrockSolver.searchSeedList(blocks, List.of(WORLD_SEED),
                BedrockSolver.Generation.NORMAL, found::add);
        assertTrue(found.contains(WORLD_SEED), "flat search should recover world seed");
    }

    @Test
    void defaultCheckObjectAlwaysPasses() {
        assertFalse(new BlockFilter.CheckObject().check(0L));
        assertFalse(new BlockFilter.CheckObject().check(BedrockMath.MASK48));
    }

    @Test
    void filterTreeRecoversWorldSeedFromKnownRoofState() {
        List<Long> found = new ArrayList<>();
        BedrockSolver.searchSingleState(ROOF_SEED & 0xFFFF_FFFF_F000L, BLOCKS,
                BedrockSolver.Generation.NORMAL, BedrockSolver.OutputMode.WORLD_SEED, found::add);
        assertTrue(found.contains(WORLD_SEED),
                "filter tree should recover world seed from roof state, got " + found);
    }

    @Test
    void searchReportExposesThroughputAndEta() {
        BedrockSolver.SearchReport report = new BedrockSolver.SearchReport(List.of(), 1L << 30,
                2_000_000_000L, false);
        assertEquals((1L << 30) / 2.0, report.throughputPerSecond(), 1e-6);
        assertTrue(report.estimatedRemainingMillis() > 0L);
        assertEquals(0L, new BedrockSolver.SearchReport(List.of(), Long.MAX_VALUE, 1L, false)
                .estimatedRemainingMillis());
        assertEquals(-1L, new BedrockSolver.SearchReport(List.of(), 0L, 0L, false)
                .estimatedRemainingMillis());
    }
}
