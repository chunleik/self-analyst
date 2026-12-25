package com.selfanalyst.desktop.store;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ChatFileStoreTest {

    @TempDir Path dir;

    private static ByteArrayInputStream utf8(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
    }

    private static ChatSessionStore.Message userWithFiles(List<String> fileIds) {
        var msg = new ChatSessionStore.Message();
        msg.role = "user";
        msg.status = "sent";
        msg.content = "";
        msg.fileIds = fileIds;
        return msg;
    }

    @Test void uploadBindRestoreAndSessionDelete() throws Exception {
        String session, messageId, fileId;
        try (var store = new ChatSessionStore(dir)) {
            session = store.create(null).id;
            var uploaded = store.files().upload(session, utf8("hello attachment"), "notes.md", "text/markdown");
            fileId = uploaded.id();
            assertEquals("notes.md", uploaded.filename());
            assertEquals("md", uploaded.ext());
            assertEquals("hello attachment", store.files().readExtractedText(session, fileId));

            var saved = store.appendMessages(session, List.of(userWithFiles(List.of(fileId)))).getFirst();
            messageId = saved.id;
            assertEquals(1, saved.files.size());
            assertEquals(fileId, saved.files.getFirst().id());
            assertThrows(IllegalArgumentException.class, () -> store.files().removeDraft(session, fileId));
            assertThrows(IllegalArgumentException.class, () -> store.appendMessages(session, List.of(userWithFiles(List.of(fileId)))));
        }
        try (var store = new ChatSessionStore(dir)) {
            var reloaded = store.getSession(session);
            assertEquals(messageId, reloaded.messages.getFirst().id);
            assertEquals(fileId, reloaded.messages.getFirst().files.getFirst().id());
            assertEquals(1, store.files().listForSession(session).size());
            store.beginDeletion(session);
            assertThrows(IllegalArgumentException.class, () -> store.files().readExtractedText(session, fileId));
        }
        try (var store = new ChatSessionStore(dir)) {
            assertNull(store.getSession(session));
            assertFalse(Files.exists(dir.resolve("chat-files").resolve(session).resolve(fileId)));
            assertFalse(Files.exists(dir.resolve("chat-files").resolve(session).resolve(fileId + ".txt")));
        }
    }

    @Test void rejectsCrossSessionBindDuplicatesAndOversizedFiles() throws Exception {
        try (var store = new ChatSessionStore(dir)) {
            String a = store.create(null).id;
            String b = store.create(null).id;
            var file = store.files().upload(a, utf8("session-a content"), "a.txt", "text/plain");
            assertThrows(IllegalArgumentException.class, () -> store.appendMessages(b, List.of(userWithFiles(List.of(file.id())))));
            assertTrue(store.getSession(b).messages.isEmpty());
            assertThrows(IllegalArgumentException.class, () -> store.appendMessages(a, List.of(userWithFiles(List.of(file.id(), file.id())))));
            assertThrows(IllegalArgumentException.class, () -> store.files().upload(a, utf8(""), "empty.txt", "text/plain"));
            assertThrows(IllegalArgumentException.class, () -> store.files().upload(a, new ByteArrayInputStream(new byte[ChatFileStore.MAX_BYTES + 1]), "huge.txt", "text/plain"));
            assertThrows(IllegalArgumentException.class, () -> store.files().readExtractedText(a, "../../secret"));
            var draft = store.files().upload(a, utf8("draft"), "draft.txt", "text/plain");
            store.files().removeDraft(a, draft.id());
            assertNull(store.files().detail(a, draft.id()));
        }
    }

    @Test void expiresOldDraftsWhileRetainingBoundFiles() throws Exception {
        try (var store = new ChatSessionStore(dir)) {
            String session = store.create(null).id;
            var bound = store.files().upload(session, utf8("keep me"), "keep.txt", "text/plain");
            var draft = store.files().upload(session, utf8("expire me"), "old.txt", "text/plain");
            store.appendMessages(session, List.of(userWithFiles(List.of(bound.id()))));
            store.documentTransaction(c -> {
                try (var s = c.createStatement()) {
                    s.executeUpdate("UPDATE chat_files SET created_at=0 WHERE message_id IS NULL");
                }
                return null;
            });
            store.files().cleanup();
            assertNotNull(store.files().detail(session, bound.id()));
            assertNull(store.files().detail(session, draft.id()));
        }
    }
}
