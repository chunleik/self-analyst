package com.selfanalyst.scheduler;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.selfanalyst.agent.AgentIntegrationGateway.ScheduledToolGrant;
import com.selfanalyst.scheduler.ScheduledTaskModels.DeliveryMode;
import com.selfanalyst.scheduler.ScheduledTaskModels.MisfirePolicy;
import com.selfanalyst.scheduler.ScheduledTaskModels.ProposalAction;
import com.selfanalyst.scheduler.ScheduledTaskModels.ProposalStatus;
import com.selfanalyst.scheduler.ScheduledTaskModels.RunStatus;
import com.selfanalyst.scheduler.ScheduledTaskModels.ScheduleKind;
import com.selfanalyst.scheduler.ScheduledTaskModels.ScheduledTask;
import com.selfanalyst.scheduler.ScheduledTaskModels.ScheduledTaskProposal;
import com.selfanalyst.scheduler.ScheduledTaskModels.ScheduledTaskRun;
import com.selfanalyst.scheduler.ScheduledTaskModels.TaskStatus;
import com.selfanalyst.scheduler.ScheduledTaskModels.TriggerType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Independent SQLite store for scheduled tasks and run history at
 * {@code {memoryDir}/scheduled-tasks.db} (SPEC-SCH-006).
 */
