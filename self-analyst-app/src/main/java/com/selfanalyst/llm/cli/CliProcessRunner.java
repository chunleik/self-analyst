package com.selfanalyst.llm.cli;

import com.selfanalyst.config.ModelProxy;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Manages isolated CLI child processes: empty working sandbox creation/cleanup, UTF-8 stdin
 * delivery, bounded stdout line streaming, bounded stderr capture, proxy env sanitization,
 * and recursive descendant process-tree termination on cancel/timeout/close.
 */
public final class CliProcessRunner {
    public static final int MAX_LINE_BYTES = 2 * 1024 * 1024;
    public static final int MAX_STDOUT_BYTES = 32 * 1024 * 1024;
    public static final int MAX_STDERR_BYTES = 64 * 1024;

    private static final Set<String> PROXY_ENV_KEYS = Set.of(
            "HTTP_PROXY", "HTTPS_PROXY", "ALL_PROXY",
            "http_proxy", "https_proxy", "all_proxy");
    private static final Set<String> STRIPPED_SENSITIVE_KEYS = Set.of(
            "LLM_API_KEY", "EMBEDDING_API_KEY", "DESKTOP_TOKEN");

    public record RunResult(int exitCode, String boundedStderr) {}

    public interface CancelHandle {
        void cancel();
    }

    public static final class ExecutionContext implements AutoCloseable {
        private final Path sandboxDir;
        private final AtomicBoolean closed = new AtomicBoolean();
        private final AtomicBoolean cancelled = new AtomicBoolean();
        private final Set<ProcessHandle> descendants = ConcurrentHashMap.newKeySet();
        private volatile Process process;
        private volatile Thread reaper;

        ExecutionContext(Path sandboxDir) {
            this.sandboxDir = sandboxDir;
        }

        public Path sandboxDir() {
            return sandboxDir;
        }

        public boolean cancelled() {
            return cancelled.get();
        }

        public void cancel() {
            cancelled.set(true);
            killProcessTree();
        }

        void attach(Process launched) {
            this.process = launched;
            if (cancelled.get() || closed.get()) {
                killProcessTree();
                return;
            }
            this.reaper = Thread.ofVirtual().start(() -> watchDescendants(launched));
        }

