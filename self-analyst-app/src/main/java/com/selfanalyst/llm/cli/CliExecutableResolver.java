package com.selfanalyst.llm.cli;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Safely locates and validates a local executable for a built-in {@link CliBackend}.
 * Never launches a general shell ({@code cmd.exe}, {@code powershell}, {@code sh}, etc.).
 * On Windows, known npm {@code .cmd} shims are parsed read-only to launch their same-package
 * native {@code .exe} or {@code node.exe} + {@code .js} entrypoint directly via argv array.
 */
public final class CliExecutableResolver {
    private static final int MAX_SHIM_BYTES = 16 * 1024;
    private static final Pattern NPM_EXE_SHIM = Pattern.compile(
            "\"%dp0%\\\\(node_modules\\\\[^\"\\r\\n]+?\\.exe)\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern NPM_JS_SHIM = Pattern.compile(
            "\"%dp0%\\\\(node_modules\\\\[^\"\\r\\n]+?\\.(?:js|cjs|mjs))\"", Pattern.CASE_INSENSITIVE);

    public record ResolvedCommand(List<String> prefixArgs, Path displayPath, String source) {
        public ResolvedCommand {
            prefixArgs = List.copyOf(Objects.requireNonNull(prefixArgs, "prefixArgs"));
            displayPath = Objects.requireNonNull(displayPath, "displayPath");
            source = Objects.requireNonNull(source, "source");
            if (prefixArgs.isEmpty()) throw new IllegalArgumentException("prefixArgs must not be empty");
        }
    }

    private final boolean windows;
    private final Map<String, String> environment;
    private final List<Path> pathDirectories;

    public CliExecutableResolver() {
        this(isWindowsOs(), System.getenv());
    }

    public CliExecutableResolver(boolean windows, Map<String, String> environment) {
        this.windows = windows;
        this.environment = Map.copyOf(environment == null ? Map.of() : environment);
        this.pathDirectories = parsePathDirectories(this.environment, windows);
    }

    public ResolvedCommand resolve(CliBackend backend, String commandOverride) {
        Objects.requireNonNull(backend, "backend");
        String normalizedOverride;
        try {
            normalizedOverride = CliBackend.normalizeCommandOverride(commandOverride, windows);
        } catch (IllegalArgumentException invalid) {
            throw new CliException(CliException.Code.CLI_INVALID_COMMAND);
        }
        if (!normalizedOverride.isEmpty()) {
            Path path;
            try {
                path = Path.of(normalizedOverride);
            } catch (InvalidPathException invalid) {
                throw new CliException(CliException.Code.CLI_INVALID_COMMAND);
            }
            return resolveExplicit(backend, path, "override");
        }
        return autoDetect(backend);
    }

    private ResolvedCommand autoDetect(CliBackend backend) {
        List<Path> candidates = candidatePaths(backend);
        CliException.Code lastInvalid = null;
        for (Path candidate : candidates) {
            if (!Files.exists(candidate)) continue;
            try {
                return resolveExplicit(backend, candidate, "auto");
            } catch (CliException failure) {
                if (failure.code() == CliException.Code.CLI_INVALID_COMMAND) {
                    lastInvalid = failure.code();
                }
            }
        }
        throw new CliException(lastInvalid != null ? lastInvalid : CliException.Code.CLI_NOT_FOUND);
    }

    private List<Path> candidatePaths(CliBackend backend) {
        LinkedHashSet<Path> candidates = new LinkedHashSet<>();
        String bin = backend.defaultBinary();
        List<String> names = windows
                ? (backend == CliBackend.ANTIGRAVITY ? List.of(bin + ".exe") : List.of(bin + ".exe", bin + ".cmd"))
                : List.of(bin);
        for (Path dir : pathDirectories) {
            for (String name : names) {
                addQuietly(candidates, dir, name);
            }
        }
        if (windows) {
            String localAppData = envIgnoreCase("LOCALAPPDATA");
            String appData = envIgnoreCase("APPDATA");
            String userProfile = envIgnoreCase("USERPROFILE");
            switch (backend) {
                case ANTIGRAVITY -> {
                    addPath(candidates, localAppData, "agy", "bin", "agy.exe");
                    addPath(candidates, userProfile, ".local", "bin", "agy.exe");
                }
                case CODEX -> {
                    addPath(candidates, appData, "npm", "codex.exe");
                    addPath(candidates, appData, "npm", "codex.cmd");
                    addPath(candidates, userProfile, ".local", "bin", "codex.exe");
                }
                case CLAUDE -> {
                    addPath(candidates, userProfile, ".local", "bin", "claude.exe");
                    addPath(candidates, appData, "npm", "claude.exe");
                    addPath(candidates, appData, "npm", "claude.cmd");
                    addPath(candidates, localAppData, "Programs", "claude", "claude.exe");
                }
            }
        } else {
            String home = envIgnoreCase("HOME");
            addPath(candidates, home, ".local", "bin", bin);
            addPath(candidates, home, ".npm-global", "bin", bin);
            addQuietly(candidates, Path.of("/usr/local/bin"), bin);
            addQuietly(candidates, Path.of("/opt/homebrew/bin"), bin);
        }
        return List.copyOf(candidates);
    }

