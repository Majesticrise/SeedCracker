package com.seedcracker.core;

import java.util.ArrayList;
import java.util.List;

/**
 * Port of Rust {@code block_data.rs}: {@code BlockFilter} and {@code CheckObject}.
 *
 * <p>A bedrock observation constrains the LCG output to a probability interval. {@link CheckObject}
 * is the cheap per-candidate predicate: for the low {@code bits} already fixed, it tests whether
 * the remaining high bits can still place the random value inside that interval.</p>
 */
public final class BlockFilter {
    public enum Generation { NORMAL, PAPER_1_18 }
    public enum Kind { BEDROCK, OTHER }

    private final long posHash;
    private final long lowerBound;
    private final long upperBound;
    private long possibleRange = BedrockMath.MASK48;

    public BlockFilter(int x, int y, int z, Kind kind, Generation mode) {
        long[] bounds = bounds(y, kind);
        this.lowerBound = bounds[0];
        this.upperBound = bounds[1];
        int hashY = y;
        if (mode == Generation.PAPER_1_18) hashY = y > 5 ? 122 : 0;
        // Rust: hashcode(x, y, z) ^ JAVA_LCG.multiplier. hashcode is already an unsigned u64.
        this.posHash = BedrockMath.hashcode(x, hashY, z) ^ BedrockMath.MULT;
    }

    /** The scrambled position hash (u64), exposed for tests. */
    public long posHash() { return posHash; }
    public long lowerBound() { return lowerBound; }
    public long upperBound() { return upperBound; }
    public long possibleRange() { return possibleRange; }

    private long bound() {
        if (Long.compareUnsigned(upperBound, lowerBound) <= 0) {
            throw new IllegalStateException("基岩上下界非法");
        }
        return upperBound - lowerBound;
    }

    /**
     * Rust {@code discarded_seeds}: estimated fraction of candidates eliminated by this filter at
     * the given low-bit width, scaled to the number of low-bit branches.
     */
    public double discardedSeeds(int lowerBits) {
        long mask = (1L << lowerBits) - 1L;
        long bound = bound() + mask * BedrockMath.MULT;
        // Rust divides by self.possible_range, which shrinks as create_check is called per layer.
        double successChance = u64ToDouble(bound) / u64ToDouble(possibleRange);
        double failChance = 1.0 - successChance;
        if (failChance <= 0.0) return 0.0;
        return failChance * (1L << lowerBits);
    }

    /** Create a check for the given low-bit width, shrinking this filter's remaining range. */
    public CheckObject createCheck(int lowerBits) {
        long mask = (1L << lowerBits) - 1L;
        checkWithBits(lowerBits);
        return new CheckObject(posHash, lowerBound, upperBound, mask);
    }

    private void checkWithBits(int lowerBits) {
        long mask = (1L << lowerBits) - 1L;
        long jiggleRoom = mask * BedrockMath.MULT;
        long newRange = jiggleRoom + bound();
        if (Long.compareUnsigned(newRange, possibleRange) >= 0) {
            throw new IllegalStateException("基岩过滤区间收缩异常");
        }
        possibleRange = newRange;
    }

    /** Rust {@code bounds}: probability interval for a Y layer, truncated to u64. */
    private static long[] bounds(int y, Kind kind) {
        double lower = 0.0;
        double upper = 1.0;
        int layer = y;
        if (layer > 5) {
            layer -= 122;
            double bound = (5 - layer) / 5.0;
            if (kind == Kind.BEDROCK) lower = bound; else upper = bound;
        } else {
            double bound = (5 - layer) / 5.0;
            if (kind == Kind.BEDROCK) upper = bound; else lower = bound;
        }
        lower *= BedrockMath.MASK48;
        upper *= BedrockMath.MASK48;
        return new long[]{(long) lower, (long) upper};
    }

    /** Cheap per-candidate predicate; default instance always passes (used to pad groups of 8). */
    public static final class CheckObject {
        private final long posHash;
        private final long condition;
        private final long offset;
        private final boolean defaultObject;

        /** Rust's {@code CheckObject::default()}: all-zero fields, whose check always fails-to-reject. */
        public CheckObject() {
            this.posHash = 0L;
            this.condition = 0L;
            this.offset = 0L;
            this.defaultObject = true;
        }

        private CheckObject(long posHash, long lowerBound, long upperBound, long lowerBitMask) {
            this.offset = BedrockMath.MASK48 - upperBound;
            this.posHash = posHash & (BedrockMath.MASK48 - lowerBitMask);
            this.condition = lowerBound + this.offset - lowerBitMask * BedrockMath.MULT;
            this.defaultObject = false;
        }

        /**
         * Returns true when this candidate is <i>rejected</i> by the filter. Mirrors Rust
         * {@code CheckObject::check}: {@code ((upper ^ posHash) * MULT + offset) & MASK48 < condition}
         * with unsigned u64 comparison.
         */
        public boolean check(long upperBits) {
            if (defaultObject) return false; // Rust: Default check objects always pass
            long value = ((upperBits ^ posHash) * BedrockMath.MULT + offset) & BedrockMath.MASK48;
            return Long.compareUnsigned(value, condition) < 0;
        }
    }

    /** Rust {@code get_filter_power}: surviving-seed estimate for a set of filters. */
    public static long filterPower(List<BlockFilter> filters) {
        double surviving = 1.0;
        for (BlockFilter filter : filters) surviving *= (1.0 - filter.discardedSeeds(0));
        return (long) (surviving * u64ToDouble(1L << 48));
    }

    /** Rust's {@code as f64} on a u64 value (Java's long->double reinterprets the sign bit). */
    static double u64ToDouble(long value) {
        if (value >= 0L) return (double) value;
        return Double.parseDouble(Long.toUnsignedString(value));
    }
}