        private void watchDescendants(Process launched) {
            try {
                while (!closed.get() && !cancelled.get() && launched.isAlive()) {
                    descendants.removeIf(child -> !child.isAlive());
                    launched.descendants().forEach(descendants::add);
                    Thread.sleep(25);
                }
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }

        void killProcessTree() {
            Process launched = process;
            if (launched == null) return;
            try {
                launched.descendants().forEach(descendants::add);
                descendants.forEach(CliProcessRunner::destroyForcibly);
                if (!descendants.isEmpty() && launched.isAlive()) {
                    try {
                        launched.waitFor(100, TimeUnit.MILLISECONDS);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                }
                launched.descendants().forEach(descendants::add);
            } catch (SecurityException | UnsupportedOperationException ignored) {
            } finally {
                destroyForcibly(launched.toHandle());
                descendants.forEach(CliProcessRunner::destroyForcibly);
                descendants.clear();
            }
        }

        @Override
        public void close() {
            if (!closed.compareAndSet(false, true)) return;
            killProcessTree();
            Thread r = reaper;
            if (r != null && r != Thread.currentThread()) r.interrupt();
            deleteDirectoryQuietly(sandboxDir);
        }
    }

    private final Path sandboxRoot;
    private final int maxLineBytes;
    private final int maxStdoutBytes;
    private final int maxStderrBytes;

    public CliProcessRunner(Path sandboxRoot) {
        this(sandboxRoot, MAX_LINE_BYTES, MAX_STDOUT_BYTES, MAX_STDERR_BYTES);
    }

    public CliProcessRunner(Path sandboxRoot, int maxLineBytes, int maxStdoutBytes, int maxStderrBytes) {
        this.sandboxRoot = Objects.requireNonNull(sandboxRoot, "sandboxRoot").toAbsolutePath().normalize();
        this.maxLineBytes = maxLineBytes;
        this.maxStdoutBytes = maxStdoutBytes;
        this.maxStderrBytes = maxStderrBytes;
    }

    public ExecutionContext createSandbox() {
        try {
            Files.createDirectories(sandboxRoot);
            Path dir = Files.createDirectory(sandboxRoot.resolve("run-" + UUID.randomUUID()));
            return new ExecutionContext(dir);
        } catch (IOException failure) {
            throw new CliException(CliException.Code.CLI_EXEC_FAILED);
        }
    }

    public static void cleanupStaleSandboxes(Path sandboxRoot) {
        if (sandboxRoot == null || !Files.isDirectory(sandboxRoot)) return;
        try (var entries = Files.list(sandboxRoot)) {
            entries.filter(p -> p.getFileName().toString().startsWith("run-"))
                    .forEach(CliProcessRunner::deleteDirectoryQuietly);
        } catch (IOException ignored) {
        }
    }

    public RunResult run(CliExecutableResolver.ResolvedCommand resolved,
                         List<String> extraArgs,
                         String stdinText,
                         String proxySetting,
                         Duration timeout,
                         ExecutionContext execution,
                         Consumer<String> onStdoutLine) {
        Objects.requireNonNull(resolved, "resolved");
        Objects.requireNonNull(execution, "execution");
        Objects.requireNonNull(timeout, "timeout");
        if (timeout.isZero() || timeout.isNegative()) {
            throw new CliException(CliException.Code.CLI_TIMEOUT);
        }

        List<String> argv = new ArrayList<>(resolved.prefixArgs());
        if (extraArgs != null) {
            for (String arg : extraArgs) {
                if (arg == null || arg.indexOf('\0') >= 0) {
                    throw new CliException(CliException.Code.CLI_INVALID_COMMAND);
                }
                argv.add(arg);
            }
        }

        ProcessBuilder builder = new ProcessBuilder(argv);
        builder.directory(execution.sandboxDir().toFile());
        applyEnvironment(builder.environment(), proxySetting);

        final Process launched;
        try {
            if (execution.cancelled()) throw new CliException(CliException.Code.CLI_CANCELLED);
            launched = builder.start();
            execution.attach(launched);
        } catch (IOException | SecurityException failure) {
            throw new CliException(CliException.Code.CLI_EXEC_FAILED);
        }

        AtomicBoolean timedOut = new AtomicBoolean();
        Thread watchdog = Thread.ofVirtual().start(() -> {
            try {
                if (!launched.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                    timedOut.set(true);
                    execution.killProcessTree();
                }
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        });

        ByteArrayOutputStream stderrBuffer = new ByteArrayOutputStream();
        Thread stderrReader = Thread.ofVirtual().start(() -> readBoundedStderr(launched.getErrorStream(), stderrBuffer));
        Thread stdinWriter = Thread.ofVirtual().start(() -> writeStdin(launched.getOutputStream(), stdinText));

        RuntimeException streamFailure = null;
        try {
            readStdoutLines(launched.getInputStream(), execution, onStdoutLine);
        } catch (RuntimeException failure) {
            streamFailure = failure;
            execution.killProcessTree();
        } finally {
            joinQuietly(stdinWriter, 1000);
            int exitCode = waitForExit(launched, execution);
            watchdog.interrupt();
            joinQuietly(stderrReader, 1000);
            String boundedStderr = stderrBuffer.toString(StandardCharsets.UTF_8);

            if (execution.cancelled()) {
                throw new CliException(CliException.Code.CLI_CANCELLED);
            }
            if (timedOut.get()) {
                throw new CliException(CliException.Code.CLI_TIMEOUT);
            }
            if (streamFailure != null) {
                throw streamFailure;
            }
            return new RunResult(exitCode, boundedStderr);
        }
    }

    static void applyEnvironment(Map<String, String> env, String proxySetting) {
        List<String> keysToRemove = new ArrayList<>();
        for (String key : env.keySet()) {
            String upper = key.toUpperCase(Locale.ROOT);
            if (STRIPPED_SENSITIVE_KEYS.contains(upper) || upper.startsWith("SELFANALYST_")) {
                keysToRemove.add(key);
            }
        }
        keysToRemove.forEach(env::remove);

        String normalizedProxy = ModelProxy.normalize(proxySetting);
        if (ModelProxy.DIRECT.equals(normalizedProxy)) {
            List<String> proxyKeys = new ArrayList<>();
            for (String key : env.keySet()) {
                if (PROXY_ENV_KEYS.contains(key) || PROXY_ENV_KEYS.contains(key.toUpperCase(Locale.ROOT))) {
                    proxyKeys.add(key);
                }
            }
            proxyKeys.forEach(env::remove);
        } else if (!ModelProxy.SYSTEM.equals(normalizedProxy)) {
            env.put("HTTP_PROXY", normalizedProxy);
            env.put("HTTPS_PROXY", normalizedProxy);
            env.put("http_proxy", normalizedProxy);
            env.put("https_proxy", normalizedProxy);
            String mergedNoProxy = mergeLoopbackNoProxy(env.getOrDefault("NO_PROXY", env.get("no_proxy")));
            env.put("NO_PROXY", mergedNoProxy);
            env.put("no_proxy", mergedNoProxy);
        }
    }

    private static String mergeLoopbackNoProxy(String existing) {
        List<String> items = new ArrayList<>();
        if (existing != null && !existing.isBlank()) {
            for (String part : existing.split(",")) {
                String trimmed = part.trim();
                if (!trimmed.isEmpty() && items.stream().noneMatch(i -> i.equalsIgnoreCase(trimmed))) {
                    items.add(trimmed);
                }
            }
        }
        for (String loopback : List.of("localhost", "127.0.0.1", "::1")) {
            if (items.stream().noneMatch(i -> i.equalsIgnoreCase(loopback))) {
                items.add(loopback);
            }
        }
        return String.join(",", items);
    }

    private static void writeStdin(OutputStream out, String stdinText) {
        try (OutputStream stream = out) {
            if (stdinText != null && !stdinText.isEmpty()) {
                stream.write(stdinText.getBytes(StandardCharsets.UTF_8));
                stream.flush();
            }
        } catch (IOException ignored) {
            // Child may exit early before consuming all stdin; exit status / stdout handles failure.
        }
    }

    private void readBoundedStderr(InputStream errorStream, ByteArrayOutputStream target) {
        try (InputStream in = errorStream) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) != -1) {
                int remaining = maxStderrBytes - target.size();
                if (remaining > 0) {
                    target.write(buf, 0, Math.min(n, remaining));
                }
            }
        } catch (IOException ignored) {
        }
    }

