package com.seedcracker.core;

public record PathReadiness(CrackPath path, boolean ready, String reason) {}
