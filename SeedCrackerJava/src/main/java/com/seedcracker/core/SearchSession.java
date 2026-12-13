package com.seedcracker.core;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 一次搜索会话的统一生命周期：取消令牌 + 进度计数 + 回调监听器。
 *
 * <p>所有搜索阶段共用同一个会话，不再由每个入口各自维护停止标志。
 *
 * <p><b>并发约束：</b>一个 {@code SearchSession} 代表一次搜索生命周期，cancel token、
 * progress counter 与 listener 都是共享可变状态，不能同时被两个 {@code solveDetailed} 调用复用；
 * 否则一次搜索的 reset/cancel/progress 会干扰另一条搜索。需要并发搜索时，应为每次搜索创建独立 session。
 */
public final class SearchSession {
    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private final AtomicLong progress = new AtomicLong();
    private volatile SearchListener listener = SearchListener.NOOP;

    public static SearchSession none() {
        return new SearchSession();
    }

    public SearchSession listener(SearchListener newListener) {
        this.listener = newListener == null ? SearchListener.NOOP : newListener;
        return this;
    }

    public SearchListener listener() {
        return listener;
    }

    public boolean cancel() {
        return cancelled.compareAndSet(false, true);
    }

    public boolean isCancelled() {
        return cancelled.get();
    }

    public AtomicBoolean cancelToken() {
        return cancelled;
    }

    public AtomicLong progressCounter() {
        return progress;
    }

    /** Reset only session-owned progress; caller-supplied counters are not touched. */
    public SearchSession resetProgress() {
        progress.set(0L);
        return this;
    }
}