public final class ScheduledTaskStore implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(ScheduledTaskStore.class);
    private static final ObjectMapper MAPPER = new ObjectMapper().registerModule(new JavaTimeModule());
    private static final TypeReference<List<ScheduledToolGrant>> GRANTS_TYPE = new TypeReference<>() {};

    public static final int SCHEMA_VERSION = 2;
    public static final int MAX_TASKS = 50;
    public static final int MAX_PROPOSALS = 200;
    public static final int MAX_NAME_CODEPOINTS = 128;
    public static final int MAX_PROMPT_CODEPOINTS = 8000;
    public static final int MAX_MCP_GRANTS = 16;
    public static final int DEFAULT_MAX_CALLS_PER_RUN = 8;
    public static final int MAX_CALLS_PER_RUN = 20;
    public static final int DEFAULT_MISFIRE_WINDOW_MINUTES = 120;
    public static final int MAX_MISFIRE_WINDOW_MINUTES = 1440;
    public static final int MAX_RUNS_PER_TASK = 100;
    public static final int MAX_ERROR_MESSAGE_CHARS = 1024;

    private final Path dbFile;
    private boolean closed;

    public ScheduledTaskStore(Path memoryDir) {
        Objects.requireNonNull(memoryDir, "memoryDir");
        this.dbFile = memoryDir.toAbsolutePath().normalize().resolve("scheduled-tasks.db");
        initSchema();
    }

    private Connection connect() throws SQLException {
        Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbFile);
        try (Statement stmt = conn.createStatement()) {
            stmt.execute("PRAGMA journal_mode=WAL");
            stmt.execute("PRAGMA synchronous=FULL");
            stmt.execute("PRAGMA foreign_keys=ON");
            stmt.execute("PRAGMA busy_timeout=5000");
            return conn;
        } catch (SQLException | RuntimeException | Error failure) {
            try { conn.close(); } catch (SQLException suppressed) { failure.addSuppressed(suppressed); }
            throw failure;
        }
    }

    private synchronized void initSchema() {
        try {
            Files.createDirectories(dbFile.getParent());
        } catch (IOException e) {
            throw new IllegalStateException("SCHEDULED_TASKS_STORE_UNAVAILABLE", e);
        }
        boolean existedNonEmpty = Files.exists(dbFile) && fileSize(dbFile) > 0;
        try (Connection conn = connect()) {
            if (existedNonEmpty) {
                try (Statement stmt = conn.createStatement();
                     ResultSet rs = stmt.executeQuery("PRAGMA quick_check")) {
                    if (!rs.next() || !"ok".equalsIgnoreCase(rs.getString(1))) {
                        throw new IllegalStateException("SCHEDULED_TASKS_STORE_CORRUPT");
                    }
                }
            }
            int version;
            try (Statement stmt = conn.createStatement();
                 ResultSet rs = stmt.executeQuery("PRAGMA user_version")) {
                version = rs.next() ? rs.getInt(1) : 0;
            }
            if (version > SCHEMA_VERSION) {
                throw new IllegalStateException("SCHEDULED_TASKS_STORE_UNSUPPORTED_VERSION:" + version);
            }
            if (existedNonEmpty && version == 0 && !tableExists(conn, "scheduled_tasks")) {
                throw new IllegalStateException("SCHEDULED_TASKS_STORE_CORRUPT");
            }
            if (version == SCHEMA_VERSION) {
                if (!tableExists(conn, "scheduled_tasks")
                        || !tableExists(conn, "scheduled_task_runs")
                        || !tableExists(conn, "scheduled_task_proposals")) {
                    throw new IllegalStateException("SCHEDULED_TASKS_STORE_CORRUPT");
                }
                return;
            }
            if (version == 1) {
                if (!tableExists(conn, "scheduled_tasks") || !tableExists(conn, "scheduled_task_runs")) {
                    throw new IllegalStateException("SCHEDULED_TASKS_STORE_CORRUPT");
                }
                conn.setAutoCommit(false);
                try (Statement stmt = conn.createStatement()) {
                    createProposalsTable(stmt);
                    stmt.execute("PRAGMA user_version = " + SCHEMA_VERSION);
                    conn.commit();
                    return;
                } catch (SQLException e) {
                    rollbackQuietly(conn);
                    throw e;
                }
            }
            conn.setAutoCommit(false);
            try (Statement stmt = conn.createStatement()) {
                stmt.execute("""
                        CREATE TABLE IF NOT EXISTS scheduled_tasks (
                            id TEXT PRIMARY KEY,
                            name TEXT NOT NULL,
                            prompt TEXT NOT NULL,
                            status TEXT NOT NULL,
                            schedule_kind TEXT NOT NULL,
                            schedule_spec_json TEXT NOT NULL,
                            timezone TEXT NOT NULL,
                            misfire_policy TEXT NOT NULL,
                            misfire_window_minutes INTEGER NOT NULL,
                            delivery_mode TEXT NOT NULL,
                            target_session_id TEXT,
                            source_session_id TEXT,
                            source_turn_id TEXT,
                            allowed_mcp_tools_json TEXT NOT NULL,
                            next_run_at TEXT,
                            last_run_at TEXT,
                            last_run_status TEXT,
                            last_error_code TEXT,
                            created_at TEXT NOT NULL,
                            updated_at TEXT NOT NULL
                        )
                        """);
                stmt.execute("""
                        CREATE TABLE IF NOT EXISTS scheduled_task_runs (
                            id TEXT PRIMARY KEY,
                            task_id TEXT NOT NULL REFERENCES scheduled_tasks(id) ON DELETE CASCADE,
                            scheduled_for TEXT,
                            trigger_type TEXT NOT NULL,
                            status TEXT NOT NULL,
                            result_session_id TEXT,
                            result_user_msg_id TEXT,
                            result_assistant_msg_id TEXT,
                            error_code TEXT,
                            error_message TEXT,
                            started_at TEXT NOT NULL,
                            finished_at TEXT
                        )
                        """);
                stmt.execute("""
                        CREATE UNIQUE INDEX IF NOT EXISTS idx_scheduled_runs_slot
                        ON scheduled_task_runs(task_id, scheduled_for)
                        WHERE scheduled_for IS NOT NULL AND trigger_type IN ('SCHEDULED', 'CATCH_UP')
                        """);
                stmt.execute("""
                        CREATE INDEX IF NOT EXISTS idx_scheduled_runs_task_started
                        ON scheduled_task_runs(task_id, started_at DESC, id DESC)
                        """);
                createProposalsTable(stmt);
                stmt.execute("PRAGMA user_version = " + SCHEMA_VERSION);
                conn.commit();
            } catch (SQLException e) {
                rollbackQuietly(conn);
                throw e;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("SCHEDULED_TASKS_STORE_CORRUPT", e);
        }
    }

    private static long fileSize(Path path) {
        try {
            return Files.size(path);
        } catch (IOException e) {
            return 0L;
        }
    }

    private static boolean tableExists(Connection conn, String tableName) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT 1 FROM sqlite_master WHERE type='table' AND name=?")) {
            ps.setString(1, tableName);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("ScheduledTaskStore is closed");
        }
    }

    public static void validateTaskFields(
            String name, String prompt, ScheduleKind scheduleKind, JsonNode scheduleSpec,
            String timezone, int misfireWindowMinutes, List<ScheduledToolGrant> grants) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("name is required");
        }
        if (name.codePointCount(0, name.length()) > MAX_NAME_CODEPOINTS) {
            throw new IllegalArgumentException("name exceeds maximum length of " + MAX_NAME_CODEPOINTS);
        }
        if (prompt == null || prompt.isBlank()) {
            throw new IllegalArgumentException("prompt is required");
        }
        if (prompt.codePointCount(0, prompt.length()) > MAX_PROMPT_CODEPOINTS) {
            throw new IllegalArgumentException("prompt exceeds maximum length of " + MAX_PROMPT_CODEPOINTS);
        }
        ZoneId zone = ScheduleCalculator.parseZone(timezone);
        ScheduleCalculator.validate(scheduleKind, scheduleSpec, zone);
        if (misfireWindowMinutes < 1 || misfireWindowMinutes > MAX_MISFIRE_WINDOW_MINUTES) {
            throw new IllegalArgumentException("misfireWindowMinutes must be in 1.." + MAX_MISFIRE_WINDOW_MINUTES);
        }
        if (grants != null) {
            if (grants.size() > MAX_MCP_GRANTS) {
                throw new IllegalArgumentException("allowedMcpTools exceeds limit of " + MAX_MCP_GRANTS);
            }
            for (ScheduledToolGrant g : grants) {
                if (g == null || g.sourceId() == null || g.sourceId().isBlank()
                        || g.toolName() == null || g.toolName().isBlank()
                        || g.definitionDigest() == null || g.definitionDigest().isBlank()
                        || g.approvedConfigRevision() < 0
                        || g.maxCallsPerRun() < 1 || g.maxCallsPerRun() > MAX_CALLS_PER_RUN) {
                    throw new IllegalArgumentException("Invalid scheduled MCP tool grant");
                }
            }
        }
    }

    public synchronized ScheduledTask createTask(
            String name,
            String prompt,
            TaskStatus status,
            ScheduleKind scheduleKind,
            JsonNode scheduleSpec,
            String timezone,
            MisfirePolicy misfirePolicy,
            int misfireWindowMinutes,
            DeliveryMode deliveryMode,
            String targetSessionId,
            String sourceSessionId,
            String sourceTurnId,
            List<ScheduledToolGrant> allowedMcpTools,
            Instant nextRunAt,
            Instant now) {
        ensureOpen();
        List<ScheduledToolGrant> grants = allowedMcpTools == null ? List.of() : List.copyOf(allowedMcpTools);
        validateTaskFields(name, prompt, scheduleKind, scheduleSpec, timezone, misfireWindowMinutes, grants);
        String id = newHex16();
        Instant ts = now == null ? Instant.now() : now;
        try (Connection conn = connect()) {
            conn.setAutoCommit(false);
            try {
                int count;
                try (Statement stmt = conn.createStatement();
                     ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM scheduled_tasks")) {
                    count = rs.next() ? rs.getInt(1) : 0;
                }
                if (count >= MAX_TASKS) {
                    throw new IllegalArgumentException("Scheduled task limit reached (" + MAX_TASKS + ")");
                }
                try (PreparedStatement ps = conn.prepareStatement("""
                        INSERT INTO scheduled_tasks (
                            id, name, prompt, status, schedule_kind, schedule_spec_json, timezone,
                            misfire_policy, misfire_window_minutes, delivery_mode, target_session_id,
                            source_session_id, source_turn_id, allowed_mcp_tools_json, next_run_at,
                            last_run_at, last_run_status, last_error_code, created_at, updated_at
                        ) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                        """)) {
                    ps.setString(1, id);
                    ps.setString(2, name.trim());
                    ps.setString(3, prompt.trim());
                    ps.setString(4, status.name());
                    ps.setString(5, scheduleKind.name());
                    ps.setString(6, MAPPER.writeValueAsString(scheduleSpec));
                    ps.setString(7, ScheduleCalculator.parseZone(timezone).getId());
                    ps.setString(8, misfirePolicy.name());
                    ps.setInt(9, misfireWindowMinutes);
                    ps.setString(10, deliveryMode.name());
                    ps.setString(11, blankToNull(targetSessionId));
                    ps.setString(12, blankToNull(sourceSessionId));
                    ps.setString(13, blankToNull(sourceTurnId));
                    ps.setString(14, MAPPER.writeValueAsString(grants));
                    ps.setString(15, formatInstant(nextRunAt));
                    ps.setString(16, null);
                    ps.setString(17, null);
                    ps.setString(18, null);
                    ps.setString(19, ts.toString());
                    ps.setString(20, ts.toString());
                    ps.executeUpdate();
                }
                conn.commit();
                return getTaskLocked(conn, id).orElseThrow();
            } catch (Exception e) {
                rollbackQuietly(conn);
                if (e instanceof RuntimeException re) throw re;
                throw new IllegalStateException("Failed to create scheduled task", e);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to create scheduled task", e);
        }
    }

    public synchronized Optional<ScheduledTask> getTask(String id) {
        ensureOpen();
        if (id == null || id.isBlank()) return Optional.empty();
        try (Connection conn = connect()) {
            return getTaskLocked(conn, id);
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to read scheduled task", e);
        }
    }

    public synchronized List<ScheduledTask> listTasks() {
        ensureOpen();
        try (Connection conn = connect();
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT * FROM scheduled_tasks ORDER BY created_at DESC, id DESC");
             ResultSet rs = ps.executeQuery()) {
            List<ScheduledTask> list = new ArrayList<>();
            while (rs.next()) {
                list.add(readTask(rs));
            }
            return List.copyOf(list);
        } catch (SQLException | IOException e) {
            throw new IllegalStateException("Failed to list scheduled tasks", e);
        }
    }

    public synchronized List<ScheduledTask> listEnabledDueTasks(Instant now) {
        ensureOpen();
        try (Connection conn = connect();
             PreparedStatement ps = conn.prepareStatement("""
                     SELECT * FROM scheduled_tasks
                     WHERE status = 'ENABLED' AND next_run_at IS NOT NULL AND next_run_at <= ?
                     ORDER BY next_run_at ASC, id ASC
                     """)) {
            ps.setString(1, now.toString());
            try (ResultSet rs = ps.executeQuery()) {
                List<ScheduledTask> list = new ArrayList<>();
                while (rs.next()) {
                    list.add(readTask(rs));
                }
                return List.copyOf(list);
            }
        } catch (SQLException | IOException e) {
            throw new IllegalStateException("Failed to query due scheduled tasks", e);
        }
    }

    public synchronized Optional<ScheduledTask> updateTask(ScheduledTask updated) {
        ensureOpen();
        Objects.requireNonNull(updated, "updated");
        validateTaskFields(
                updated.name(), updated.prompt(), updated.scheduleKind(), updated.scheduleSpec(),
                updated.timezone(), updated.misfireWindowMinutes(), updated.allowedMcpTools());
        try (Connection conn = connect()) {
            conn.setAutoCommit(false);
            try (PreparedStatement ps = conn.prepareStatement("""
                    UPDATE scheduled_tasks SET
                        name=?, prompt=?, status=?, schedule_kind=?, schedule_spec_json=?, timezone=?,
                        misfire_policy=?, misfire_window_minutes=?, delivery_mode=?, target_session_id=?,
                        allowed_mcp_tools_json=?, next_run_at=?, last_run_at=?, last_run_status=?,
                        last_error_code=?, updated_at=?
                    WHERE id=?
                    """)) {
                ps.setString(1, updated.name().trim());
                ps.setString(2, updated.prompt().trim());
                ps.setString(3, updated.status().name());
                ps.setString(4, updated.scheduleKind().name());
                ps.setString(5, MAPPER.writeValueAsString(updated.scheduleSpec()));
                ps.setString(6, ScheduleCalculator.parseZone(updated.timezone()).getId());
                ps.setString(7, updated.misfirePolicy().name());
                ps.setInt(8, updated.misfireWindowMinutes());
                ps.setString(9, updated.deliveryMode().name());
                ps.setString(10, blankToNull(updated.targetSessionId()));
                ps.setString(11, MAPPER.writeValueAsString(updated.allowedMcpTools()));
                ps.setString(12, formatInstant(updated.nextRunAt()));
                ps.setString(13, formatInstant(updated.lastRunAt()));
                ps.setString(14, updated.lastRunStatus() == null ? null : updated.lastRunStatus().name());
                ps.setString(15, blankToNull(updated.lastErrorCode()));
                ps.setString(16, (updated.updatedAt() == null ? Instant.now() : updated.updatedAt()).toString());
                ps.setString(17, updated.id());
                int rows = ps.executeUpdate();
                conn.commit();
                return rows == 0 ? Optional.empty() : getTaskLocked(conn, updated.id());
            } catch (Exception e) {
                rollbackQuietly(conn);
                if (e instanceof RuntimeException re) throw re;
                throw new IllegalStateException("Failed to update scheduled task", e);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to update scheduled task", e);
        }
    }

    public synchronized boolean deleteTask(String id) {
        ensureOpen();
        if (id == null || id.isBlank()) return false;
        try (Connection conn = connect();
             PreparedStatement ps = conn.prepareStatement("DELETE FROM scheduled_tasks WHERE id=?")) {
            ps.setString(1, id);
            return ps.executeUpdate() > 0;
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to delete scheduled task", e);
        }
    }

    /**
     * Atomically records a RUNNING row and advances {@code next_run_at} if provided.
     * Returns {@link Optional#empty()} when a unique {@code (task_id, scheduled_for)} slot already exists.
     */
    public synchronized Optional<ScheduledTaskRun> tryBeginRun(
            String taskId,
            Instant scheduledFor,
            TriggerType triggerType,
            Instant nextRunAtAfterSlot,
            Instant startedAt) {
        ensureOpen();
        String runId = newHex16();
        Instant ts = startedAt == null ? Instant.now() : startedAt;
        try (Connection conn = connect()) {
            conn.setAutoCommit(false);
            try {
                if (getTaskLocked(conn, taskId).isEmpty()) {
                    conn.rollback();
                    return Optional.empty();
                }
                try (PreparedStatement ps = conn.prepareStatement("""
                        INSERT INTO scheduled_task_runs (
                            id, task_id, scheduled_for, trigger_type, status,
                            result_session_id, result_user_msg_id, result_assistant_msg_id,
                            error_code, error_message, started_at, finished_at
                        ) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)
                        """)) {
                    ps.setString(1, runId);
                    ps.setString(2, taskId);
                    ps.setString(3, formatInstant(scheduledFor));
                    ps.setString(4, triggerType.name());
                    ps.setString(5, RunStatus.RUNNING.name());
                    ps.setString(6, null);
                    ps.setString(7, null);
                    ps.setString(8, null);
                    ps.setString(9, null);
                    ps.setString(10, null);
                    ps.setString(11, ts.toString());
                    ps.setString(12, null);
                    ps.executeUpdate();
                } catch (SQLException constraint) {
                    if (isUniqueConstraint(constraint)) {
                        // Still advance next_run_at if this slot was already processed before restart.
                        if (triggerType != TriggerType.MANUAL) {
                            updateNextRunAtLocked(conn, taskId, nextRunAtAfterSlot, ts);
                            conn.commit();
                        } else {
                            conn.rollback();
                        }
                        return Optional.empty();
                    }
                    throw constraint;
                }
                if (triggerType != TriggerType.MANUAL) {
                    updateNextRunAtLocked(conn, taskId, nextRunAtAfterSlot, ts);
                }
                pruneOldRunsLocked(conn, taskId);
                conn.commit();
                return Optional.of(new ScheduledTaskRun(
                        runId, taskId, scheduledFor, triggerType, RunStatus.RUNNING,
                        null, null, null, null, null, ts, null));
            } catch (Exception e) {
                rollbackQuietly(conn);
                if (e instanceof RuntimeException re) throw re;
                throw new IllegalStateException("Failed to begin scheduled task run", e);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to begin scheduled task run", e);
        }
    }

    public synchronized void advanceNextRunAt(String taskId, Instant nextRunAt, Instant now) {
        ensureOpen();
        try (Connection conn = connect()) {
            conn.setAutoCommit(false);
            try {
                updateNextRunAtLocked(conn, taskId, nextRunAt, now);
                conn.commit();
            } catch (Exception e) {
                rollbackQuietly(conn);
                throw e;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to advance next_run_at", e);
        }
    }

    public synchronized void finishRun(
            String runId,
            String taskId,
            RunStatus status,
            String resultSessionId,
            String resultUserMsgId,
            String resultAssistantMsgId,
            String errorCode,
            String errorMessage,
            Instant finishedAt,
            boolean pauseTaskAfterRun) {
        ensureOpen();
        Instant ts = finishedAt == null ? Instant.now() : finishedAt;
        String safeError = truncate(errorMessage, MAX_ERROR_MESSAGE_CHARS);
        try (Connection conn = connect()) {
            conn.setAutoCommit(false);
            try {
                try (PreparedStatement ps = conn.prepareStatement("""
                        UPDATE scheduled_task_runs SET
                            status=?, result_session_id=?, result_user_msg_id=?, result_assistant_msg_id=?,
                            error_code=?, error_message=?, finished_at=?
                        WHERE id=?
                        """)) {
                    ps.setString(1, status.name());
                    ps.setString(2, blankToNull(resultSessionId));
                    ps.setString(3, blankToNull(resultUserMsgId));
                    ps.setString(4, blankToNull(resultAssistantMsgId));
                    ps.setString(5, blankToNull(errorCode));
                    ps.setString(6, blankToNull(safeError));
                    ps.setString(7, ts.toString());
                    ps.setString(8, runId);
                    ps.executeUpdate();
                }
                String taskSql = pauseTaskAfterRun
                        ? "UPDATE scheduled_tasks SET last_run_at=?, last_run_status=?, last_error_code=?, status='PAUSED', next_run_at=NULL, updated_at=? WHERE id=?"
                        : "UPDATE scheduled_tasks SET last_run_at=?, last_run_status=?, last_error_code=?, updated_at=? WHERE id=?";
                try (PreparedStatement ps = conn.prepareStatement(taskSql)) {
                    ps.setString(1, ts.toString());
                    ps.setString(2, status.name());
                    ps.setString(3, blankToNull(errorCode));
                    ps.setString(4, ts.toString());
                    ps.setString(5, taskId);
                    ps.executeUpdate();
                }
                conn.commit();
            } catch (Exception e) {
                rollbackQuietly(conn);
                if (e instanceof RuntimeException re) throw re;
                throw new IllegalStateException("Failed to finish scheduled task run", e);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to finish scheduled task run", e);
        }
    }

    public synchronized List<ScheduledTaskRun> listRuns(String taskId, int limit, int offset) {
        ensureOpen();
        int boundedLimit = Math.max(1, Math.min(limit, MAX_RUNS_PER_TASK));
        int boundedOffset = Math.max(0, offset);
        try (Connection conn = connect();
             PreparedStatement ps = conn.prepareStatement("""
                     SELECT * FROM scheduled_task_runs
                     WHERE task_id=?
                     ORDER BY started_at DESC, id DESC
                     LIMIT ? OFFSET ?
                     """)) {
            ps.setString(1, taskId);
            ps.setInt(2, boundedLimit);
            ps.setInt(3, boundedOffset);
            try (ResultSet rs = ps.executeQuery()) {
                List<ScheduledTaskRun> runs = new ArrayList<>();
                while (rs.next()) {
                    runs.add(readRun(rs));
                }
                return List.copyOf(runs);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to list scheduled task runs", e);
        }
    }

    /** Settles any RUNNING rows left over from a crash or unclean shutdown. */
    public synchronized int recoverInterruptedRuns(Instant now) {
        ensureOpen();
        Instant ts = now == null ? Instant.now() : now;
        try (Connection conn = connect()) {
            conn.setAutoCommit(false);
            try {
                List<String> affectedTasks = new ArrayList<>();
                try (PreparedStatement q = conn.prepareStatement(
                        "SELECT DISTINCT task_id FROM scheduled_task_runs WHERE status='RUNNING'");
                     ResultSet rs = q.executeQuery()) {
                    while (rs.next()) {
                        affectedTasks.add(rs.getString(1));
                    }
                }
                int updated;
                try (PreparedStatement ps = conn.prepareStatement("""
                        UPDATE scheduled_task_runs
                        SET status='FAILED', error_code='interrupted_by_restart',
                            error_message='Interrupted by application restart', finished_at=?
                        WHERE status='RUNNING'
                        """)) {
                    ps.setString(1, ts.toString());
                    updated = ps.executeUpdate();
                }
                for (String taskId : affectedTasks) {
                    try (PreparedStatement ps = conn.prepareStatement("""
                            UPDATE scheduled_tasks
                            SET last_run_at=?, last_run_status='FAILED', last_error_code='interrupted_by_restart', updated_at=?
                            WHERE id=?
                            """)) {
                        ps.setString(1, ts.toString());
                        ps.setString(2, ts.toString());
                        ps.setString(3, taskId);
                        ps.executeUpdate();
                    }
                }
                conn.commit();
                if (updated > 0) {
                    log.info("Recovered {} interrupted scheduled task runs", updated);
                }
                return updated;
            } catch (Exception e) {
                rollbackQuietly(conn);
                throw e;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to recover interrupted scheduled runs", e);
        }
    }

    /** Pauses and unbinds tasks bound to a deleted chat session (SPEC-CSP-SCH-001). */
    public synchronized int pauseAndUnbindSession(String sessionId, Instant now) {
        ensureOpen();
        if (sessionId == null || sessionId.isBlank()) return 0;
        Instant ts = now == null ? Instant.now() : now;
        try (Connection conn = connect()) {
            conn.setAutoCommit(false);
            try {
                int affected;
                try (PreparedStatement ps = conn.prepareStatement("""
                        UPDATE scheduled_tasks
                        SET status = CASE WHEN status='DRAFT' THEN 'DRAFT' ELSE 'PAUSED' END,
                            target_session_id = NULL,
                            next_run_at = CASE WHEN status='DRAFT' THEN next_run_at ELSE NULL END,
                            last_error_code = CASE WHEN status='DRAFT' THEN last_error_code ELSE 'target_session_deleted' END,
                            updated_at = ?
                        WHERE target_session_id = ?
                        """)) {
                    ps.setString(1, ts.toString());
                    ps.setString(2, sessionId);
                    affected = ps.executeUpdate();
                }
                conn.commit();
                return affected;
            } catch (Exception e) {
                rollbackQuietly(conn);
                throw e;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to pause tasks for deleted session", e);
        }
    }

    private Optional<ScheduledTask> getTaskLocked(Connection conn, String id) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM scheduled_tasks WHERE id=?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(readTask(rs)) : Optional.empty();
            }
        } catch (IOException e) {
            throw new IllegalStateException("Failed to parse scheduled task JSON", e);
        }
    }

    private void updateNextRunAtLocked(Connection conn, String taskId, Instant nextRunAt, Instant now)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE scheduled_tasks SET next_run_at=?, updated_at=? WHERE id=?")) {
            ps.setString(1, formatInstant(nextRunAt));
            ps.setString(2, (now == null ? Instant.now() : now).toString());
            ps.setString(3, taskId);
            ps.executeUpdate();
        }
    }

    private void pruneOldRunsLocked(Connection conn, String taskId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                DELETE FROM scheduled_task_runs
                WHERE task_id = ? AND id NOT IN (
                    SELECT id FROM scheduled_task_runs
                    WHERE task_id = ?
                    ORDER BY started_at DESC, id DESC
                    LIMIT ?
                )
                """)) {
            ps.setString(1, taskId);
            ps.setString(2, taskId);
            ps.setInt(3, MAX_RUNS_PER_TASK);
            ps.executeUpdate();
        }
    }

    private ScheduledTask readTask(ResultSet rs) throws SQLException, IOException {
        JsonNode spec = MAPPER.readTree(rs.getString("schedule_spec_json"));
        List<ScheduledToolGrant> grants = MAPPER.readValue(rs.getString("allowed_mcp_tools_json"), GRANTS_TYPE);
        String lastStatus = rs.getString("last_run_status");
        return new ScheduledTask(
                rs.getString("id"),
                rs.getString("name"),
                rs.getString("prompt"),
                TaskStatus.parse(rs.getString("status")),
                ScheduleKind.parse(rs.getString("schedule_kind")),
                spec,
                rs.getString("timezone"),
                MisfirePolicy.parse(rs.getString("misfire_policy")),
                rs.getInt("misfire_window_minutes"),
                DeliveryMode.parse(rs.getString("delivery_mode")),
                rs.getString("target_session_id"),
                rs.getString("source_session_id"),
                rs.getString("source_turn_id"),
                grants,
                parseInstant(rs.getString("next_run_at")),
                parseInstant(rs.getString("last_run_at")),
                lastStatus == null ? null : RunStatus.parse(lastStatus),
                rs.getString("last_error_code"),
                parseInstant(rs.getString("created_at")),
                parseInstant(rs.getString("updated_at"))
        );
    }

    private ScheduledTaskRun readRun(ResultSet rs) throws SQLException {
        return new ScheduledTaskRun(
                rs.getString("id"),
                rs.getString("task_id"),
                parseInstant(rs.getString("scheduled_for")),
                TriggerType.parse(rs.getString("trigger_type")),
                RunStatus.parse(rs.getString("status")),
                rs.getString("result_session_id"),
                rs.getString("result_user_msg_id"),
                rs.getString("result_assistant_msg_id"),
                rs.getString("error_code"),
                rs.getString("error_message"),
                parseInstant(rs.getString("started_at")),
                parseInstant(rs.getString("finished_at"))
        );
    }

    private static void createProposalsTable(Statement stmt) throws SQLException {
        stmt.execute("""
                CREATE TABLE IF NOT EXISTS scheduled_task_proposals (
                    id TEXT PRIMARY KEY,
                    action TEXT NOT NULL,
                    task_id TEXT NOT NULL,
                    status TEXT NOT NULL,
                    source_session_id TEXT NOT NULL,
                    source_turn_id TEXT NOT NULL,
                    payload_json TEXT NOT NULL,
                    created_at TEXT NOT NULL,
                    updated_at TEXT NOT NULL
                )
                """);
        stmt.execute("""
                CREATE INDEX IF NOT EXISTS idx_scheduled_proposals_source
                ON scheduled_task_proposals(source_session_id, source_turn_id)
                """);
    }

    public synchronized ScheduledTaskProposal createProposal(
            ProposalAction action,
            String taskId,
            String sourceSessionId,
            String sourceTurnId,
            JsonNode payload,
            Instant now) {
        ensureOpen();
        Objects.requireNonNull(action, "action");
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("taskId is required");
        }
        if (sourceSessionId == null || sourceSessionId.isBlank()
                || sourceTurnId == null || sourceTurnId.isBlank()) {
            throw new IllegalArgumentException("sourceSessionId and sourceTurnId are required");
        }
        JsonNode safePayload = payload == null ? MAPPER.createObjectNode() : payload;
        String id = newHex16();
        Instant ts = now == null ? Instant.now() : now;
        try (Connection conn = connect()) {
            conn.setAutoCommit(false);
            try {
                try (PreparedStatement ps = conn.prepareStatement("""
                        INSERT INTO scheduled_task_proposals (
                            id, action, task_id, status, source_session_id, source_turn_id,
                            payload_json, created_at, updated_at
                        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """)) {
                    ps.setString(1, id);
                    ps.setString(2, action.name());
                    ps.setString(3, taskId.trim());
                    ps.setString(4, ProposalStatus.PENDING.name());
                    ps.setString(5, sourceSessionId.trim());
                    ps.setString(6, sourceTurnId.trim());
                    ps.setString(7, MAPPER.writeValueAsString(safePayload));
                    ps.setString(8, ts.toString());
                    ps.setString(9, ts.toString());
                    ps.executeUpdate();
                }
                pruneExcessProposals(conn);
                conn.commit();
                return new ScheduledTaskProposal(
                        id, action, taskId.trim(), ProposalStatus.PENDING,
                        sourceSessionId.trim(), sourceTurnId.trim(), safePayload, ts, ts);
            } catch (SQLException | IOException e) {
                rollbackQuietly(conn);
                throw new IllegalStateException("Failed to create scheduled task proposal", e);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to create scheduled task proposal", e);
        }
    }

    public synchronized List<ScheduledTaskProposal> listProposals() {
        ensureOpen();
        try (Connection conn = connect();
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT * FROM scheduled_task_proposals ORDER BY created_at ASC, id ASC");
             ResultSet rs = ps.executeQuery()) {
            List<ScheduledTaskProposal> list = new ArrayList<>();
            while (rs.next()) {
                list.add(readProposal(rs));
            }
            return List.copyOf(list);
        } catch (SQLException | IOException e) {
            throw new IllegalStateException("Failed to list scheduled task proposals", e);
        }
    }

    public synchronized Optional<ScheduledTaskProposal> getProposal(String id) {
        ensureOpen();
        if (id == null || id.isBlank()) return Optional.empty();
        try (Connection conn = connect();
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT * FROM scheduled_task_proposals WHERE id = ?")) {
            ps.setString(1, id.trim());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(readProposal(rs)) : Optional.empty();
            }
        } catch (SQLException | IOException e) {
            throw new IllegalStateException("Failed to read scheduled task proposal", e);
        }
    }

    public synchronized Optional<ScheduledTaskProposal> updateProposalStatus(
            String id, ProposalStatus status, JsonNode updatedPayload, Instant now) {
        ensureOpen();
        Objects.requireNonNull(status, "status");
        Instant ts = now == null ? Instant.now() : now;
        try (Connection conn = connect()) {
            conn.setAutoCommit(false);
            try {
                int updated;
                if (updatedPayload != null) {
                    try (PreparedStatement ps = conn.prepareStatement("""
                            UPDATE scheduled_task_proposals
                            SET status = ?, payload_json = ?, updated_at = ?
                            WHERE id = ?
                            """)) {
                        ps.setString(1, status.name());
                        ps.setString(2, MAPPER.writeValueAsString(updatedPayload));
                        ps.setString(3, ts.toString());
                        ps.setString(4, id);
                        updated = ps.executeUpdate();
                    }
                } else {
                    try (PreparedStatement ps = conn.prepareStatement("""
                            UPDATE scheduled_task_proposals
                            SET status = ?, updated_at = ?
                            WHERE id = ?
                            """)) {
                        ps.setString(1, status.name());
                        ps.setString(2, ts.toString());
                        ps.setString(3, id);
                        updated = ps.executeUpdate();
                    }
                }
                if (updated == 0) {
                    conn.rollback();
                    return Optional.empty();
                }
                conn.commit();
            } catch (SQLException | IOException e) {
                rollbackQuietly(conn);
                throw new IllegalStateException("Failed to update scheduled task proposal", e);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to update scheduled task proposal", e);
        }
        return getProposal(id);
    }

    public synchronized int cancelPendingProposalsForTask(String taskId, String excludeProposalId, Instant now) {
        ensureOpen();
        if (taskId == null || taskId.isBlank()) return 0;
        Instant ts = now == null ? Instant.now() : now;
        try (Connection conn = connect()) {
            conn.setAutoCommit(false);
            try {
                int count;
                if (excludeProposalId != null && !excludeProposalId.isBlank()) {
                    try (PreparedStatement ps = conn.prepareStatement("""
                            UPDATE scheduled_task_proposals
                            SET status = 'CANCELLED', updated_at = ?
                            WHERE task_id = ? AND status = 'PENDING' AND id <> ?
                            """)) {
                        ps.setString(1, ts.toString());
                        ps.setString(2, taskId.trim());
                        ps.setString(3, excludeProposalId.trim());
                        count = ps.executeUpdate();
                    }
                } else {
                    try (PreparedStatement ps = conn.prepareStatement("""
                            UPDATE scheduled_task_proposals
                            SET status = 'CANCELLED', updated_at = ?
                            WHERE task_id = ? AND status = 'PENDING'
                            """)) {
                        ps.setString(1, ts.toString());
                        ps.setString(2, taskId.trim());
                        count = ps.executeUpdate();
                    }
                }
                conn.commit();
                return count;
            } catch (SQLException e) {
                rollbackQuietly(conn);
                throw e;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to cancel pending proposals for task", e);
        }
    }

    public synchronized boolean deleteProposal(String id) {
        ensureOpen();
        if (id == null || id.isBlank()) return false;
        try (Connection conn = connect();
             PreparedStatement ps = conn.prepareStatement(
                     "DELETE FROM scheduled_task_proposals WHERE id = ? AND status = 'PENDING'")) {
            ps.setString(1, id.trim());
            return ps.executeUpdate() > 0;
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to delete scheduled task proposal", e);
        }
    }

    private void pruneExcessProposals(Connection conn) throws SQLException {
        int total;
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM scheduled_task_proposals")) {
            total = rs.next() ? rs.getInt(1) : 0;
        }
        int excess = total - MAX_PROPOSALS;
        if (excess <= 0) return;
        // Prefer evicting oldest non-PENDING proposals first
        try (PreparedStatement ps = conn.prepareStatement("""
                DELETE FROM scheduled_task_proposals
                WHERE id IN (
                    SELECT id FROM scheduled_task_proposals
                    WHERE status <> 'PENDING'
                    ORDER BY updated_at ASC, id ASC
                    LIMIT ?
                )
                """)) {
            ps.setInt(1, excess);
            excess -= ps.executeUpdate();
        }
        if (excess > 0) {
            try (PreparedStatement ps = conn.prepareStatement("""
                    DELETE FROM scheduled_task_proposals
                    WHERE id IN (
                        SELECT id FROM scheduled_task_proposals
                        ORDER BY created_at ASC, id ASC
                        LIMIT ?
                    )
                    """)) {
                ps.setInt(1, excess);
                ps.executeUpdate();
            }
        }
    }

    private ScheduledTaskProposal readProposal(ResultSet rs) throws SQLException, IOException {
        JsonNode payload = MAPPER.readTree(rs.getString("payload_json"));
        return new ScheduledTaskProposal(
                rs.getString("id"),
                ProposalAction.parse(rs.getString("action")),
                rs.getString("task_id"),
                ProposalStatus.parse(rs.getString("status")),
                rs.getString("source_session_id"),
                rs.getString("source_turn_id"),
                payload,
                parseInstant(rs.getString("created_at")),
                parseInstant(rs.getString("updated_at"))
        );
    }

    private static boolean isUniqueConstraint(SQLException e) {
        String msg = e.getMessage();
        return msg != null && (msg.contains("UNIQUE constraint failed") || msg.contains("SQLITE_CONSTRAINT_UNIQUE"));
    }

    private static String newHex16() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }

    private static String formatInstant(Instant instant) {
        return instant == null ? null : instant.toString();
    }

    private static Instant parseInstant(String text) {
        return text == null || text.isBlank() ? null : Instant.parse(text);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String truncate(String value, int maxChars) {
        if (value == null || value.length() <= maxChars) return value;
        return value.substring(0, maxChars);
    }

    private static void rollbackQuietly(Connection conn) {
        try {
            conn.rollback();
        } catch (SQLException ignored) {
        }
    }

    @Override
    public synchronized void close() {
        closed = true;
    }
}