    private ResolvedCommand resolveExplicit(CliBackend backend, Path candidate, String source) {
        if (!localAbsolute(candidate, windows)) {
            throw new CliException(CliException.Code.CLI_INVALID_COMMAND);
        }
        if (!Files.exists(candidate)) {
            throw new CliException(CliException.Code.CLI_NOT_FOUND);
        }
        Path real;
        BasicFileAttributes attrs;
        try {
            real = candidate.toRealPath();
            if (!localAbsolute(real, windows)) {
                throw new CliException(CliException.Code.CLI_INVALID_COMMAND);
            }
            attrs = Files.readAttributes(real, BasicFileAttributes.class);
        } catch (IOException | SecurityException e) {
            throw new CliException(CliException.Code.CLI_NOT_FOUND);
        }
        if (!attrs.isRegularFile()) {
            throw new CliException(CliException.Code.CLI_INVALID_COMMAND);
        }
        checkNonShellFileName(candidate);
        checkNonShellFileName(real);

        String lower = real.getFileName().toString().toLowerCase(Locale.ROOT);
        if (windows && lower.endsWith(".cmd")) {
            if (backend == CliBackend.ANTIGRAVITY) {
                throw new CliException(CliException.Code.CLI_INVALID_COMMAND);
            }
            return unpackWindowsNpmShim(real, source);
        }
        if (windows) {
            if (!lower.endsWith(".exe") || !hasNativeBinaryHeader(real, true)) {
                throw new CliException(CliException.Code.CLI_INVALID_COMMAND);
            }
            return new ResolvedCommand(List.of(real.toString()), real, source);
        }
        if (!Files.isExecutable(real)) {
            throw new CliException(CliException.Code.CLI_INVALID_COMMAND);
        }
        if (hasNativeBinaryHeader(real, false)) {
            return new ResolvedCommand(List.of(real.toString()), real, source);
        }
        Path nodeInterpreter = parsePosixNodeShebang(real);
        if (nodeInterpreter != null) {
            return new ResolvedCommand(List.of(nodeInterpreter.toString(), real.toString()), real, source);
        }
        throw new CliException(CliException.Code.CLI_INVALID_COMMAND);
    }

    private ResolvedCommand unpackWindowsNpmShim(Path shimReal, String source) {
        String content;
        try {
            long size = Files.size(shimReal);
            if (size <= 0 || size > MAX_SHIM_BYTES) {
                throw new CliException(CliException.Code.CLI_INVALID_COMMAND);
            }
            content = Files.readString(shimReal, StandardCharsets.UTF_8);
        } catch (IOException | SecurityException e) {
            throw new CliException(CliException.Code.CLI_INVALID_COMMAND);
        }
        Path shimDir = shimReal.getParent();
        if (shimDir == null) throw new CliException(CliException.Code.CLI_INVALID_COMMAND);
        Path nodeModulesDir = shimDir.resolve("node_modules");
        Path nodeModulesReal;
        try {
            nodeModulesReal = nodeModulesDir.toRealPath();
        } catch (IOException | SecurityException e) {
            throw new CliException(CliException.Code.CLI_INVALID_COMMAND);
        }

        Matcher exeMatcher = NPM_EXE_SHIM.matcher(content);
        if (exeMatcher.find()) {
            Path target = resolveUnderDirectory(shimDir, nodeModulesReal, exeMatcher.group(1));
            checkNonShellFileName(target);
            if (!target.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".exe")
                    || !hasNativeBinaryHeader(target, true)) {
                throw new CliException(CliException.Code.CLI_INVALID_COMMAND);
            }
            return new ResolvedCommand(List.of(target.toString()), shimReal, source);
        }

        Matcher jsMatcher = NPM_JS_SHIM.matcher(content);
        if (jsMatcher.find()) {
            Path scriptTarget = resolveUnderDirectory(shimDir, nodeModulesReal, jsMatcher.group(1));
            Path nodeExe = resolveNodeExecutable(shimDir);
            return new ResolvedCommand(List.of(nodeExe.toString(), scriptTarget.toString()), shimReal, source);
        }

