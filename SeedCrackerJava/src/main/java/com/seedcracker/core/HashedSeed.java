package com.seedcracker.core;

/** 完整 64 位散列化种子，不做掩码。 */
public record HashedSeed(long value) {
    public HashedSeed {
        // 保持原值
    }
}
