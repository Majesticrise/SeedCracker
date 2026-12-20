package com.seedcracker.core;

/** 48 位结构种子：构造时只保留低 48 位。 */
public record StructureSeed48(long value) {
    public StructureSeed48 {
        value &= (1L << 48) - 1;
    }

    @Override public String toString() {
        return "StructureSeed48[value=" + value
                + "（有符号 " + Long.toString(value)
                + "，无符号 " + Long.toUnsignedString(value) + "）]";
    }
}
