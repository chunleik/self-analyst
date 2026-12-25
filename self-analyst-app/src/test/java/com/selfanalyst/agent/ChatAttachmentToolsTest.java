package com.selfanalyst.agent;

import com.selfanalyst.desktop.store.ChatFileStore;
import com.selfanalyst.desktop.store.ChatSessionStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ChatAttachmentToolsTest {

    @TempDir Path dir;

    private static ByteArrayInputStream utf8(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
    }

    @Test void hybridFormattingInlinesSmallFilesAndPreviewsLargeFiles() throws Exception {
        try (var store = new ChatSessionStore(dir)) {
            String session = store.create(null).id;
            var small = store.files().upload(session, utf8("short note content"), "small.md", "text/markdown");
            var largeText = "HEADER-START\n" + "x".repeat(ChatFileStore.INLINE_SINGLE_MAX_CHARS + 2000) + "\nNEEDLE-END";
            var large = store.files().upload(session, utf8(largeText), "large.log", "text/plain");

            String formatted = SelfAnalystAgent.formatAttachedFiles(session, List.of(small, large), store.files());
            assertTrue(formatted.contains("<attached_file fileId=\"" + small.id() + "\""));
            assertTrue(formatted.contains("short note content"));
            assertTrue(formatted.contains("<attached_file_preview fileId=\"" + large.id() + "\""));
            assertTrue(formatted.contains("read_chat_attachment"));
            assertFalse(formatted.contains("NEEDLE-END"));
        }
    }

    @Test @SuppressWarnings("unchecked")
    void toolsListReadPaginateSearchAndIsolateSessions() throws Exception {
        try (var store = new ChatSessionStore(dir)) {
            String sessionA = store.create(null).id;
            String sessionB = store.create(null).id;
            String content = "Intro line.\n" + "a".repeat(3000) + "\nTargetKeyword: quarterly-revenue=999\n" + "b".repeat(4000);
            var uploaded = store.files().upload(sessionA, utf8(content), "report.txt", "text/plain");
            var msg = new ChatSessionStore.Message();
            msg.role = "user";
            msg.status = "sent";
            msg.content = "Check report";
            msg.fileIds = List.of(uploaded.id());
            store.appendMessages(sessionA, List.of(msg));

            var tools = new ChatAttachmentTools(store.files());
            var execA = new ChatAttachmentExecution(sessionA, true);
            var execB = new ChatAttachmentExecution(sessionB, true);

            Map<String, Object> listed = tools.listAttachments(execA).block();
            assertNotNull(listed);
            var list = (List<ChatFileStore.SessionAttachment>) listed.get("attachments");
            assertEquals(1, list.size());
            assertEquals("report.txt", list.getFirst().filename());

            Map<String, Object> page1 = tools.readAttachment(uploaded.id(), 0, 1000, execA).block();
            assertNotNull(page1);
            assertEquals(1000, page1.get("returnedChars"));
            assertEquals(true, page1.get("hasMore"));
            assertEquals(1000, page1.get("nextOffset"));

            Map<String, Object> search = tools.searchAttachment(uploaded.id(), "targetkeyword", 5, execA).block();
            assertNotNull(search);
            var matches = (List<Map<String, Object>>) search.get("matches");
            assertEquals(1, matches.size());
            assertTrue(String.valueOf(matches.getFirst().get("excerpt")).contains("quarterly-revenue=999"));

            assertThrows(IllegalArgumentException.class,
                    () -> tools.readAttachment(uploaded.id(), 0, 500, execB).block());
            assertThrows(IllegalArgumentException.class,
                    () -> tools.listAttachments(null).block());
        }
    }
}
