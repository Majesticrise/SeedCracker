package com.seedcracker.core;

import java.util.Locale;

public final class CoreException extends RuntimeException {
    public CoreException(String message) { super(message); }
    public CoreException(String message, Throwable cause) { super(message, cause); }

    public static CoreException unknownVersion(String version) {
        return new CoreException("未知的 Minecraft 版本：" + version);
    }

    /** @deprecated use {@link #notEnoughDeclaredOrEffectiveBits(double, double, double)}. */
    @Deprecated
    public static CoreException notEnoughLiftingBits(double have, double required) {
        return new CoreException(String.format(Locale.ROOT,
                "lifting 信息位不足：%.2f / %.2f", have, required));
    }

    public static CoreException notEnoughDeclaredOrEffectiveBits(double declared, double effective,
                                                                  double required) {
        return new CoreException(String.format(Locale.ROOT,
                "lifting 准入失败：声明位 %.2f、有效约束位 %.2f，二者需分别 >= %.2f"
                        + "（低阶段可用位不参与准入，只影响速度）",
                declared, effective, required));
    }

    public static CoreException invalidSeedValue(String value) {
        return new CoreException("无效的种子字符串：" + String.valueOf(value));
    }
}
