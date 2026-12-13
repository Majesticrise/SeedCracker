package com.seedcracker.core;

/**
 * Exact java.util.Random / SeedFinding JRand semantics on the 48-bit LCG state.
 */
public final class JavaRandom {
    private static final long MULTIPLIER = 0x5DEECE66DL;
    private static final long ADDEND = 0xBL;
    private static final long MASK = (1L << 48) - 1;

    private long seed;

    public JavaRandom(long seed) {
        setSeed(seed);
    }

    /** Mirrors java.util.Random.setSeed: (seed ^ multiplier) & mask. */
    public final void setSeed(long seed) {
        this.seed = (seed ^ MULTIPLIER) & MASK;
    }

    /** @deprecated no in-repo callers; kept for SeedFinding compatibility. */
    @Deprecated
    public void setSeedInternal(long seed) {
        this.seed = seed & MASK;
    }

    public long nextSeed() {
        seed = (seed * MULTIPLIER + ADDEND) & MASK;
        return seed;
    }

    public int next(int bits) {
        return (int) (nextSeed() >>> (48 - bits));
    }

    public int nextInt() {
        return next(32);
    }

    public long nextLong() {
        return ((long) next(32) << 32) | (next(32) & 0xFFFF_FFFFL);
    }

    /** Exact java.util.Random.nextInt(bound). */
    public int nextInt(int bound) {
        if (bound <= 0) throw new IllegalArgumentException("bound must be positive");
        if ((bound & -bound) == bound) {
            return (int) ((bound * (long) next(31)) >> 31);
        }
        int bits, value;
        do {
            bits = next(31);
            value = bits % bound;
        } while (bits - value + (bound - 1) < 0);
        return value;
    }

    /** Raw region seed value before setSeed, as returned by ChunkRand.setRegionSeed. */
    public static long regionSeed(long worldSeed, int regionX, int regionZ, int salt) {
        return (regionX * 341873128712L
                + regionZ * 132897987541L
                + worldSeed + salt) & MASK;
    }

    /**
     * Mirrors ChunkRand.setRegionSeed: calculate raw seed, call setSeed (scrambled), return raw seed.
     */
    public long setRegionSeed(long worldSeed, int regionX, int regionZ, int salt) {
        long raw = regionSeed(worldSeed, regionX, regionZ, salt);
        setSeed(raw);
        return raw;
    }

    public long internalSeed() {
        return seed;
    }
}
