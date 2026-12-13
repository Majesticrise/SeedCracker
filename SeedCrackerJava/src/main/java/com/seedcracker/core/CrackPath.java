package com.seedcracker.core;

public enum CrackPath {
    BEDROCK,
    LIFTING,
    TRADITIONAL_STRUCTURES,
    HASHED_SEED,
    BIOME_FALLBACK;

    public String displayName() {
        return switch (this) {
            case BEDROCK -> "基岩";
            case LIFTING -> "平移结构（lifting）";
            case TRADITIONAL_STRUCTURES -> "传统结构";
            case HASHED_SEED -> "散列种子";
            case BIOME_FALLBACK -> "生物群系兜底";
        };
    }
}
