package com.seedcracker.core;

/**
 * 热循环专用的紧凑约束检查器。
 *
 * <p>字段全部 final 且直接来自 {@link StructureData}，避免在 2^48 级热循环里
 * 反复走 {@code List.get(slot)} 和 {@code data.config.offset()} 链式解引用。
 * 逻辑与 {@link StructureData#canStart(long, JavaRandom)} 逐字等价。
 */
public final class ConstraintCheck {
    public final StructureKind kind;
    private final long baseRegionSeed;
    private final int offset;
    private final int offsetX;
    private final int offsetZ;
    private final boolean powerOfTwoOffset;
    private final boolean useMagic;
    private final long magicM;
    private final int magicShift;

    public ConstraintCheck(StructureData data) {
        this.kind = data.kind;
        this.baseRegionSeed = data.baseRegionSeed;
        this.offset = data.config.offset();
        this.offsetX = data.offsetX;
        this.offsetZ = data.offsetZ;
        this.powerOfTwoOffset = isPowerOfTwo(offset);
        long[] magic = powerOfTwoOffset || offset <= 0 ? null : unsignedMagic(offset);
        this.useMagic = magic != null;
        this.magicM = magic == null ? 0L : magic[0];
        this.magicShift = magic == null ? 0 : (int) magic[1];
    }

    private static boolean isPowerOfTwo(int value) {
        return value > 0 && (value & (value - 1)) == 0;
    }

    /**
     * Hacker's Delight unsigned division by invariant d (d >= 2, 31-bit): returns m and s such
     * that floor(n / d) = mulhi(n, m) >>> s for every 32-bit unsigned n (n >= 0 here).
     */
    private static long[] unsignedMagic(int d) {
        int s = 31 - Integer.numberOfLeadingZeros(d); // floor(log2(d)), d is not a power of two
        long m = ((1L << (32 + s)) + d - 1L) / d;
        return new long[]{m, s};
    }

    private int remainderOf(int bits) {
        if (!useMagic) return bits % offset;
        long q = ((bits & 0xFFFF_FFFFL) * magicM) >>> 32;
        q >>>= magicShift;
        return (int) (bits - q * offset);
    }

    public long baseRegionSeed() { return baseRegionSeed; }

    public int offset() { return offset; }

    public int offsetX() { return offsetX; }

    public int offsetZ() { return offsetZ; }

    public boolean powerOfTwoOffset() { return powerOfTwoOffset; }

    /**
     * 局部状态的精确检查：与 {@link StructureData#canStart(long)} 等价，但 LCG 状态放在局部变量里，
     * 不经过 {@link JavaRandom} 字段，便于 JIT 把多个候选的状态链并行起来。
     */
    public boolean matches(long seed) {
        long state = JavaRandom.scramble(baseRegionSeed + seed);
        if (powerOfTwoOffset) {
            state = JavaRandom.step(state);
            if (valueOf(state) != offsetX) return false;
            state = JavaRandom.step(state);
            return valueOf(state) == offsetZ;
        }
        while (true) {
            state = JavaRandom.step(state);
            int bits = (int) (state >>> 17);
            int value = remainderOf(bits);
            if (bits - value + (offset - 1) >= 0) {
                if (value != offsetX) return false;
                break;
            }
        }
        while (true) {
            state = JavaRandom.step(state);
            int bits = (int) (state >>> 17);
            int value = remainderOf(bits);
            if (bits - value + (offset - 1) >= 0) {
                return value == offsetZ;
            }
        }
    }

    /**
     * 兼容包装：旧签名曾用共享的 {@link JavaRandom} 作为 scratch。现在委托 {@link #matches(long)}，
     * 不再保证更新 scratch 的状态（调用方只应使用返回值）。
     */
    public boolean matches(long seed, JavaRandom scratch) {
        return matches(seed);
    }

    /** 2 的幂 offset 的 nextInt 取值（高位乘法分支），state 必须是已步进的 LCG 状态。 */
    private int valueOf(long state) {
        return (int) ((offset * (state >>> 17)) >> 31);
    }

    /**
     * 从第一次 next(31) 的状态 s1 起模拟 x 坐标检查，返回消费完 x 的末状态；x 不等于 offsetX 时返回 -1。
     * 与 {@link SeedInversion#firstCoordinateState} 等价，但取模走 magic 乘法。
     */
    long firstCoordinateState(long s1) {
        long state = s1;
        if (powerOfTwoOffset) {
            return valueOf(state) == offsetX ? state : -1L;
        }
        while (true) {
            int bits = (int) (state >>> 17);
            int value = remainderOf(bits);
            if (bits - value + (offset - 1) >= 0) {
                return value == offsetX ? state : -1L;
            }
            state = JavaRandom.step(state);
        }
    }

    /**
     * 从消费完 x 的末状态继续检查 z 坐标（精确 nextInt 语义，含拒绝带）。
     *
     * <p>{@code stateAfterX} 是“产生被接受 x 抽取值的状态”，即 {@link JavaRandom#internalSeed()}
     * 在 {@code nextInt(offset)} 返回 x 之后的值；本方法先步进一次再读取 z，与
     * {@link SeedInversion#matchesSecondCoordinate} 的约定一致。
     */
    public boolean matchesSecondCoordinate(long stateAfterX) {
        long state = stateAfterX;
        if (powerOfTwoOffset) {
            state = JavaRandom.step(state);
            return valueOf(state) == offsetZ;
        }
        while (true) {
            state = JavaRandom.step(state);
            int bits = (int) (state >>> 17);
            int value = remainderOf(bits);
            if (bits - value + (offset - 1) >= 0) {
                return value == offsetZ;
            }
        }
    }
}
