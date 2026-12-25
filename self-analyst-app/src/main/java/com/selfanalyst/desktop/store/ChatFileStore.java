package com.selfanalyst.desktop.store;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** User-selected chat file attachments; all mutations share the chat writer lock. */
public final class ChatFileStore {

    public static final int MAX_BYTES = 10 * 1024 * 1024;
    public static final int MAX_FILES_PER_MESSAGE = 4;
    public static final long MAX_TOTAL_BYTES_PER_MESSAGE = 25L * 1024 * 1024;
    public static final int INLINE_SINGLE_MAX_CHARS = 8_000;
    public static final int INLINE_TURN_MAX_CHARS = 16_000;
    public static final int PREVIEW_MAX_CHARS = 1_200;

    private final ChatSessionStore store;
    private final Path root;
    private ScheduledExecutorService maintenance;

    public record Attachment(
            String id,
            String filename,
            String ext,
            String mimeType,
            long size,
            int charCount,
            int pageCount,
            boolean truncated) {
    }

    public record SessionAttachment(
            String id,
            String messageId,
            String filename,
            String ext,
            String mimeType,
            long size,
            int charCount,
            int pageCount,
            boolean truncated) {
    }

    ChatFileStore(ChatSessionStore store, Path memoryDir) {
        this.store = store;
        this.root = memoryDir.resolve("chat-files").toAbsolutePath().normalize();
    }

