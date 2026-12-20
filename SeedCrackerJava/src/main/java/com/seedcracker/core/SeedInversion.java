package com.seedcracker.core;

/**
 * 逆向枚举用的纯函数：把 48 位 LCG 状态、种子与 next(31) 抽取值互相转换。
 *
 * <p>约定：{@code state0 = setSeed(base + seed)}，{@code s1 = state0 * A + C}，
 * {@code d1 = s1 >>> 17} 是第一次 next(31) 的抽取值，{@code r = s1 & (2^17 - 1)}。
 * 对给定低位候选 L（固定 {@code seed mod 2^lowBits}，lowBits = 17 + e），
 * {@code r} 与 {@code rho = d1 mod 2^e} 只由 L 决定；因此可以按低位候选枚举
 * {@code d1} 的高位，而不是枚举种子的高位。
 *
 * <p>这里的 {@code value} / {@code rejected} 与 {@link JavaRandom#nextInt(int)} 逐位等价
 * （包括非 2 幂 offset 的拒绝带）。{@link ConstraintCheck} 里另有使用 magic 除法的等价实现，
 * 供热循环调用；两者由测试交叉验证。
 */
final class SeedInversion {
    /** next(31) 抽取值的上界，也是拒绝带的终点。 */
    static final long DRAW_LIMIT = 1L << 31;
    /** nextInt(offset) 的抽取值低 17 位由种子低 17 位决定。 */
    static final int LOW_STATE_BITS = 17;
    static final long LOW_STATE_MASK = (1L << LOW_STATE_BITS) - 1;

    private SeedInversion() {}

    static boolean isPowerOfTwo(int offset) {
        return offset > 0 && (offset & (offset - 1)) == 0;
    }

    /** setSeed(base + seed) 之后、第一次 next(31) 产生的状态 S1。 */
    static long firstState(long seed, long baseRegionSeed) {
        return JavaRandom.step(JavaRandom.scramble(baseRegionSeed + seed));
    }

    /** 由 S1 反演种子；与 firstState 互为逆运算（mod 2^48）。 */
    static long seedFromFirstState(long s1, long baseRegionSeed) {
        long state0 = ((s1 - JavaRandom.ADDEND) * JavaRandom.MULT_INVERSE) & JavaRandom.MASK;
        long raw = (state0 ^ JavaRandom.MULTIPLIER) & JavaRandom.MASK;
        return (raw - baseRegionSeed) & JavaRandom.MASK;
    }

    /** 非 2 幂 offset 的拒绝带起点 2^31 - (2^31 mod offset)；2 的幂返回 2^31（永不拒绝）。 */
    static long rejectedStart(int offset) {
        return DRAW_LIMIT - (DRAW_LIMIT % offset);
    }

    /** Java 的 bits - value + (offset - 1) < 0 溢出判定的等价形式。 */
    static boolean rejected(long draw, int offset) {
        return draw >= rejectedStart(offset);
    }

    /** nextInt(offset) 对抽取值的取值：2 的幂走高位乘法，其余取模。 */
    static int value(long draw, int offset) {
        if (isPowerOfTwo(offset)) return (int) ((offset * draw) >> 31);
        return (int) (draw % offset);
    }

    /**
     * 从 S1 起模拟 x 坐标检查，返回消费完 x 的末状态；x 不等于 target 时返回 -1。
     * 非 2 幂 offset 按 Java 语义循环跳过被拒绝的抽取。
     *
     * <p>返回值是“产生被接受 x 抽取值的状态”，与 {@link JavaRandom#internalSeed()} 在
     * {@code nextInt(offset)} 返回 x 之后的值相同；下一次抽取从 {@code step(返回值)} 开始，
     * 即 {@link #matchesSecondCoordinate} 内部会先步进一次。
     */
    static long firstCoordinateState(long s1, int offset, int target) {
        long state = s1;
        if (isPowerOfTwo(offset)) {
            return value(state >>> 17, offset) == target ? state : -1L;
        }
        while (true) {
            long draw = state >>> 17;
            if (!rejected(draw, offset)) {
                return value(draw, offset) == target ? state : -1L;
            }
            state = JavaRandom.step(state);
        }
    }

    /** 从消费完 x 的末状态继续检查 z 坐标（精确 nextInt 语义，含拒绝带）。 */
    static boolean matchesSecondCoordinate(long stateAfterX, int offset, int target) {
        long state = stateAfterX;
        if (isPowerOfTwo(offset)) {
            state = JavaRandom.step(state);
            return value(state >>> 17, offset) == target;
        }
        while (true) {
            state = JavaRandom.step(state);
            long draw = state >>> 17;
            if (!rejected(draw, offset)) {
                return value(draw, offset) == target;
            }
        }
    }

    /**
     * 接受分支的步长：lcm(offset, 2^effectiveMaxK) = 2^max(k, effectiveMaxK) * oddPart(offset)，
     * 其中 k = v2(offset)。k > effectiveMaxK 时就是 offset 本身。
     */
    static long acceptedStep(int offset, int effectiveMaxK) {
        if (isPowerOfTwo(offset)) return 1L << effectiveMaxK;
        int k = Integer.numberOfTrailingZeros(offset);
        int odd = offset >>> k;
        return (long) odd << Math.max(k, effectiveMaxK);
    }

    /**
     * 解 d ≡ ox (mod offset) 且 d ≡ rho (mod 2^effectiveMaxK)。
     *
     * @return 非 2 幂 offset：解模步长后的最小非负解，无解返回 -1；
     *         2 的幂 offset：落在 [lo, hi) 区间内且满足 d ≡ rho (mod 2^effectiveMaxK) 的最小 d，无解返回 -1。
     */
    static long acceptedResidue(int offset, int ox, int effectiveMaxK, int rho) {
        long mod = 1L << effectiveMaxK;
        if (isPowerOfTwo(offset)) {
            int p = 31 - Integer.numberOfLeadingZeros(offset);
            long lo = (long) ox << (31 - p);
            long hi = (long) (ox + 1) << (31 - p);
            long first = lo + ((rho - lo) & (mod - 1));
            return first < hi ? first : -1L;
        }
        int k = Integer.numberOfTrailingZeros(offset);
        int gBits = Math.min(k, effectiveMaxK);
        long g = 1L << gBits;
        if (((ox - rho) & (g - 1)) != 0) return -1L;
        long m1p = offset >>> gBits;
        long m2p = mod >>> gBits;
        if (m2p == 1L) return ox; // k > effectiveMaxK：第二条同余被 d ≡ ox (mod offset) 包含
        long inverse = inverseOdd(m1p, m2p);
        long delta = (rho - ox) / g;
        long t = (delta * inverse) & (m2p - 1);
        return ox + (long) offset * t;
    }

    /** 奇数 a 在模 2^s 下的逆（m2p 为 2 的幂且 ≥ 2）。 */
    static long inverseOdd(long a, long m2p) {
        long x = 1L;
        for (int i = 0; i < 6; i++) x = x * (2L - a * x); // Newton 迭代，溢出按 mod 2^64 处理
        return x & (m2p - 1);
    }
}
