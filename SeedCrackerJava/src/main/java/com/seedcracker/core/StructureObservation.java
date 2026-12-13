package com.seedcracker.core;

/**
 * 一条结构观测：结构类型 + 精确/估计的区块坐标 + 来源画像。
 *
 * <p>三参数旧构造器保留，JSON 捕捉入口与既有测试因此保持兼容；
 * MCA 扫描器会填入来源与 Children 几何信息。
 */
public record StructureObservation(
        StructureKind kind,
        int chunkX,
        int chunkZ,
        Origin origin,
        int pieceCount,
        Integer bbCentroidChunkX,
        Integer bbCentroidChunkZ,
        boolean synthesized
) {
    /** 坐标可信度。只有 PROXY_ESTIMATE 默认排除；PROXY_CENTER 按契约可用。 */
    public enum Origin { VANILLA_EXACT, PROXY_CENTER, PROXY_ESTIMATE, UNKNOWN }

    public StructureObservation(StructureKind kind, int chunkX, int chunkZ) {
        this(kind, chunkX, chunkZ, Origin.UNKNOWN, 0, null, null, false);
    }

    public StructureObservation(StructureKind kind, int chunkX, int chunkZ, Origin origin,
                                int pieceCount, Integer bbCentroidChunkX, Integer bbCentroidChunkZ) {
        this(kind, chunkX, chunkZ, origin, pieceCount, bbCentroidChunkX, bbCentroidChunkZ, false);
    }

    /** 去重与相等性只看“类型 + 坐标”，来源/几何信息不参与，保持旧行为。 */
    @Override
    public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof StructureObservation o)) return false;
        return chunkX == o.chunkX && chunkZ == o.chunkZ && kind == o.kind;
    }

    @Override
    public int hashCode() {
        int result = kind == null ? 0 : kind.hashCode();
        result = 31 * result + chunkX;
        result = 31 * result + chunkZ;
        return result;
    }

    @Override
    public String toString() {
        return "StructureObservation[kind=" + kind + ", chunkX=" + chunkX + ", chunkZ=" + chunkZ
                + ", origin=" + origin + ", pieces=" + pieceCount + ", synthesized=" + synthesized + "]";
    }
}
