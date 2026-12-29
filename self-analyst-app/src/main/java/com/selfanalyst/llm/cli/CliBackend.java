package com.selfanalyst.llm.cli;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Strongly-typed built-in local AI CLI backends and syntax-level config validation.
 */
public enum CliBackend {
    CODEX("codex", "Codex CLI", "codex"),
    ANTIGRAVITY("antigravity", "Antigravity CLI", "agy"),
    CLAUDE("claude", "Claude Code CLI", "claude");

    public static final String DEFAULT_ID = "codex";

    private static final boolean WINDOWS = System.getProperty("os.name", "")
            .toLowerCase(Locale.ROOT).startsWith("win");
    private static final Pattern SAFE_MODEL_ID = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._:/@-]{0,255}$");
    private static final Set<String> FORBIDDEN_SHELLS = Set.of(
            "sh", "bash", "zsh", "dash", "ash", "ksh", "csh", "tcsh", "fish",
            "cmd", "powershell", "pwsh", "busybox", "wsl", "mshta", "wscript",
            "cscript", "env", "start", "rundll32", "regsvr32");
    private static final Set<String> FORBIDDEN_SCRIPT_EXTENSIONS = Set.of(
            ".bat", ".ps1", ".vbs", ".vbe", ".wsf", ".wsh", ".hta", ".scr",
            ".com", ".js", ".mjs", ".cjs");

    private final String id;
    private final String displayName;
    private final String defaultBinary;

    CliBackend(String id, String displayName, String defaultBinary) {
        this.id = id;
        this.displayName = displayName;
        this.defaultBinary = defaultBinary;
    }

    public String id() { return id; }

    public String displayName() { return displayName; }

    public String defaultBinary() { return defaultBinary; }

    public static Optional<CliBackend> find(String value) {
        if (value == null) return Optional.empty();
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        return Arrays.stream(values()).filter(b -> b.id.equals(normalized)).findFirst();
    }

    public static boolean isSupported(String value) {
        return find(value).isPresent();
    }

    public static CliBackend parse(String value) {
        return find(value).orElseThrow(() -> new IllegalArgumentException("Unsupported CLI backend"));
    }

    public static String normalizeId(String value) {
        return parse(value).id();
    }

    /**
     * Syntax-only validation for {@code llm.cli-command}: blank means auto-detect; non-blank must
     * be a local absolute non-shell executable path (never UNC, relative, shell, or arbitrary script).
     */
    public static String normalizeCommandOverride(String value) {
        return normalizeCommandOverride(value, WINDOWS);
    }

    public static String normalizeCommandOverride(String value, boolean windows) {
        if (value == null || value.isBlank()) return "";
        String trimmed = value.trim();
        if (trimmed.length() > 1024
                || trimmed.chars().anyMatch(c -> Character.isISOControl(c) || c == '\0')
                || (windows && trimmed.indexOf('"') >= 0)) {
            throw new IllegalArgumentException("Invalid CLI command path");
        }
        if (trimmed.startsWith("\\\\") || trimmed.startsWith("//")) {
            throw new IllegalArgumentException("UNC CLI command path is not allowed");
        }
        Path path;
        try {
            path = Path.of(trimmed);
        } catch (InvalidPathException invalid) {
            throw new IllegalArgumentException("Invalid CLI command path", invalid);
        }
        if (!path.isAbsolute() || (windows && path.getRoot() != null && path.getRoot().toString().startsWith("\\\\"))) {
            throw new IllegalArgumentException("CLI command path must be absolute");
        }
        Path fileNamePath = path.getFileName();
        if (fileNamePath == null) {
            throw new IllegalArgumentException("CLI command path must point to a file");
        }
        String fileName = fileNamePath.toString().toLowerCase(Locale.ROOT);
        for (String ext : FORBIDDEN_SCRIPT_EXTENSIONS) {
            if (fileName.endsWith(ext)) {
                throw new IllegalArgumentException("Script CLI command is not allowed");
            }
        }
        if (!windows && fileName.endsWith(".cmd")) {
            throw new IllegalArgumentException("Windows .cmd CLI command is not allowed on POSIX");
        }
        if (windows && !(fileName.endsWith(".exe") || fileName.endsWith(".cmd"))) {
            throw new IllegalArgumentException("Windows CLI command must be .exe or supported .cmd shim");
        }
        String stem = fileName.replaceFirst("\\.(exe|cmd|bat|ps1)$", "");
        if (FORBIDDEN_SHELLS.contains(stem)) {
            throw new IllegalArgumentException("General shell executable is not allowed");
        }
        return trimmed;
    }

    /**
     * Validates optional {@code llm.cli-model}. Blank means use CLI default model; non-blank
     * disallows leading hyphens, whitespace, and control characters to prevent CLI flag injection.
     */
    public static String normalizeModel(String value) {
        if (value == null || value.isBlank()) return "";
        String trimmed = value.trim();
        if (!SAFE_MODEL_ID.matcher(trimmed).matches()) {
            throw new IllegalArgumentException("Invalid CLI model id");
        }
        return trimmed;
    }

    public static boolean isForbiddenShellName(String fileName) {
        if (fileName == null || fileName.isBlank()) return true;
        String lower = fileName.toLowerCase(Locale.ROOT);
        String stem = lower.replaceFirst("\\.(exe|cmd|bat|ps1)$", "");
        return FORBIDDEN_SHELLS.contains(stem);
    }
}
