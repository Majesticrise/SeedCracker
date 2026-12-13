package com.seedcracker.core;

public enum SeedSource {
    LOGIN_PACKET,
    RESPAWN_PACKET,
    BEDROCK_CRACKER,
    STRUCTURE_CRACKER,
    WORLD_FOLDER,
    USER_INPUT,
    UNKNOWN;

    public String displayName() {
        return switch (this) {
            case LOGIN_PACKET -> "登录包";
            case RESPAWN_PACKET -> "重生包";
            case BEDROCK_CRACKER -> "基岩破解器";
            case STRUCTURE_CRACKER -> "结构破解器";
            case WORLD_FOLDER -> "世界文件夹";
            case USER_INPUT -> "用户输入";
            case UNKNOWN -> "未知";
        };
    }
}
