package com.seedcracker.core;

public enum SeedKind {
    RAW_WORLD_SEED,
    HASHED_SEED,
    STRUCTURE_SEED_48,
    UNKNOWN;

    public String displayName() {
        return switch (this) {
            case RAW_WORLD_SEED -> "原始世界种子";
            case HASHED_SEED -> "散列化种子";
            case STRUCTURE_SEED_48 -> "48 位结构种子";
            case UNKNOWN -> "未知";
        };
    }
}