    public void startMaintenance() {
        synchronized (store) {
            if (maintenance != null) return;
            cleanup();
            maintenance = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread thread = new Thread(r, "chat-file-cleanup");
                thread.setDaemon(true);
                return thread;
            });
            maintenance.scheduleWithFixedDelay(() -> {
                try {
                    cleanup();
                } catch (RuntimeException failure) {
                    org.slf4j.LoggerFactory.getLogger(ChatFileStore.class).warn("Chat file cleanup deferred");
                }
            }, 1, 1, TimeUnit.HOURS);
        }
    }

    void close() {
        if (maintenance != null) maintenance.shutdownNow();
    }

    static void schema(Connection c) throws SQLException {
        try (var s = c.createStatement()) {
            s.execute("CREATE TABLE IF NOT EXISTS chat_files ("
                    + "id TEXT PRIMARY KEY, "
                    + "session_id TEXT NOT NULL, "
                    + "message_id TEXT, "
                    + "position INTEGER, "
                    + "filename TEXT NOT NULL, "
                    + "ext TEXT NOT NULL, "
                    + "mime TEXT NOT NULL, "
                    + "size INTEGER NOT NULL, "
                    + "char_count INTEGER NOT NULL, "
                    + "page_count INTEGER NOT NULL, "
                    + "truncated INTEGER NOT NULL DEFAULT 0, "
                    + "created_at INTEGER NOT NULL)");
            s.execute("CREATE INDEX IF NOT EXISTS chat_files_session ON chat_files(session_id, message_id)");
        }
    }

    public Attachment upload(String session, InputStream input, String rawFilename, String contentType) throws IOException {
        synchronized (store) {
            requireSession(session);
            String sanitizedName = ChatFileExtractor.sanitizeFilename(rawFilename);
            cleanup();
            Path dir = root.resolve(session);
            Files.createDirectories(dir);
            Path tempRaw = Files.createTempFile(dir, "upload-", ".tmp");
            Path tempTxt = Files.createTempFile(dir, "extract-", ".tmp");
            Path targetRaw = null;
            Path targetTxt = null;
            boolean saved = false;
            try {
                long size = 0;
                try (var out = Files.newOutputStream(tempRaw)) {
                    byte[] buffer = new byte[8192];
                    int count;
                    while ((count = input.read(buffer)) != -1) {
                        size += count;
                        if (size > MAX_BYTES) {
                            throw new IllegalArgumentException("File exceeds 10 MiB");
                        }
                        out.write(buffer, 0, count);
                    }
                }
                if (size <= 0) {
                    throw new IllegalArgumentException("File must not be empty");
                }
                ChatFileExtractor.Extracted extracted = ChatFileExtractor.extract(tempRaw, sanitizedName, contentType);
                Files.writeString(tempTxt, extracted.text(), StandardCharsets.UTF_8);

                String id = UUID.randomUUID().toString().replace("-", "");
                targetRaw = dir.resolve(id);
                targetTxt = dir.resolve(id + ".txt");
                Files.move(tempRaw, targetRaw, StandardCopyOption.ATOMIC_MOVE);
                Files.move(tempTxt, targetTxt, StandardCopyOption.ATOMIC_MOVE);

                long bytes = size;
                Attachment result = store.documentTransaction(c -> {
                    try (var s = c.prepareStatement(
                            "INSERT INTO chat_files(id,session_id,filename,ext,mime,size,char_count,page_count,truncated,created_at) "
                                    + "VALUES(?,?,?,?,?,?,?,?,?,?)")) {
                        s.setString(1, id);
                        s.setString(2, session);
                        s.setString(3, extracted.filename());
                        s.setString(4, extracted.ext());
                        s.setString(5, extracted.mimeType());
                        s.setLong(6, bytes);
                        s.setInt(7, extracted.charCount());
                        s.setInt(8, extracted.pageCount());
                        s.setInt(9, extracted.truncated() ? 1 : 0);
                        s.setLong(10, System.currentTimeMillis());
                        s.executeUpdate();
                    }
                    return new Attachment(id, extracted.filename(), extracted.ext(), extracted.mimeType(),
                            bytes, extracted.charCount(), extracted.pageCount(), extracted.truncated());
                });
                saved = true;
                return result;
            } finally {
                Files.deleteIfExists(tempRaw);
                Files.deleteIfExists(tempTxt);
                if (!saved) {
                    if (targetRaw != null) Files.deleteIfExists(targetRaw);
                    if (targetTxt != null) Files.deleteIfExists(targetTxt);
                }
            }
        }
    }

    private void requireSession(String session) {
        if (!ChatSessionStore.isGeneratedSessionId(session)
                || store.pendingDeletionIds().contains(session)
                || store.getSession(session) == null) {
            throw new IllegalArgumentException("Unknown file session");
        }
    }

    static void bind(Connection c, String session, ChatSessionStore.Message message) throws SQLException {
        if (message.fileIds == null || message.fileIds.isEmpty()) return;
        if (!"user".equals(message.role)
                || message.fileIds.size() > MAX_FILES_PER_MESSAGE
                || new HashSet<>(message.fileIds).size() != message.fileIds.size()) {
            throw new IllegalArgumentException("Invalid file references (maximum " + MAX_FILES_PER_MESSAGE + ")");
        }
        long totalBytes = 0;
        for (int i = 0; i < message.fileIds.size(); i++) {
            String id = message.fileIds.get(i);
            if (!ChatSessionStore.isGeneratedSessionId(id)) {
                throw new IllegalArgumentException("Invalid file ID");
            }
            long fileSize;
            try (var q = c.prepareStatement(
                    "SELECT size FROM chat_files WHERE id=? AND session_id=? AND message_id IS NULL")) {
                q.setString(1, id);
                q.setString(2, session);
                try (var r = q.executeQuery()) {
                    if (!r.next()) {
                        throw new IllegalArgumentException("File is unavailable or already attached");
                    }
                    fileSize = r.getLong(1);
                }
            }
            totalBytes += fileSize;
            if (totalBytes > MAX_TOTAL_BYTES_PER_MESSAGE) {
                throw new IllegalArgumentException("Attached files exceed 25 MiB total limit");
            }
            try (var s = c.prepareStatement(
                    "UPDATE chat_files SET message_id=?, position=? WHERE id=? AND session_id=? AND message_id IS NULL")) {
                s.setString(1, message.id);
                s.setInt(2, i);
                s.setString(3, id);
                s.setString(4, session);
                if (s.executeUpdate() != 1) {
                    throw new IllegalArgumentException("File is unavailable or already attached");
                }
            }
        }
        message.files = list(c, session, message.id);
        message.fileIds = null;
    }

    static List<Attachment> list(Connection c, String session, String messageId) throws SQLException {
        try (var s = c.prepareStatement(
                "SELECT * FROM chat_files WHERE session_id=? AND message_id=? ORDER BY position")) {
            s.setString(1, session);
            s.setString(2, messageId);
            try (var r = s.executeQuery()) {
                List<Attachment> items = new ArrayList<>();
                while (r.next()) items.add(attachment(r));
                return items;
            }
        }
    }

    private static Attachment attachment(ResultSet r) throws SQLException {
        return new Attachment(
                r.getString("id"),
                r.getString("filename"),
                r.getString("ext"),
                r.getString("mime"),
                r.getLong("size"),
                r.getInt("char_count"),
                r.getInt("page_count"),
                r.getInt("truncated") != 0);
    }

    public Attachment detail(String session, String id) {
        synchronized (store) {
            requireSession(session);
            if (!ChatSessionStore.isGeneratedSessionId(id)) {
                throw new IllegalArgumentException("Invalid file ID");
            }
            return store.documentTransaction(c -> {
                try (var s = c.prepareStatement("SELECT * FROM chat_files WHERE session_id=? AND id=?")) {
                    s.setString(1, session);
                    s.setString(2, id);
                    try (var r = s.executeQuery()) {
                        return r.next() ? attachment(r) : null;
                    }
                }
            });
        }
    }

    public List<SessionAttachment> listForSession(String session) {
        synchronized (store) {
            requireSession(session);
            return store.documentTransaction(c -> {
                try (var s = c.prepareStatement(
                        "SELECT * FROM chat_files WHERE session_id=? AND message_id IS NOT NULL ORDER BY created_at ASC, position ASC")) {
                    s.setString(1, session);
                    try (var r = s.executeQuery()) {
                        List<SessionAttachment> items = new ArrayList<>();
                        while (r.next()) {
                            items.add(new SessionAttachment(
                                    r.getString("id"),
                                    r.getString("message_id"),
                                    r.getString("filename"),
                                    r.getString("ext"),
                                    r.getString("mime"),
                                    r.getLong("size"),
                                    r.getInt("char_count"),
                                    r.getInt("page_count"),
                                    r.getInt("truncated") != 0));
                        }
                        return items;
                    }
                }
            });
        }
    }

    public String readExtractedText(String session, String id) throws IOException {
        synchronized (store) {
            Attachment item = detail(session, id);
            if (item == null) throw new FileNotFoundException("Chat attachment unavailable");
            Path txtFile = root.resolve(session).resolve(id + ".txt");
            if (Files.isSymbolicLink(txtFile)
                    || Files.isSymbolicLink(txtFile.getParent())
                    || !Files.exists(txtFile)
                    || !txtFile.toRealPath().startsWith(root.toRealPath())) {
                throw new IOException("Chat attachment text unavailable");
            }
            return Files.readString(txtFile, StandardCharsets.UTF_8);
        }
    }

    public void removeDraft(String session, String id) {
        synchronized (store) {
            requireSession(session);
            if (!ChatSessionStore.isGeneratedSessionId(id)) {
                throw new IllegalArgumentException("Invalid file ID");
            }
            store.documentTransaction(c -> {
                try (var s = c.prepareStatement("SELECT message_id FROM chat_files WHERE session_id=? AND id=?")) {
                    s.setString(1, session);
                    s.setString(2, id);
                    try (var r = s.executeQuery()) {
                        if (r.next() && r.getString(1) != null) {
                            throw new IllegalArgumentException("File already attached");
                        }
                    }
                }
                delete(c, session, id);
                return null;
            });
        }
    }

    void deleteSession(String session) {
        store.documentTransaction(c -> {
            try (var s = c.prepareStatement("SELECT id FROM chat_files WHERE session_id=?")) {
                s.setString(1, session);
                List<String> ids = new ArrayList<>();
                try (var r = s.executeQuery()) {
                    while (r.next()) ids.add(r.getString(1));
                }
                for (String id : ids) delete(c, session, id);
            }
            Path sessionDir = root.resolve(session);
            if (Files.isDirectory(sessionDir)) {
                try {
                    Files.deleteIfExists(sessionDir);
                } catch (IOException ignored) {
                }
            }
            return null;
        });
    }

    private void delete(Connection c, String session, String id) throws IOException, SQLException {
        Files.deleteIfExists(root.resolve(session).resolve(id));
        Files.deleteIfExists(root.resolve(session).resolve(id + ".txt"));
        try (var s = c.prepareStatement("DELETE FROM chat_files WHERE session_id=? AND id=?")) {
            s.setString(1, session);
            s.setString(2, id);
            s.executeUpdate();
        }
    }

    public void cleanup() {
        synchronized (store) {
            store.documentTransaction(c -> {
                long cutoff = System.currentTimeMillis() - 86_400_000L;
                List<String[]> candidates = new ArrayList<>();
                try (var s = c.createStatement();
                     var r = s.executeQuery("SELECT id, session_id, message_id, created_at FROM chat_files")) {
                    while (r.next()) {
                        String id = r.getString(1);
                        String session = r.getString(2);
                        String message = r.getString(3);
                        long createdAt = r.getLong(4);
                        if (message == null) {
                            if (createdAt < cutoff) candidates.add(new String[]{id, session});
                            continue;
                        }
                        try (var check = c.prepareStatement("SELECT 1 FROM sessions WHERE id=?")) {
                            check.setString(1, session);
                            try (var sr = check.executeQuery()) {
                                if (!sr.next()) candidates.add(new String[]{id, session});
                            }
                        }
                    }
                }
                for (String[] row : candidates) {
                    delete(c, row[1], row[0]);
                }
                if (Files.isDirectory(root)) {
                    try (var files = Files.walk(root, 2)) {
                        for (Path file : files.filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)).toList()) {
                            String session = file.getParent().getFileName().toString();
                            String name = file.getFileName().toString();
                            if (!ChatSessionStore.isGeneratedSessionId(session)
                                    || Files.getLastModifiedTime(file).toMillis() > cutoff) {
                                continue;
                            }
                            String id = name.endsWith(".txt") ? name.substring(0, name.length() - 4) : name;
                            boolean known = false;
                            if (ChatSessionStore.isGeneratedSessionId(id)) {
                                try (var q = c.prepareStatement("SELECT 1 FROM chat_files WHERE session_id=? AND id=?")) {
                                    q.setString(1, session);
                                    q.setString(2, id);
                                    try (var qr = q.executeQuery()) {
                                        known = qr.next();
                                    }
                                }
                            }
                            if (!known && (ChatSessionStore.isGeneratedSessionId(id)
                                    || ((name.startsWith("upload-") || name.startsWith("extract-")) && name.endsWith(".tmp")))) {
                                Files.deleteIfExists(file);
                            }
                        }
                    }
                }
                return null;
            });
        }
    }
}
