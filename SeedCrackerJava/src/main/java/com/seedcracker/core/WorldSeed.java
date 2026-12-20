package com.seedcracker.core;

/** 完整 64 位世界种子，不做掩码。 */
public record WorldSeed(long value) {
    public WorldSeed {
        // 保持原值
    }
}
