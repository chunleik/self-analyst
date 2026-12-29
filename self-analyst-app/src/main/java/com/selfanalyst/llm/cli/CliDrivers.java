package com.selfanalyst.llm.cli;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/** Registry of built-in strongly-typed CLI drivers. */
public final class CliDrivers {
    private static final Map<CliBackend, CliDriver> BY_BACKEND = new EnumMap<>(CliBackend.class);

    static {
        register(new CodexCliDriver());
        register(new AntigravityCliDriver());
        register(new ClaudeCliDriver());
    }

    private CliDrivers() {}

    private static void register(CliDriver driver) {
        BY_BACKEND.put(driver.backend(), driver);
    }

    public static CliDriver forBackend(CliBackend backend) {
        CliDriver driver = BY_BACKEND.get(backend);
        if (driver == null) throw new IllegalArgumentException("Unsupported CLI backend");
        return driver;
    }

    public static CliDriver forId(String backendId) {
        return forBackend(CliBackend.parse(backendId));
    }

    public static List<CliDriver> all() {
        return List.of(
                forBackend(CliBackend.CODEX),
                forBackend(CliBackend.ANTIGRAVITY),
                forBackend(CliBackend.CLAUDE));
    }
}
