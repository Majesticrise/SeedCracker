package com.seedcracker.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class CrackPipeline {
    public static final double WANTED_REGULAR_BITS = 32.0;
    public static final double WANTED_LIFTING_BITS = 40.0;
    public static final int MIN_BEDROCK_BLOCKS = 4;

    private CrackPipeline() {}

    public record SeedBits(double declaredLifting, double effectiveLifting, double lowStageLifting, double regular) {}

    public record WorldSeedResult(long worldSeed, long structureSeed) {
        @Override public String toString() {
            return "世界种子=" + worldSeed + "（有符号 " + Long.toString(worldSeed)
                    + "，无符号 " + Long.toUnsignedString(worldSeed) + "），结构种子="
                    + structureSeed + "（有符号 " + Long.toString(structureSeed)
                    + "，无符号 " + Long.toUnsignedString(structureSeed) + "）";
        }
    }

    public static Long hashedSeedFrom(CapturedWorld world) {
        if (world == null || world.seeds() == null) return null;
        for (CapturedWorld.CapturedSeedJson seed : world.seeds()) {
            if (seed != null && (seed.source() == SeedSource.LOGIN_PACKET || seed.source() == SeedSource.RESPAWN_PACKET)) {
                return seed.valueAsLong();
            }
        }
        return null;
    }

    public static SeedBits computeBits(CapturedWorld world) {
        List<StructureObservation> observations = toObservations(world);
        String version = world == null ? null : world.mcVersion();
        double declared = LiftingSolver.declaredLiftingBits(observations, version);
        double effective = LiftingSolver.effectiveLiftingConstraintBits(observations, version);
        double lowStage = LiftingSolver.lowStageLiftingBits(observations, version);
        return new SeedBits(declared, effective, lowStage, 0.0);
    }

    public static PathReadiness readiness(CrackPath path, CapturedWorld world, SeedBits bits) {
        return readiness(path, world, bits, null);
    }

    public static PathReadiness readiness(CrackPath path, CapturedWorld world, SeedBits bits, Long knownHashedSeed) {
        int bedrockCount = countBedrock(world);
        boolean hasPillar = world != null && world.pillarSeed() != null;
        Long hashed = knownHashedSeed != null ? knownHashedSeed : hashedSeedFrom(world);
        return switch (path) {
            case BEDROCK -> bedrockCount >= MIN_BEDROCK_BLOCKS
                    ? new PathReadiness(path, true, "有 " + bedrockCount + " 个基岩观测数据")
                    : new PathReadiness(path, false, "需要至少 " + MIN_BEDROCK_BLOCKS
                            + " 个基岩观测，当前 " + bedrockCount + " 个");
            case LIFTING -> {
                if (bits.effectiveLifting() <= 0.0) {
                    yield new PathReadiness(path, false, "没有有效的 lifting 约束（当前观测可能只有掠夺者前哨站）");
                }
                if (bits.effectiveLifting() < WANTED_LIFTING_BITS) {
                    yield new PathReadiness(path, false, String.format(Locale.ROOT,
                            "有效 lifting 约束位 %.2f < 40", bits.effectiveLifting()));
                }
                if (bits.lowStageLifting() < WANTED_LIFTING_BITS) {
                    yield new PathReadiness(path, true, String.format(Locale.ROOT,
                            "有效 lifting 约束位 %.2f >= 40；低阶段可用位 %.2f < 40，无法低阶段加速，将退化为高位全空间扫描",
                            bits.effectiveLifting(), bits.lowStageLifting()));
                }
                yield new PathReadiness(path, true, String.format(Locale.ROOT,
                        "有效 lifting 约束位 %.2f >= 40，低阶段可用位 %.2f >= 40",
                        bits.effectiveLifting(), bits.lowStageLifting()));
            }
            case TRADITIONAL_STRUCTURES -> new PathReadiness(path, false,
                    String.format(Locale.ROOT, "传统结构破解尚未实现/接入（pillar=%s，普通信息位=%.2f）",
                            hasPillar, bits.regular()));
            case HASHED_SEED -> hashed != null
                    ? new PathReadiness(path, true, "已有散列化种子，可用于结构种子到世界种子的过滤")
                    : new PathReadiness(path, false, "缺少 LOGIN_PACKET/RESPAWN_PACKET 或世界文件夹散列种子");
            case BIOME_FALLBACK -> new PathReadiness(path, false, "生物群系兜底尚未实现");
        };
    }

    public static List<WorldSeedResult> recoverWorldSeeds(List<Long> structureSeeds, long hashedSeed) {
        if (structureSeeds == null || structureSeeds.isEmpty()) {
            throw new IllegalArgumentException("没有结构种子候选");
        }
        List<WorldSeedResult> out = new ArrayList<>();
        for (long structureSeed : structureSeeds) {
            for (long worldSeed : HashedSeeds.fromHash(structureSeed, hashedSeed)) {
                out.add(new WorldSeedResult(worldSeed, structureSeed));
            }
        }
        return out;
    }

    public static List<StructureObservation> toObservations(CapturedWorld world) {
        List<StructureObservation> result = new ArrayList<>();
        if (world == null || world.structures() == null) return result;
        for (CapturedWorld.StructureInput input : world.structures()) {
            if (input == null || input.kind() == null) continue;
            result.add(new StructureObservation(input.kind(), input.chunkX(), input.chunkZ(),
                    input.origin(), input.pieceCount(), input.bbCentroidChunkX(), input.bbCentroidChunkZ()));
        }
        return result;
    }

    private static int countBedrock(CapturedWorld world) {
        if (world == null || world.bedrockBlocks() == null) return 0;
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (CapturedWorld.BedrockBlock block : world.bedrockBlocks()) {
            if (block != null && block.isBedrock()) seen.add(block.x() + ":" + block.y() + ":" + block.z());
        }
        return seen.size();
    }
}
