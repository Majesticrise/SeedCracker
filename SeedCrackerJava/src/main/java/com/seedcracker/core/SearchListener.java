package com.seedcracker.core;

/**
 * 搜索生命周期回调。实现必须是线程安全的：求解器会从多个 stripe 线程调用 onProgress，
 * onCandidate 则在发现候选的线程上调用。
 */
public interface SearchListener {
    SearchListener NOOP = new SearchListener() {};

    /** @return false 表示请求停止搜索（与用户取消区分，报告里体现为 stoppedEarly）。 */
    default boolean onCandidate(long candidate) { return true; }

    /** @param scanned 已扫描的高位候选数；total 为本次搜索的高位候选总数。 */
    default void onProgress(long scanned, long total) {}

    default void onFinish(LiftingSolver.SolveReport report) {}

    default void onFailure(Throwable error) {}

    /**
     * 断点续搜的写入/校验告警；不中断搜索，调用方可上屏提示。
     */
    default void onCheckpointWarning(String warning) {}
}
