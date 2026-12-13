package com.seedcracker.core;

/**
 * 一条结构约束的可测画像：筛选能力、检查成本、可靠性与排序后的槽位。
 *
 * <p>selectivity 与 nanosPerCheck 都是对当前候选空间做固定采样实测得到的，
 * 不是按结构类型硬编码的经验值。排序只影响检查顺序，不改变解集合。
 */
public record ConstraintProfile(
        StructureData data,
        StructureKind kind,
        double declaredBits,
        double selectivity,
        double nanosPerCheck,
        Reliability reliability,
        int slot
) {
    /** 约束可靠性：低可靠约束只参与展示与平手排序，不进入主排序。 */
    public enum Reliability { HIGH, MEDIUM, LOW }

    private static final double MIN_COST_NANOS = 1e-3;

    /** 优先级 = 选择性 / 单次检查成本，仅用于诊断展示。 */
    public double priority() {
        return selectivity / Math.max(nanosPerCheck, MIN_COST_NANOS);
    }

    public ConstraintProfile withSlot(int newSlot) {
        return new ConstraintProfile(data, kind, declaredBits, selectivity, nanosPerCheck, reliability, newSlot);
    }

    @Override
    public String toString() {
        return String.format(java.util.Locale.ROOT,
                "%s(selectivity=%.4f, ns/check=%.2f, %s, slot=%d)",
                kind, selectivity, nanosPerCheck, reliability, slot);
    }
}
