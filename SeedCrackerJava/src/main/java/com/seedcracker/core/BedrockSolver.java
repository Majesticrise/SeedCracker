package com.seedcracker.core;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.function.LongConsumer;

/**
 * Port of Rust {@code layer.rs} / {@code lib.rs}: the layered bedrock filter tree followed by
 * floor/roof cross comparison, and a flat search over a supplied seed list.
 *
 * <p>The tree enumerates the high 36 bits of a 48-bit state ({@code 1<<36} low-bit blocks of
 * {@code 1<<12}). Each {@link Layer} uses cheap low-bit predicates to reject most branches before
 * descending; the final layer runs {@link CrossComparison}, which reverses {@code nextLong} twice
 * to reach world/structure seeds.</p>
 */
public final class BedrockSolver {
    public enum Generation { NORMAL, PAPER_1_18 }
    public enum OutputMode { WORLD_SEED, STRUCTURE_SEED }

    private static final int LOW_BITS = 12;
    private static final long STATE_COUNT = 1L << 36;
    private static final long CHUNK_SIZE = (1L << 12) * (1L << 25); // 2^37 states = 2^25 blocks

    private BedrockSolver() {}

    /** One bedrock observation: coordinates plus whether the block is bedrock or "other". */
    public record Block(int x, int y, int z, boolean bedrock) {}

    @FunctionalInterface
    public interface ProgressSink { void accept(long scanned, long total); }

    public record SearchRequest(List<Block> blocks, Generation generation, OutputMode output,
                                int threads, boolean stopAfterFirst, long maxResults,
                                AtomicBoolean cancelToken, AtomicLong progressCounter,
                                ProgressSink progressSink, Path checkpointFile) {
        public SearchRequest(List<Block> blocks, Generation generation, OutputMode output,
                             int threads, boolean stopAfterFirst, long maxResults) {
            this(blocks, generation, output, threads, stopAfterFirst, maxResults,
                    new AtomicBoolean(), new AtomicLong(), null, null);
        }

        public SearchRequest(List<Block> blocks, Generation generation, OutputMode output,
                             int threads, boolean stopAfterFirst, long maxResults,
                             AtomicBoolean cancelToken, AtomicLong progressCounter) {
            this(blocks, generation, output, threads, stopAfterFirst, maxResults,
                    cancelToken, progressCounter, null, null);
        }

        public SearchRequest(List<Block> blocks, Generation generation, OutputMode output,
                             int threads, boolean stopAfterFirst, long maxResults,
                             AtomicBoolean cancelToken, AtomicLong progressCounter,
                             ProgressSink progressSink) {
            this(blocks, generation, output, threads, stopAfterFirst, maxResults,
                    cancelToken, progressCounter, progressSink, null);
        }
    }

    public record SearchReport(List<Long> seeds, long scannedStates, long elapsedNanos, boolean cancelled) {
        public long elapsedMillis() { return elapsedNanos / 1_000_000L; }

        /** 已扫描状态数 / 耗时（秒）；耗时为 0 时返回 0。 */
        public double throughputPerSecond() {
            return elapsedNanos <= 0L ? 0.0 : scannedStates / (elapsedNanos / 1_000_000_000.0);
        }

        /** 按当前吞吐估算剩余时间；2^48 状态空间，无法估算时返回 -1。 */
        public long estimatedRemainingMillis() {
            double throughput = throughputPerSecond();
            if (throughput <= 0.0) return -1L;
            long remaining = STATE_COUNT - scannedStates;
            if (remaining <= 0L) return 0L;
            return (long) (remaining / throughput * 1000.0);
        }
    }

    /** Estimate surviving seeds for a set of blocks (Rust {@code estimate_result_amount}). */
    public static long estimateResultAmount(List<Block> blocks) {
        List<BlockFilter> filters = new ArrayList<>();
        for (Block b : blocks) filters.add(blockFilter(b, Generation.NORMAL));
        return BlockFilter.filterPower(filters);
    }