        throw new CliException(CliException.Code.CLI_INVALID_COMMAND);
    }

    private Path resolveUnderDirectory(Path baseDir, Path allowedRootReal, String relativePath) {
        if (relativePath == null || relativePath.contains("..") || relativePath.indexOf('\0') >= 0) {
            throw new CliException(CliException.Code.CLI_INVALID_COMMAND);
        }
        try {
            Path candidate = baseDir.resolve(relativePath.replace('\\', java.io.File.separatorChar)).normalize();
            Path targetReal = candidate.toRealPath();
            if (!targetReal.startsWith(allowedRootReal) || !Files.isRegularFile(targetReal)) {
                throw new CliException(CliException.Code.CLI_INVALID_COMMAND);
            }
            return targetReal;
        } catch (IOException | InvalidPathException | SecurityException e) {
            throw new CliException(CliException.Code.CLI_INVALID_COMMAND);
        }
    }

    private Path resolveNodeExecutable(Path preferredDir) {
        String nodeName = windows ? "node.exe" : "node";
        List<Path> candidates = new ArrayList<>();
        if (preferredDir != null) candidates.add(preferredDir.resolve(nodeName));
        for (Path dir : pathDirectories) {
            addQuietly(candidates, dir, nodeName);
        }
        if (windows) {
            String programFiles = envIgnoreCase("ProgramFiles");
            if (programFiles != null && !programFiles.isBlank()) {
                try { candidates.add(Path.of(programFiles, "nodejs", "node.exe")); } catch (InvalidPathException ignored) {}
            }
        } else {
            candidates.add(Path.of("/usr/local/bin/node"));
            candidates.add(Path.of("/usr/bin/node"));
            candidates.add(Path.of("/opt/homebrew/bin/node"));
        }
        for (Path candidate : candidates) {
            try {
                if (!Files.exists(candidate)) continue;
                Path real = candidate.toRealPath();
                if (!localAbsolute(real, windows) || !Files.isRegularFile(real)) continue;
                checkNonShellFileName(real);
                if (hasNativeBinaryHeader(real, windows) && (windows || Files.isExecutable(real))) {
                    return real;
                }
            } catch (IOException | SecurityException | CliException ignored) {
            }
        }
        throw new CliException(CliException.Code.CLI_NOT_FOUND);
    }

    private Path parsePosixNodeShebang(Path scriptReal) {
        try (var stream = Files.newInputStream(scriptReal)) {
            byte[] head = stream.readNBytes(256);
            String text = new String(head, StandardCharsets.UTF_8);
            int nl = text.indexOf('\n');
            String firstLine = (nl >= 0 ? text.substring(0, nl) : text).trim();
            if (!firstLine.startsWith("#!")) return null;
            String spec = firstLine.substring(2).trim();
            if (spec.equals("/usr/bin/env node") || spec.equals("/usr/bin/env -S node")
                    || spec.endsWith("/node")) {
                return resolveNodeExecutable(scriptReal.getParent());
            }
            return null;
        } catch (IOException | CliException ignored) {
            return null;
        }
    }

    private static void checkNonShellFileName(Path path) {
        Path fileName = path.getFileName();
        if (fileName == null || CliBackend.isForbiddenShellName(fileName.toString())) {
            throw new CliException(CliException.Code.CLI_INVALID_COMMAND);
        }
    }

    private static boolean hasNativeBinaryHeader(Path real, boolean windows) {
        try (var stream = Files.newInputStream(real)) {
            byte[] header = stream.readNBytes(4);
            if (header.length < 2) return false;
            if (windows) return header[0] == 'M' && header[1] == 'Z';
            if (header.length < 4) return false;
            return switch (ByteBuffer.wrap(header).getInt()) {
                case 0x7f454c46, 0xfeedface, 0xcefaedfe, 0xfeedfacf, 0xcffaedfe,
                     0xcafebabe, 0xbebafeca, 0xcafebabf, 0xbfbafeca -> true;
                default -> false;
            };
        } catch (IOException | SecurityException e) {
            return false;
        }
    }

    private static boolean localAbsolute(Path path, boolean windows) {
        return path != null && path.isAbsolute()
                && (!windows || (path.getRoot() != null && !path.getRoot().toString().startsWith("\\\\")));
    }

    private String envIgnoreCase(String key) {
        if (environment.containsKey(key)) return environment.get(key);
        for (var entry : environment.entrySet()) {
            if (entry.getKey().equalsIgnoreCase(key)) return entry.getValue();
        }
        return null;
    }

    private static List<Path> parsePathDirectories(Map<String, String> env, boolean windows) {
        String raw = null;
        for (var entry : env.entrySet()) {
            if ("PATH".equalsIgnoreCase(entry.getKey())) {
                raw = entry.getValue();
                break;
            }
        }
        if (raw == null || raw.isBlank()) return List.of();
        String sep = windows ? ";" : ":";
        List<Path> dirs = new ArrayList<>();
        for (String part : raw.split(Pattern.quote(sep))) {
            String trimmed = part.trim();
            if (trimmed.isEmpty()) continue;
            if (trimmed.startsWith("\"") && trimmed.endsWith("\"") && trimmed.length() >= 2) {
                trimmed = trimmed.substring(1, trimmed.length() - 1).trim();
            }
            if (trimmed.isEmpty()) continue;
            try {
                Path path = Path.of(trimmed);
                if (localAbsolute(path, windows)) dirs.add(path);
            } catch (InvalidPathException ignored) {
            }
        }
        return List.copyOf(dirs);
    }

    private static void addPath(java.util.Collection<Path> target, String root, String... more) {
        if (root == null || root.isBlank()) return;
        try {
            target.add(Path.of(root, more));
        } catch (InvalidPathException ignored) {
        }
    }

    private static void addQuietly(java.util.Collection<Path> target, Path dir, String child) {
        if (dir == null || child == null || child.isBlank()) return;
        try {
            target.add(dir.resolve(child));
        } catch (InvalidPathException ignored) {
        }
    }

    private static boolean isWindowsOs() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("win");
    }
}
