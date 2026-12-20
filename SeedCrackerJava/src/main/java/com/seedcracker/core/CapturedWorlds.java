package com.seedcracker.core;

import java.util.ArrayList;
import java.util.List;

public final class CapturedWorlds {
    private CapturedWorlds() {}

    public static CapturedWorld withStructures(CapturedWorld source, List<StructureObservation> observations) {
        if (source == null) throw new IllegalArgumentException("source 不能为空");
        List<CapturedWorld.StructureInput> inputs = new ArrayList<>();
        if (observations != null) {
            for (StructureObservation obs : observations) {
                if (obs == null || obs.kind() == null) continue;
                inputs.add(new CapturedWorld.StructureInput(obs.kind(), obs.chunkX(), obs.chunkZ(),
                        obs.origin(), obs.pieceCount(), obs.bbCentroidChunkX(), obs.bbCentroidChunkZ()));
            }
        }
        return new CapturedWorld(source.mcVersion(), source.seeds(), source.bedrockBlocks(),
                List.copyOf(inputs), source.pillarSeed());
    }

    /** 用扫描到的基岩样本替换捕捉数据里的 bedrock_blocks（结构等其它字段保持不变）。 */
    public static CapturedWorld withBedrock(CapturedWorld source, List<BedrockSolver.Block> blocks) {
        if (source == null) throw new IllegalArgumentException("source 不能为空");
        List<CapturedWorld.BedrockBlock> out = new ArrayList<>();
        if (blocks != null) {
            for (BedrockSolver.Block block : blocks) {
                out.add(new CapturedWorld.BedrockBlock(block.x(), block.y(), block.z(),
                        block.bedrock() ? "minecraft:bedrock" : "minecraft:air"));
            }
        }
        return new CapturedWorld(source.mcVersion(), source.seeds(), List.copyOf(out),
                source.structures(), source.pillarSeed());
    }
}
