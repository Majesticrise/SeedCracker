package com.seedcracker.core;

/**
 * Pinned SeedFinding RegionStructure.Data semantics. Minecraft uses Java integer division here,
 * which truncates toward zero; this is NOT Math.floorDiv for negative coordinates.
 */
public final class StructureData {
    public final StructureKind kind;
    public final StructureConfig config;
    public final int regionX;
    public final int regionZ;
    public final int offsetX;
    public final int offsetZ;
    public final long baseRegionSeed;

    public StructureData(StructureObservation observation, StructureConfig config) {
        this.kind = observation.kind();
        this.config = config;
        int spacing = config.spacing;
        int x = observation.chunkX() < 0 ? observation.chunkX() - spacing + 1 : observation.chunkX();
        int z = observation.chunkZ() < 0 ? observation.chunkZ() - spacing + 1 : observation.chunkZ();
        // Java int division truncates toward zero.
        this.regionX = x / spacing;
        this.regionZ = z / spacing;
        this.offsetX = observation.chunkX() - regionX * spacing;
        this.offsetZ = observation.chunkZ() - regionZ * spacing;
        this.baseRegionSeed = JavaRandom.regionSeed(0L, regionX, regionZ, config.salt);
    }

    /** UniformStructure.canStart: setSeed(baseRegionSeed + structureSeed), two nextInt(offset). */
    public boolean canStart(long structureSeed) {
        return canStart(structureSeed, new JavaRandom(0L));
    }

    /** Same check with a caller-owned scratch Random to avoid per-candidate allocation. */
    public boolean canStart(long structureSeed, JavaRandom scratch) {
        scratch.setSeed(baseRegionSeed + structureSeed);
        int offset = config.offset();
        return scratch.nextInt(offset) == offsetX && scratch.nextInt(offset) == offsetZ;
    }

    /** One-shot form; use the scratch overload in hot loops. */
    public boolean liftingLowBitsMatch(long lowerBits) {
        return liftingLowBitsMatch(lowerBits, new JavaRandom(0L));
    }

    /**
     * Adaptive lifting low-bit filter. Only non-power-of-two offsets with a trailing factor
     * 2^k allow low {@code 17+k} seed bits to decide {@code nextInt(offset) mod 2^k}. Odd and
     * power-of-two offsets stay neutral. Uses {@code & mask} rather than {@code %} so negative
     * coordinates remain consistent with floorMod over 2^k.
     */
    public boolean liftingLowBitsMatch(long lowerBits, JavaRandom random) {
        return liftingLowBitsMatch(lowerBits, random, 30);
    }

    /**
     * 同上，但把每条约束的检查位宽钳到 {@code maxBits}。低位候选只固定 {@code seed mod 2^lowBits}，
     * 只能决定 {@code nextInt(offset) mod 2^(lowBits - 17)}；当 offset 的 2 因子位数超过该上限时
     * （自定义配置），必须用这个重载，否则会固定住低位候选无法决定的位，误杀真实种子。
     */
    public boolean liftingLowBitsMatch(long lowerBits, JavaRandom random, int maxBits) {
        int offset = config.offset();
        int k = Math.min(StructureConfig.lowStageFactorBits(offset), maxBits);
        if (k <= 0) return true;
        // nextInt(bound) may reject the first next(31) draw for non-powers-of-two (e.g. 24),
        // so this filter has a tiny theoretical miss probability (<4e-9 per nextInt) for those
        // bounds. It keeps the same approximation as the original %4 scheme.
        int mask = (1 << k) - 1;
        random.setSeed(baseRegionSeed + lowerBits);
        return (random.nextInt(offset) & mask) == (offsetX & mask)
                && (random.nextInt(offset) & mask) == (offsetZ & mask);
    }
}
