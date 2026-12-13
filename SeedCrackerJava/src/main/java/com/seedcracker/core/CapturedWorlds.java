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
}
