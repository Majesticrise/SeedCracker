package com.seedcracker.core;

import java.util.ArrayList;
import java.util.List;

/** 不同种子类型之间的转换工具。 */
public final class SeedTypes {
    private SeedTypes() {}

    /** 世界种子取低 48 位，得到结构种子。 */
    public static StructureSeed48 structureSeedOf(WorldSeed world) {
        return new StructureSeed48(world.value() & HashedSeeds.MASK48);
    }

    /** 世界种子经过 SHA-256 散列，得到 hashed seed。 */
    public static HashedSeed hashedSeedOf(WorldSeed world) {
        return new HashedSeed(HashedSeeds.toHash(world.value()));
    }

    /** 根据结构种子与 hashed seed 恢复候选世界种子。 */
    public static List<WorldSeed> worldSeedsFromHash(StructureSeed48 structure, HashedSeed hashed) {
        List<Long> values = HashedSeeds.fromHash(structure.value(), hashed.value());
        List<WorldSeed> result = new ArrayList<>(values.size());
        for (long value : values) {
            result.add(new WorldSeed(value));
        }
        return result;
    }
}
