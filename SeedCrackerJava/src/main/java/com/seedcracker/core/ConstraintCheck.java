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

    public ConstraintCheck(StructureData data) {
        this.kind = data.kind;
        this.baseRegionSeed = data.baseRegionSeed;
        this.offset = data.config.offset();
        this.offsetX = data.offsetX;
        this.offsetZ = data.offsetZ;
        this.powerOfTwoOffset = offset > 0 && (offset & (offset - 1)) == 0;
    }

    /** 与 StructureData.canStart 相同：setSeed(baseRegionSeed + seed) 后两次 nextInt(offset)。 */
    public boolean matches(long seed, JavaRandom scratch) {
        scratch.setSeed(baseRegionSeed + seed);
        if (powerOfTwoOffset) {
            // Exact equivalent of Java Random.nextInt(offset) for a positive power-of-two bound.
            int a = (int) ((offset * (long) scratch.next(31)) >> 31);
            int b = (int) ((offset * (long) scratch.next(31)) >> 31);
            return a == offsetX && b == offsetZ;
        }
        return scratch.nextInt(offset) == offsetX && scratch.nextInt(offset) == offsetZ;
    }
}
