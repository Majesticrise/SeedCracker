package com.seedcracker.core;

import java.security.DigestException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;

public final class HashedSeeds {
    public static final long MASK48 = (1L << 48) - 1;

    private HashedSeeds() {}

    /**
     * WorldSeed.toHash: little-endian 64-bit seed -> SHA-256 -> first 8 bytes as little-endian u64.
     */
    public static long toHash(long worldSeed) {
        try {
            return toHash(worldSeed, MessageDigest.getInstance("SHA-256"), new byte[8], new byte[32]);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    /** Internal hot-path form: digest state, input and output buffers are reused. */
    private static long toHash(long worldSeed, MessageDigest digest, byte[] input, byte[] output) {
        for (int i = 0; i < 8; i++) {
            input[i] = (byte) (worldSeed >>> (8 * i));
        }
        try {
            digest.update(input, 0, input.length);
            digest.digest(output, 0, output.length);
        } catch (DigestException e) {
            throw new IllegalStateException("SHA-256 digest failed", e);
        }
        long hash = 0L;
        for (int i = 7; i >= 0; i--) {
            hash = (hash << 8) | (output[i] & 0xFFL);
        }
        return hash;
    }

    /** WorldSeed.getWorldSeeds: enumerate all 2^16 upper 16-bit candidates. */
    public static long[] sisterWorldSeeds(long structureSeed48) {
        long low = structureSeed48 & MASK48;
        long[] result = new long[1 << 16];
        for (int upper = 0; upper < result.length; upper++) {
            result[upper] = ((long) upper << 48) | low;
        }
        return result;
    }

    /** WorldSeed.fromHash: filter sister world seeds by toHash == hashedSeed. */
    public static List<Long> fromHash(long structureSeed48, long hashedSeed) {
        List<Long> result = new ArrayList<>(2);
        final MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
        byte[] input = new byte[8];
        byte[] output = new byte[32];
        long low = structureSeed48 & MASK48;
        for (int upper = 0; upper < (1 << 16); upper++) {
            long candidate = ((long) upper << 48) | low;
            if (toHash(candidate, digest, input, output) == hashedSeed) result.add(candidate);
        }
        return result;
    }

    public static long structureSeedOf(long worldSeed) {
        return worldSeed & MASK48;
    }

    /** Typed API：从结构种子与 hashed seed 恢复世界种子。 */
    public static List<WorldSeed> fromHashTyped(StructureSeed48 structureSeed48, HashedSeed hashedSeed) {
        return SeedTypes.worldSeedsFromHash(structureSeed48, hashedSeed);
    }

    /** Typed API：世界种子转换为 hashed seed。 */
    public static HashedSeed toHashTyped(WorldSeed worldSeed) {
        return SeedTypes.hashedSeedOf(worldSeed);
    }

    /** @deprecated no in-repo callers; kept for source compatibility. */
    @Deprecated
    static long combine(long upper16, long structureSeed48) {
        return ((upper16 & 0xFFFFL) << 48) | (structureSeed48 & MASK48);
    }
}