    private static BlockFilter blockFilter(Block b, Generation mode) {
        BlockFilter.Kind kind = b.bedrock() ? BlockFilter.Kind.BEDROCK : BlockFilter.Kind.OTHER;
        BlockFilter.Generation gen = mode == Generation.PAPER_1_18
                ? BlockFilter.Generation.PAPER_1_18 : BlockFilter.Generation.NORMAL;
        return new BlockFilter(b.x(), b.y(), b.z(), kind, gen);
    }

    /**
     * Full tree search. Enumerates the entire 2^48 state space in parallel and emits recovered
     * seeds to {@code sink}. Cancellation is checked between chunks.
     */
    public static SearchReport search(SearchRequest request, LongConsumer sink) {
        long started = System.nanoTime();
        AtomicBoolean cancel = request.cancelToken() == null ? new AtomicBoolean() : request.cancelToken();
        AtomicLong progress = request.progressCounter() == null ? new AtomicLong() : request.progressCounter();
        ProgressSink progressSink = request.progressSink();
        AtomicLong lastProgressNanos = new AtomicLong(System.nanoTime());
        long effectiveMaxResults = (request.stopAfterFirst() && request.maxResults() > 0 && request.maxResults() != 1)
                ? 1L : request.maxResults();
        Path checkpointFile = request.checkpointFile();
        int threads = request.threads() <= 0 ? Math.max(1, Runtime.getRuntime().availableProcessors())
                : Math.min(32, request.threads());
        String digest = checkpointFile == null ? null : SearchCheckpoint.bedrockDigest(
                request.blocks(), request.generation(), request.output());
        // Candidate seeds discovered before the last checkpoint, to avoid re-emitting them.
        Set<Long> restoredSeeds = java.util.concurrent.ConcurrentHashMap.newKeySet();
        SearchCheckpoint.Snapshot saved = null;
        if (checkpointFile != null) {
            try {
                saved = SearchCheckpoint.load(checkpointFile, SearchCheckpoint.KIND_BEDROCK, digest).orElse(null);
            } catch (Exception e) {
                throw new IllegalStateException("读取基岩断点失败：" + e.getMessage(), e);
            }
        }
        // 关键：无断点时也必须按 [start,end) 给每个 stripe 设置正确起点。
        // 若留全 0，所有线程都会从 state=0 重扫到各自 stop，扫描量变成 (T+1)/2 × 2^48，
        // 进度按 2^48 计会提前到 100% 而线程远未结束。
        AtomicLongArray cursors = initialCursors(threads, saved);
        if (saved != null) {
            int n = Math.min(threads, saved.stripes().size());
            for (int t = 0; t < n; t++) restoredSeeds.addAll(saved.stripes().get(t).candidates());
        }
        Set<Long> allSeeds = java.util.Collections.newSetFromMap(new ConcurrentHashMap<Long, Boolean>());
        allSeeds.addAll(restoredSeeds);
        final AtomicLongArray finalCursors = cursors;
        Layer tree = createTree(request.blocks(), request.generation(), request.output(), cancel, effectiveMaxResults,
                seed -> { if (allSeeds.add(seed)) sink.accept(seed); });
        // 续搜时把恢复的候选也 emit 给调用方（GUI 依赖 sink 收集结果），后续重复发现会被去重跳过。
        for (long restored : restoredSeeds) sink.accept(restored);
        long[] scanned = new long[threads];
        Thread[] workers = new Thread[threads];
        AtomicBoolean checkpointStop = new AtomicBoolean(false);
        Thread saverThread = null;
        if (checkpointFile != null) {
            saverThread = new Thread(() -> {
                long lastWrite = 0L;
                while (!checkpointStop.get()) {
                    try { Thread.sleep(200); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
                    long now = System.nanoTime();
                    if (lastWrite == 0L || now - lastWrite >= 5_000_000_000L) {
                        saveBedrockCheckpoint(checkpointFile, digest, threads, finalCursors, allSeeds);
                        lastWrite = now;
                    }
                }
                saveBedrockCheckpoint(checkpointFile, digest, threads, finalCursors, allSeeds);
            }, "bedrock-checkpoint-saver");
            saverThread.setDaemon(true);
            saverThread.start();
        }
        for (int t = 0; t < threads; t++) {
            final int idx = t;
            long end = ((t + 1) * STATE_COUNT) / threads;
            workers[t] = new Thread(() -> {
                long cursor = finalCursors.get(idx);
                long stop = end << LOW_BITS;
                while (cursor < stop && !cancel.get()) {
                    long chunkEnd = Math.min(cursor + CHUNK_SIZE, stop);
                    for (long state = cursor; state < chunkEnd; state += 1L << LOW_BITS) {
                        if (cancel.get()) break;
                        tree.runChecks(state);
                    }
                    scanned[idx] += chunkEnd - cursor;
                    long totalProgress = progress.addAndGet(chunkEnd - cursor);
                    if (progressSink != null) {
                        long now = System.nanoTime();
                        long previous = lastProgressNanos.get();
                        if (now - previous >= 100_000_000L && lastProgressNanos.compareAndSet(previous, now)) {
                            progressSink.accept(totalProgress, STATE_COUNT << LOW_BITS);
                        }
                    }
                    cursor = chunkEnd;
                    finalCursors.set(idx, cursor); // checkpoint 游标（state 单位）随进度前移
                }
            }, "bedrock-stripe-" + t);
            workers[t].start();
        }
        for (Thread worker : workers) {
            try { worker.join(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); cancel.set(true); }
        }
        if (saverThread != null) {
            checkpointStop.set(true);
            try { saverThread.join(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
        // 正常扫描完成则清理断点；被取消时保留最终快照供下次续搜。
        if (checkpointFile != null && !cancel.get()) {
            try { Files.deleteIfExists(checkpointFile); }
            catch (Exception e) { /* 清理失败不影响结果 */ }
        }
        long total = 0;
        for (long n : scanned) total += n;
        return new SearchReport(List.copyOf(allSeeds), total, System.nanoTime() - started, cancel.get());
    }

    /**
     * 初始化每个 stripe 的起始游标（state 单位）：无断点为 [start,end) 的 start<<LOW_BITS；
     * 有断点则取 max(本分片起点, 快照游标)，保证只前进不回退、且不越出自己的分片。
     */
    static AtomicLongArray initialCursors(int threads, SearchCheckpoint.Snapshot saved) {
        AtomicLongArray cursors = new AtomicLongArray(threads);
        int n = saved == null || saved.stripes() == null ? 0 : Math.min(threads, saved.stripes().size());
        for (int t = 0; t < threads; t++) {
            long start = ((t * (long) STATE_COUNT) / threads) << LOW_BITS;
            long cursor = start;
            if (t < n) {
                long savedCursor = saved.stripes().get(t).cursor();
                long stop = (((t + 1) * (long) STATE_COUNT) / threads) << LOW_BITS;
                cursor = Math.max(start, Math.min(savedCursor, stop));
            }
            cursors.set(t, cursor);
        }
        return cursors;
    }

    /** 保存基岩断点快照：每个 stripe 记录当前游标（state 单位）与已发现的候选。 */
    private static void saveBedrockCheckpoint(Path file, String digest, int threads,
                                              AtomicLongArray cursors, Set<Long> seeds) {
        List<SearchCheckpoint.Stripe> stripes = new ArrayList<>(threads);
        for (int t = 0; t < threads; t++) {
            stripes.add(new SearchCheckpoint.Stripe(cursors.get(t), List.copyOf(seeds)));
        }
        try {
            SearchCheckpoint.save(file, SearchCheckpoint.create(
                    SearchCheckpoint.KIND_BEDROCK, digest, STATE_COUNT << LOW_BITS, stripes));
        } catch (Exception e) {
            // 保存失败不应中断搜索；下次从最近一次成功的快照续搜。
        }
    }

    /**
     * Run the full filter tree at a single 48-bit state. Mirrors the Rust {@code test_filter_tree}
     * probe ({@code layers.run_checks(ROOF_SEED & 0xFFFF_FFFF_F000)}) without scanning the whole
     * space; useful for deterministic end-to-end verification of the tree + cross comparison.
     */
    public static void searchSingleState(long state, List<Block> blocks, Generation mode,
                                         OutputMode output, LongConsumer sink) {
        Layer tree = createTree(blocks, mode, output, new AtomicBoolean(), Long.MAX_VALUE, sink);
        tree.runChecks(state);
    }

    /** Flat search over an explicit list of seeds (Rust {@code search_bedrock_pattern_with_list}). */
    public static SearchReport searchSeedList(List<Block> blocks, List<Long> seeds, Generation mode, LongConsumer sink) {
        long started = System.nanoTime();
        List<BlockFilter.CheckObject> roof = new ArrayList<>();
        List<BlockFilter.CheckObject> floor = new ArrayList<>();
        for (Block b : blocks) {
            BlockFilter.CheckObject check = blockFilter(b, mode).createCheck(0);
            if (b.y() > 5) roof.add(check); else floor.add(check);
        }
        long scanned = 0;
        for (long seed : seeds) {
            long init = BedrockMath.nextLong(seed);
            long roofSeed = BedrockMath.roofSeed(init);
            long floorSeed = BedrockMath.floorSeed(init);
            if (passesAll(roofSeed, roof) && passesAll(floorSeed, floor)) sink.accept(seed);
            scanned++;
        }
        return new SearchReport(List.of(), scanned, System.nanoTime() - started, false);
    }

    private static boolean passesAll(long state, List<BlockFilter.CheckObject> checks) {
        for (BlockFilter.CheckObject check : checks) if (check.check(state)) return false;
        return true;
    }

    private static Layer createTree(List<Block> blocks, Generation mode, OutputMode output,
                                    AtomicBoolean cancel, long maxResults, LongConsumer sink) {
        List<BlockFilter> floor = new ArrayList<>();
        List<BlockFilter> roof = new ArrayList<>();
        for (Block b : blocks) {
            BlockFilter filter = blockFilter(b, mode);
            if (b.y() < 64) floor.add(filter); else roof.add(filter);
        }
        long floorPower = BlockFilter.filterPower(floor);
        long roofPower = BlockFilter.filterPower(roof);
        boolean floorPrimary = Long.compareUnsigned(floorPower, roofPower) < 0;
        List<BlockFilter> primary = floorPrimary ? floor : roof;
        List<BlockFilter> secondary = floorPrimary ? roof : floor;

        List<Layer> layers = new ArrayList<>();
        for (int bits = 12; bits >= 0; bits--) {
            // Rust collects (discarded_seeds, &mut filter) pairs, sorts ascending, then calls
            // create_check on each. Each filter is advanced once per layer, in sorted order.
            List<Integer> order = new ArrayList<>();
            List<Double> discarded = new ArrayList<>();
            for (int i = 0; i < primary.size(); i++) {
                order.add(i);
                discarded.add(primary.get(i).discardedSeeds(bits));
            }
            order.sort(Comparator.comparingDouble(i -> {
                double d = discarded.get(i);
                return d > 0.0 ? d : Double.MAX_VALUE; // Rust keeps zero-discard filters at the end
            }));
            List<BlockFilter.CheckObject> checks = new ArrayList<>();
            for (int i : order) {
                if (discarded.get(i) > 0.0) checks.add(primary.get(i).createCheck(bits));
            }
            layers.add(new Layer(bits, checks));
        }
        // Final operation: cross comparison with the other surface.
        CrossComparison cross = new CrossComparison(secondary, floorPrimary, output, cancel, maxResults, sink);
        layers.get(layers.size() - 1).next = Operation.cross(cross);
        for (int i = layers.size() - 2; i >= 0; i--) layers.get(i).next = Operation.layer(layers.get(i + 1));
        return layers.get(0);
    }

    private sealed interface Operation permits LayerOp, CrossOp, NoneOp {
        static Operation layer(Layer layer) { return new LayerOp(layer); }
        static Operation cross(CrossComparison cross) { return new CrossOp(cross); }
    }
    private record LayerOp(Layer layer) implements Operation {}
    private record CrossOp(CrossComparison cross) implements Operation {}
    private record NoneOp() implements Operation {}

    private static final class Layer {
        private final List<BlockFilter.CheckObject[]> groups;
        private final long split;
        private Operation next = new NoneOp();

        Layer(int bits, List<BlockFilter.CheckObject> checks) {
            this.split = 1L << Math.max(0, bits - 1);
            this.groups = new ArrayList<>();
            for (int i = 0; i < checks.size(); i += 8) {
                BlockFilter.CheckObject[] group = new BlockFilter.CheckObject[8];
                for (int j = 0; j < 8; j++) {
                    group[j] = i + j < checks.size() ? checks.get(i + j) : new BlockFilter.CheckObject();
                }
                groups.add(group);
            }
        }

        void runChecks(long upperBits) {
            for (BlockFilter.CheckObject[] group : groups) {
                boolean any = false;
                for (BlockFilter.CheckObject check : group) {
                    if (check.check(upperBits)) { any = true; break; }
                }
                if (any) return; // one rejecting filter prunes the whole branch
            }
            Operation op = next;
            if (op instanceof LayerOp lo) {
                lo.layer().runChecks(upperBits);
                lo.layer().runChecks(upperBits + split);
            } else if (op instanceof CrossOp co) {
                co.cross().run(upperBits);
            }
        }
    }

    private static final class CrossComparison {
        private final List<BlockFilter.CheckObject> checks;
        private final long primaryHash;
        private final long secondaryHash;
        private final OutputMode output;
        private final AtomicBoolean cancel;
        private final long maxResults;
        private final LongConsumer sink;
        private final AtomicLong emitted = new AtomicLong();

        CrossComparison(List<BlockFilter> blocks, boolean floorPrimary, OutputMode output,
                        AtomicBoolean cancel, long maxResults, LongConsumer sink) {
            List<BlockFilter.CheckObject> list = new ArrayList<>();
            for (BlockFilter b : blocks) list.add(b.createCheck(0));
            this.checks = list;
            this.primaryHash = floorPrimary ? BedrockMath.FLOOR_HASH : BedrockMath.ROOF_HASH;
            this.secondaryHash = floorPrimary ? BedrockMath.ROOF_HASH : BedrockMath.FLOOR_HASH;
            this.output = output;
            this.cancel = cancel;
            this.maxResults = maxResults;
            this.sink = sink;
        }

        void run(long seed) {
            for (long prev : BedrockMath.reverseNextLong(seed)) {
                if (cancel.get()) return;
                long bedrockSeed = prev ^ primaryHash;
                // Filter with blocks from the other surface.
                long secondaryState = BedrockMath.nextLong(bedrockSeed ^ secondaryHash);
                if (!passesAll(secondaryState, checks)) continue;
                for (long structureSeed : BedrockMath.reverseNextLong(bedrockSeed)) {
                    if (cancel.get()) return;
                    if (output == OutputMode.STRUCTURE_SEED) {
                        emit(structureSeed);
                    } else {
                        // Rust: for each previous LCG state whose nextLong() is structureSeed,
                        // emit nextLong(prevSeed) as the full 64-bit world seed.
                        for (long prevSeed : BedrockMath.reverseNextLong(structureSeed)) {
                            emit(BedrockMath.nextLong(prevSeed));
                        }
                    }
                }
            }
        }

        private void emit(long seed) {
            if (maxResults > 0 && emitted.get() >= maxResults) return;
            emitted.incrementAndGet();
            sink.accept(seed);
        }
    }
}
