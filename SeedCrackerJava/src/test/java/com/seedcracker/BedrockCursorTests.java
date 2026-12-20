// Declared in com.seedcracker.core (despite the src/test/java/com/seedcracker path) to exercise
// package-private BedrockSolver.initialCursors directly — same pattern as StructureConfigTests.
package com.seedcracker.core;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** 回归：基岩分片游标初始化，防止所有线程从 state=0 重扫导致进度提前到 100% 却不停。 */
class BedrockCursorTests {
    private static final long STATE_COUNT = 1L << 36;
    private static final int LOW_BITS = 12;

    @Test
    void noCheckpointStartsEachStripeAtItsOwnBoundary() {
        int threads = 4;
        java.util.concurrent.atomic.AtomicLongArray cursors = BedrockSolver.initialCursors(threads, null);
        assertEquals(threads, cursors.length());
        for (int t = 0; t < threads; t++) {
            long expected = (((long) t * STATE_COUNT) / threads) << LOW_BITS;
            assertEquals(expected, cursors.get(t), "stripe " + t + " 起点必须是分片边界");
        }
        // 核心断言：不能全为 0（这正是 bug 表现）。
        assertNotEquals(0L, cursors.get(1), "第二个 stripe 不得从 state=0 开始");
        assertTrue(cursors.get(3) > cursors.get(2) && cursors.get(2) > cursors.get(1),
                "游标必须按分片递增，互不重叠");
    }

    @Test
    void checkpointCursorIsClampedToOwnStripe() {
        int threads = 4;
        long stripe1Start = ((1L * STATE_COUNT) / threads) << LOW_BITS;
        long stripe1Stop = ((2L * STATE_COUNT) / threads) << LOW_BITS;
        long stripe2Start = ((2L * STATE_COUNT) / threads) << LOW_BITS;

        List<SearchCheckpoint.Stripe> stripes = new ArrayList<>();
        stripes.add(new SearchCheckpoint.Stripe(((0L * STATE_COUNT) / threads) << LOW_BITS, List.of()));
        stripes.add(new SearchCheckpoint.Stripe(stripe1Start + 4096L, List.of())); // 分片内，正常恢复
        stripes.add(new SearchCheckpoint.Stripe(0L, List.of()));                   // 落后于起点，clamp 到 start
        stripes.add(new SearchCheckpoint.Stripe((STATE_COUNT << LOW_BITS) + 4096L, List.of())); // 越界(超过 2^48)，clamp 到 stop
        SearchCheckpoint.Snapshot snap = SearchCheckpoint.create(
                SearchCheckpoint.KIND_BEDROCK, "digest", STATE_COUNT << LOW_BITS, stripes);

        java.util.concurrent.atomic.AtomicLongArray cursors = BedrockSolver.initialCursors(threads, snap);
        assertEquals(stripe1Start + 4096L, cursors.get(1), "分片内游标应原样恢复");
        assertEquals(stripe2Start, cursors.get(2), "落后游标应前进到本分片起点");
        assertEquals(((4L * STATE_COUNT) / threads) << LOW_BITS, cursors.get(3), "越界游标应夹到本分片终点");
    }

    @Test
    void fewerSavedStripesThanThreadsAreHandled() {
        int threads = 4;
        SearchCheckpoint.Snapshot snap = SearchCheckpoint.create(
                SearchCheckpoint.KIND_BEDROCK, "digest", STATE_COUNT << LOW_BITS,
                List.of(new SearchCheckpoint.Stripe(123L, List.of()))); // 仅 1 个 stripe
        java.util.concurrent.atomic.AtomicLongArray cursors = BedrockSolver.initialCursors(threads, snap);
        // 第 0 个 stripe 的 123 < start(=0)，clamp 到 max(start,123)=123；其余用各自起点。
        assertEquals(123L, cursors.get(0));
        assertEquals(((1L * STATE_COUNT) / threads) << LOW_BITS, cursors.get(1));
        assertEquals(((3L * STATE_COUNT) / threads) << LOW_BITS, cursors.get(3));
    }
}
