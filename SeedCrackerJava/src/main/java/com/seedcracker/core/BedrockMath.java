package com.seedcracker.core;

import java.util.ArrayList;
import java.util.List;

/**
 * Bedrock generation math, ported from the readable Rust reference
 * {@code Nether_Bedrock_Cracker-gui/bedrock_cracker/src/{block_data,layer,lib}.rs}
 * and the {@code next_long_reverser 0.1.0} crate.
 *
 * <p><b>Semantics contract</b>: every operation below mirrors the Rust {@code u64}/{@code i64}
 * wrapping behaviour bit-for-bit. Java {@code long} arithmetic already wraps at 64 bits; the only
 * place where the signedness differs is comparison, which is handled explicitly with
 * {@link Long#compareUnsigned(long, long)}.</p>
 */
public final class BedrockMath {
    public static final long MASK48 = 0xFFFF_FFFF_FFFFL;
    /** java.util.Random / Java LCG multiplier (scramble constant). */
    public static final long MULT = 0x5DEECE66DL;
    /** Minecraft:bedrock_roof state hash. */
    public static final long ROOF_HASH = 343340730L;
    /** Minecraft:bedrock_floor state hash. */
    public static final long FLOOR_HASH = 2042456806L;

    private BedrockMath() {}

    /** Rust {@code BlockFilter::hashcode}: the Mob-style position hash, unsigned-shifted by 16. */
    public static long hashcode(int x, int y, int z) {
        // (x.wrapping_mul(3129871)) as i64 ^ ((z as i64).wrapping_mul(116129781)) ^ y as i64
        long h = (long) (x * 3129871) ^ ((long) z * 116129781L) ^ (long) y;
        // wrapping_mul(pos_hash).wrapping_mul(42317861).wrapping_add(pos_hash.wrapping_mul(11))
        h = h * h * 42317861L + h * 11L;
        // (pos_hash as u64) >> 16
        return h >>> 16;
    }

    /**
     * Rust {@code java_random::Random::next_long()}: {@code ((next_int() as i64) << 32) +
     * (next_int() as i64)}. This is Java's genuine {@code Random.nextLong()} — the sign-extended
     * addition matters for the high 32 bits (our generic {@link JavaRandom#nextLong()} uses OR with
     * a zero-extended low word and is NOT interchangeable here).
     */
    public static long nextLong(long seed) {
        JavaRandom random = new JavaRandom(seed);
        return ((long) random.nextInt() << 32) + (long) random.nextInt();
    }

    /** Common upstream random value: {@code nextLong(worldSeed)}. */
    public static long initRandom(long worldSeed) {
        return nextLong(worldSeed);
    }

    /** Roof bedrock seed (48-bit): {@code nextLong(init ^ ROOF_HASH) & MASK48}. */
    public static long roofSeed(long initRandom) {
        return nextLong(initRandom ^ ROOF_HASH) & MASK48;
    }

    /** Floor bedrock seed (48-bit): {@code nextLong(init ^ FLOOR_HASH) & MASK48}. */
    public static long floorSeed(long initRandom) {
        return nextLong(initRandom ^ FLOOR_HASH) & MASK48;
    }

    /** Rust floor_div: round toward negative infinity (Java '/' rounds toward zero). */
    public static long floorDiv(long x, long y) {
        long r = x / y;
        if ((x ^ y) < 0L && r * y != x) r--;
        return r;
    }

    /**
     * Port of {@code next_long_reverser::get_next_long} (crate 0.1.0). Returns the <b>scrambled
     * internal states</b> that produce {@code state48}; the crate's own test asserts the result
     * contains {@code seed ^ MULT}, not {@code seed}. Use {@link #reverseNextLong(long)} for the
     * actual seed values consumed by {@link #nextLong(long)}. Returns 0-2 candidates.
     */
    public static List<Long> getNextLongRaw(long state48) {
        long s = state48 & MASK48;
        long lowerBits = s & 0xFFFF_FFFFL;                 // (state & 0xffffffff) as i64
        long upperBits = s >>> 32;                          // (state >> 32) as i64
        if ((lowerBits & 0x8000_0000L) != 0L) upperBits += 1L; // restore sign extension

        // bits_of_danger = 1 avoids overflow while keeping the result exact for all 48-bit states.
        final int danger = 1;
        long lowMin = lowerBits << (16 - danger);
        long lowMax = ((lowerBits + 1L) << (16 - danger)) - 1L;
        long upperMin = ((upperBits << 16) - 107048004364969L) >> danger;

        long m1lv = floorDiv(lowMax * -33441L + upperMin * 17549L, 1L << (31 - danger)) + 1L;
        long m2lv = floorDiv(lowMin * 46603L + upperMin * 39761L, 1L << (32 - danger)) + 1L;

        List<Long> out = new ArrayList<>(2);
        for (int i = 0; i < 2; i++) {
            for (int j = 0; j < 2; j++) {
                long m1 = m1lv + i;
                long m2 = m2lv + j;
                long seed = -39761L * m1 + 35098L * m2;
                long producedUpper = (46603L * m1 + 66882L * m2 + 107048004364969L) >> 16;
                if (producedUpper == upperBits && (seed >>> 16) == lowerBits) {
                    // Pull back 2 LCG calls; result is still a scrambled internal state.
                    out.add((seed * 254681119335897L + 120305458776662L) & MASK48);
                }
            }
        }
        return out;
    }

    /**
     * Exact analogue of Rust {@code layer.rs:148-153 reverse_next_long}: the previous <i>seeds</i>
     * (setSeed inputs) whose {@link #nextLong(long)} equals {@code state48} masked to 48 bits.
     */
    public static List<Long> reverseNextLong(long state48) {
        List<Long> raw = getNextLongRaw(state48);
        List<Long> out = new ArrayList<>(raw.size());
        for (long state : raw) out.add(state ^ MULT);
        return out;
    }
}
