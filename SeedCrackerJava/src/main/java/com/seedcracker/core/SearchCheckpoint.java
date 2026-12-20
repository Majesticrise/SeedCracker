package com.seedcracker.core;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * A resumable snapshot of a long search, with a coarse file-level lock to discourage two
 * concurrent searches from overwriting the same checkpoint.
 */
public final class SearchCheckpoint {
    /** 3：lifting 改为按低位候选逆向枚举 d1，工作项含义与 v2 不同，旧断点必须拒绝。 */
    public static final String ALGORITHM_VERSION = "3";
    public static final String KIND_LIFTING = "LIFTING";
    public static final String KIND_BEDROCK = "BEDROCK";
    private static final java.util.Map<Path, Object> LOCKS = new java.util.concurrent.ConcurrentHashMap<>();

    public record Stripe(long cursor, List<Long> candidates) {}

    /** @param cursor next work unit to scan, in the stripe's own coordinate system. */
    public record Snapshot(String kind, String algorithmVersion, String problemDigest,
                           long totalWork, long createdAt, List<Stripe> stripes) {}

    public static final class CheckpointMismatchException extends IOException {
        public CheckpointMismatchException(String message) { super(message); }
    }

    private SearchCheckpoint() {}

    public static Object lockFor(Path file) {
        return LOCKS.computeIfAbsent(file == null ? Path.of("") : file.toAbsolutePath().normalize(), p -> new Object());
    }

    public static Snapshot create(String kind, String problemDigest, long totalWork, List<Stripe> stripes) {
        return new Snapshot(kind, ALGORITHM_VERSION, problemDigest, totalWork,
                System.currentTimeMillis(), List.copyOf(stripes));
    }

    /** Read a checkpoint. Returns empty when the file does not exist. */
    public static java.util.Optional<Snapshot> load(Path file, String expectedKind, String expectedDigest) throws IOException {
        if (file == null || !java.nio.file.Files.isRegularFile(file)) return java.util.Optional.empty();
        Snapshot snap = MAPPER.readValue(java.nio.file.Files.readAllBytes(file), Snapshot.class);
        if (snap == null) throw new CheckpointMismatchException("断点文件为空或格式错误：" + file);
        if (!ALGORITHM_VERSION.equals(snap.algorithmVersion())) {
            throw new CheckpointMismatchException("断点算法版本不匹配（文件=" + snap.algorithmVersion()
                    + "，当前=" + ALGORITHM_VERSION + "）");
        }
        if (!expectedKind.equals(snap.kind())) {
            throw new CheckpointMismatchException("断点类型不匹配（文件=" + snap.kind() + "，期望=" + expectedKind + "）");
        }
        if (!expectedDigest.equals(snap.problemDigest())) {
            throw new CheckpointMismatchException("断点对应的观测/样本已变化，不能续搜");
        }
        if (snap.stripes() == null) throw new CheckpointMismatchException("断点缺少分片进度");
        return java.util.Optional.of(snap);
    }

    /** Atomic write: temp file in the same directory, then move into place. */
    public static void save(Path file, Snapshot snapshot) throws IOException {
        if (file == null) return;
        Path parent = file.toAbsolutePath().getParent();
        if (parent != null) java.nio.file.Files.createDirectories(parent);
        Path tmp = java.nio.file.Files.createTempFile(parent == null ? Path.of(".") : parent, "checkpoint-", ".tmp");
        try {
            java.nio.file.Files.write(tmp, MAPPER.writeValueAsBytes(snapshot));
            try {
                java.nio.file.Files.move(tmp, file, java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException atomicFailure) {
                java.nio.file.Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            java.nio.file.Files.deleteIfExists(tmp);
        }
    }

    /**
     * Coarse problem digest usable by callers before a search starts: filtered observations +
     * version + includeEstimated. lowBits/lowCandidates are a deterministic function of these,
     * so hashing them again inside the solver is redundant; both paths must use this method.
     */
    public static String liftingProblemDigest(List<StructureObservation> observations, String version,
                                              boolean includeEstimated) {
        List<StructureObservation> filtered = new ArrayList<>();
        if (observations != null) {
            for (StructureObservation o : observations) {
                if (o == null || o.kind() == null) continue;
                if (!includeEstimated && o.origin() == StructureObservation.Origin.PROXY_ESTIMATE) continue;
                filtered.add(o);
            }
        }
        StringBuilder sb = new StringBuilder("LIFTING-PROBLEM|").append(version).append('|')
                .append(includeEstimated).append('|');
        filtered.stream()
                .map(o -> o.kind() + ":" + o.chunkX() + ":" + o.chunkZ() + ":" + o.origin()
                        + ":" + o.pieceCount() + ":" + o.bbCentroidChunkX() + ":" + o.bbCentroidChunkZ())
                .sorted().forEach(s -> sb.append(s).append(';'));
        return sha256(sb.toString());
    }

    /** Deterministic digest of a lifting problem: sorted observations + version + low candidates. */
    public static String liftingDigest(List<StructureObservation> observations, String version,
                                       int lowBits, long[] lowCandidates) {
        StringBuilder sb = new StringBuilder("LIFTING|").append(version).append('|').append(lowBits).append('|');
        if (observations != null) {
            observations.stream()
                    .filter(o -> o != null && o.kind() != null)
                    .map(o -> o.kind() + ":" + o.chunkX() + ":" + o.chunkZ() + ":" + o.origin()
                            + ":" + o.pieceCount() + ":" + o.bbCentroidChunkX() + ":" + o.bbCentroidChunkZ())
                    .sorted().forEach(s -> sb.append(s).append(';'));
        }
        sb.append('|');
        if (lowCandidates != null) for (long low : lowCandidates) sb.append(Long.toUnsignedString(low)).append(',');
        return sha256(sb.toString());
    }

    /** Deterministic digest of a bedrock problem: sorted samples + generation + output. */
    public static String bedrockDigest(List<BedrockSolver.Block> blocks,
                                       BedrockSolver.Generation generation,
                                       BedrockSolver.OutputMode output) {
        StringBuilder sb = new StringBuilder("BEDROCK|").append(generation).append('|').append(output).append('|');
        if (blocks != null) {
            blocks.stream()
                    .map(b -> b.x() + ":" + b.y() + ":" + b.z() + ":" + b.bedrock())
                    .sorted().forEach(s -> sb.append(s).append(';'));
        }
        return sha256(sb.toString());
    }

    /** Build one stripe per worker with an initial cursor; candidates start empty. */
    public static List<Stripe> freshStripes(int count, long initialCursor) {
        List<Stripe> stripes = new ArrayList<>(count);
        for (int i = 0; i < count; i++) stripes.add(new Stripe(initialCursor, List.of()));
        return List.copyOf(stripes);
    }

    /** Derive the default checkpoint file for a problem (no file chooser needed). */
    public static Path defaultFile(String kind, String digestPrefix) {
        return Path.of("seedcracker-checkpoints", kind.toLowerCase(java.util.Locale.ROOT)
                + "-" + digestPrefix.substring(0, Math.min(12, digestPrefix.length())) + ".json");
    }

    private static final com.fasterxml.jackson.databind.ObjectMapper MAPPER =
            new com.fasterxml.jackson.databind.ObjectMapper()
                    .enable(com.fasterxml.jackson.databind.SerializationFeature.INDENT_OUTPUT);

    private static String sha256(String text) {
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(hash);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
