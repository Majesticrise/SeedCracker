package com.seedcracker;

import com.seedcracker.core.CrackPipeline;
import com.seedcracker.core.HashedSeed;
import com.seedcracker.core.HashedSeeds;
import com.seedcracker.core.SeedTypes;
import com.seedcracker.core.StructureSeed48;
import com.seedcracker.core.WorldSeed;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SeedTypesTests {
    private static final long MASK48 = HashedSeeds.MASK48;

    @Test
    void typedRoundTripCoversBoundaryWorldSeeds() {
        long[] worlds = {765906787396911863L, -1L, Long.MIN_VALUE, 0L, MASK48};
        for (long worldValue : worlds) {
            WorldSeed world = new WorldSeed(worldValue);
            StructureSeed48 structure = SeedTypes.structureSeedOf(world);
            HashedSeed hashed = SeedTypes.hashedSeedOf(world);

            assertEquals(worldValue, world.value(), "WorldSeed 应保持完整 64 位");
            assertEquals(worldValue & MASK48, structure.value(), "StructureSeed48 只保留低 48 位");
            assertEquals(HashedSeeds.toHash(worldValue), hashed.value(), "HashedSeed 应与旧 toHash 一致");
            assertEquals(HashedSeeds.toHashTyped(world).value(), hashed.value(), "toHashTyped 应与 typed 转换一致");

            List<WorldSeed> recovered = SeedTypes.worldSeedsFromHash(structure, hashed);
            assertTrue(recovered.contains(world),
                    "typed round-trip 应找回世界种子 " + Long.toUnsignedString(worldValue));
        }
    }

    @Test
    void structureSeedNormalizesHighBits() {
        long[] values = {123456789L, -1L, Long.MIN_VALUE, 0L, MASK48, MASK48 + 1};
        for (long value : values) {
            assertEquals(value & MASK48, new StructureSeed48(value).value());
            assertEquals(new StructureSeed48(value & MASK48), new StructureSeed48(value));
        }

        List<StructureSeed48> converted = CrackPipeline.toStructureSeeds(
                List.of(-1L, Long.MIN_VALUE, 0L, MASK48, MASK48 + 1));
        assertEquals(List.of(
                new StructureSeed48(MASK48),
                new StructureSeed48(0L),
                new StructureSeed48(0L),
                new StructureSeed48(MASK48),
                new StructureSeed48(0L)), converted);
    }

    @Test
    void worldSeedsFromHashMatchesLegacy() {
        long world = 765906787396911863L;
        long structure = world & MASK48;
        long hashed = HashedSeeds.toHash(world);

        List<Long> legacy = HashedSeeds.fromHash(structure, hashed);
        List<Long> typed = toLongValues(SeedTypes.worldSeedsFromHash(
                new StructureSeed48(structure), new HashedSeed(hashed)));
        List<Long> typedOverload = toLongValues(HashedSeeds.fromHashTyped(
                new StructureSeed48(structure), new HashedSeed(hashed)));

        assertEquals(legacy, typed);
        assertEquals(legacy, typedOverload);
        assertTrue(typed.contains(world));
    }

    @Test
    void recoverWorldSeedsTypedMatchesLegacy() {
        long world = 765906787396911863L;
        List<Long> structures = List.of(world & MASK48, 0L);
        HashedSeed hashed = new HashedSeed(HashedSeeds.toHash(world));

        List<CrackPipeline.WorldSeedResult> legacy =
                CrackPipeline.recoverWorldSeeds(structures, hashed.value());
        List<CrackPipeline.WorldSeedResult> typed =
                CrackPipeline.recoverWorldSeedsTyped(CrackPipeline.toStructureSeeds(structures), hashed);

        assertEquals(legacy, typed);
        assertTrue(typed.stream().anyMatch(result -> result.worldSeed() == world));
    }

    @Test
    void structureSeedToStringShowsSignedAndUnsigned() {
        StructureSeed48 seed = new StructureSeed48(-1L);
        long value = seed.value();
        String text = seed.toString();

        assertTrue(text.contains("有符号 " + Long.toString(value)), text);
        assertTrue(text.contains("无符号 " + Long.toUnsignedString(value)), text);
    }

    private static List<Long> toLongValues(List<WorldSeed> seeds) {
        List<Long> values = new ArrayList<>(seeds.size());
        for (WorldSeed seed : seeds) {
            values.add(seed.value());
        }
        return values;
    }
}