    private void readStdoutLines(InputStream stdout, ExecutionContext execution, Consumer<String> onLine) {
        try (InputStream in = new BufferedInputStream(stdout)) {
            ByteArrayOutputStream line = new ByteArrayOutputStream();
            int totalBytes = 0;
            int b;
            while (!execution.cancelled() && (b = in.read()) != -1) {
                if (++totalBytes > maxStdoutBytes) {
                    throw new CliException(CliException.Code.CLI_RESPONSE_LIMIT);
                }
                if (b == '\n') {
                    emitLine(line, onLine);
                    line.reset();
                } else {
                    if (line.size() >= maxLineBytes) {
                        throw new CliException(CliException.Code.CLI_RESPONSE_LIMIT);
                    }
                    line.write(b);
                }
            }
            if (!execution.cancelled() && line.size() > 0) {
                emitLine(line, onLine);
            }
        } catch (IOException e) {
            if (execution.cancelled()) throw new CliException(CliException.Code.CLI_CANCELLED);
            throw new CliException(CliException.Code.CLI_EXEC_FAILED);
        }
    }

    private static void emitLine(ByteArrayOutputStream raw, Consumer<String> onLine) {
        if (onLine == null) return;
        byte[] bytes = raw.toByteArray();
        int len = bytes.length;
        if (len > 0 && bytes[len - 1] == '\r') len--;
        onLine.accept(new String(bytes, 0, len, StandardCharsets.UTF_8));
    }

    private static int waitForExit(Process launched, ExecutionContext execution) {
        try {
            if (launched.waitFor(2, TimeUnit.SECONDS)) {
                return launched.exitValue();
            }
            execution.killProcessTree();
            if (launched.waitFor(2, TimeUnit.SECONDS)) {
                return launched.exitValue();
            }
            return -1;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            execution.killProcessTree();
            return -1;
        }
    }

    private static void joinQuietly(Thread thread, long millis) {
        if (thread == null || thread == Thread.currentThread()) return;
        try {
            thread.join(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void destroyForcibly(ProcessHandle handle) {
        try {
            if (handle.isAlive()) handle.destroyForcibly();
        } catch (SecurityException | UnsupportedOperationException ignored) {
        }
    }

    static void deleteDirectoryQuietly(Path dir) {
        if (dir == null || !Files.exists(dir)) return;
        try (var walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                try { Files.deleteIfExists(path); } catch (IOException ignored) {}
            });
        } catch (IOException ignored) {
        }
    }
}
