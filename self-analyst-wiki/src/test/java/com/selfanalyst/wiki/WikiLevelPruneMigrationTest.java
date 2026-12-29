package com.selfanalyst.wiki;

import com.selfanalyst.wiki.semantic.WikiSemanticIndex;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class WikiLevelPruneMigrationTest {
    @TempDir Path dir;

    private final Instant dayStart = Instant.parse("2026-10-10T04:00:00Z");
    private final Instant noon = dayStart.plusSeconds(8 * 3600);
    private final Instant dayEnd = dayStart.plusSeconds(24 * 3600);

    private WikiEntry sample(String id, WikiLevel level, Instant start, Instant end) {
        return new WikiEntry(id, level, start, end, "UTC", WikiStatus.SUMMARIZED,
                "summary-" + id, "task-" + id, List.of(),
                new WikiEntry.WikiMetrics(120, 10, 1, List.of(), Map.of()),
                List.of(), "model", "prompt", 0, null, null, start, start, start);
    }

    private Path createV5Database() throws Exception {
        Path db = dir.resolve("llm-wiki.db");
        try (WikiStore store = new WikiStore(db)) {
            store.upsert(sample("h1", WikiLevel.HOUR, dayStart, dayStart.plusSeconds(3600)));
            store.upsert(sample("b1", WikiLevel.BIWEEK, dayStart, dayStart.plusSeconds(14 * 86400L)));
            store.upsert(sample("hd1", WikiLevel.HALF_DAY, dayStart, noon));
            store.upsert(sample("d1", WikiLevel.DAY, dayStart, dayEnd));
            store.upsert(sample("w1", WikiLevel.WEEK, dayStart, dayStart.plusSeconds(7 * 86400L)));
            store.upsert(sample("m1", WikiLevel.MONTH, dayStart, dayStart.plusSeconds(30 * 86400L)));
        }
        try (var conn = DriverManager.getConnection("jdbc:sqlite:" + db); var stmt = conn.createStatement()) {
            stmt.execute("INSERT INTO wiki_semantic_documents VALUES ('sd-h','h1','ENTRY_SUMMARY','HOUR','" + dayStart + "','" + dayStart.plusSeconds(3600) + "','h','m',2,'INDEXED',0,NULL,NULL,'" + dayStart + "','" + dayStart + "','" + dayStart + "')");
            stmt.execute("INSERT INTO wiki_semantic_documents VALUES ('sd-b','b1','ENTRY_SUMMARY','BIWEEK','" + dayStart + "','" + dayStart.plusSeconds(14 * 86400L) + "','h','m',2,'INDEXED',0,NULL,NULL,'" + dayStart + "','" + dayStart + "','" + dayStart + "')");
            stmt.execute("INSERT INTO wiki_semantic_documents VALUES ('sd-d','d1','ENTRY_SUMMARY','DAY','" + dayStart + "','" + dayEnd + "','h','m',2,'INDEXED',0,NULL,NULL,'" + dayStart + "','" + dayStart + "','" + dayStart + "')");
            stmt.execute("INSERT INTO wiki_repair_drafts VALUES ('draft-h','sess-h','h1',0,0,'unvalidated','{}','" + dayStart + "','" + dayStart + "')");
            stmt.execute("INSERT INTO wiki_repair_drafts VALUES ('draft-d','sess-d','d1',0,0,'unvalidated','{}','" + dayStart + "','" + dayStart + "')");
            stmt.execute("INSERT INTO wiki_repair_followups VALUES ('rep-h','h1',0,'" + dayStart + "')");
            stmt.execute("INSERT INTO wiki_repair_statements VALUES ('st-h','h1','rep-h',0,'{}','" + dayStart + "')");
            stmt.execute("INSERT INTO wiki_repair_revisions VALUES ('rv-h','rep-h','h1','idem-h',0,1,'{}','" + dayStart + "')");
            stmt.execute("DROP TABLE wiki_retired_period_keys");
            stmt.execute("PRAGMA user_version=5");
        }
        return db;
    }

    @Test
    void v5UpgradeCreatesVerifiedBackupPrunesRetiredLevelsPreservesAuditAndPurgesGenerationStore() throws Exception {
        Path db = createV5Database();
        String hourKey = WikiGenerationStore.periodKey("HOUR", dayStart, dayStart.plusSeconds(3600), "UTC");
        String biweekKey = WikiGenerationStore.periodKey("BIWEEK", dayStart, dayStart.plusSeconds(14 * 86400L), "UTC");
        String dayKey = WikiGenerationStore.periodKey("DAY", dayStart, dayEnd, "UTC");

        try (WikiGenerationStore gen = new WikiGenerationStore(dir.resolve("wiki-generation.db"))) {
            var limits = WikiGenerationStore.BudgetLimits.defaults();
            var rHour = gen.reserve(hourKey, "1".repeat(64), "a".repeat(64), 10, limits);
            gen.settle(rHour.callId(), 10L, 5L);
            var rDay = gen.reserve(dayKey, "2".repeat(64), "b".repeat(64), 10, limits);
            gen.settle(rDay.callId(), 10L, 5L);

            try (WikiStore store = new WikiStore(db)) {
                assertTrue(store.query(null, null, WikiLevel.HOUR).isEmpty());
                assertTrue(store.query(null, null, WikiLevel.BIWEEK).isEmpty());
                assertEquals(1, store.query(null, null, WikiLevel.HALF_DAY).size());
                assertEquals(1, store.query(null, null, WikiLevel.DAY).size());
                assertEquals(1, store.query(null, null, WikiLevel.WEEK).size());
                assertEquals(1, store.query(null, null, WikiLevel.MONTH).size());
                assertEquals(List.of("d1"), store.ontologySnapshot(10).stream().map(WikiEntry::id).toList());

                List<String> retired = store.retiredPeriodKeys();
                assertTrue(retired.contains(hourKey));
                assertTrue(retired.contains(biweekKey));
                assertEquals(2, retired.size());

                int deleted = gen.purgePeriods(retired);
                assertTrue(deleted >= 3);
                store.clearRetiredPeriodKeys();
                assertTrue(store.retiredPeriodKeys().isEmpty());
            }

            assertEquals(0, gen.snapshot(hourKey).calls());
            assertEquals(1, gen.snapshot(dayKey).calls());
        }

        // Verify backup is intact v5 with retired rows preserved
        Path backup = db.resolveSibling("llm-wiki.db.before-level-prune-v6.bak");
        assertTrue(Files.isRegularFile(backup));
        try (var conn = DriverManager.getConnection("jdbc:sqlite:" + backup); var stmt = conn.createStatement()) {
            try (var r = stmt.executeQuery("PRAGMA user_version")) { assertEquals(5, r.getInt(1)); }
            try (var r = stmt.executeQuery("SELECT count(*) FROM wiki_entries WHERE level IN ('HOUR','BIWEEK')")) { assertEquals(2, r.getInt(1)); }
        }

        // Verify active v6 removed semantic docs & orphan drafts/followups while keeping immutable audit tables
        try (var conn = DriverManager.getConnection("jdbc:sqlite:" + db); var stmt = conn.createStatement()) {
            try (var r = stmt.executeQuery("PRAGMA user_version")) { assertEquals(6, r.getInt(1)); }
            try (var r = stmt.executeQuery("SELECT count(*) FROM wiki_semantic_documents WHERE level IN ('HOUR','BIWEEK')")) { assertEquals(0, r.getInt(1)); }
            try (var r = stmt.executeQuery("SELECT count(*) FROM wiki_semantic_documents WHERE level='DAY'")) { assertEquals(1, r.getInt(1)); }
            try (var r = stmt.executeQuery("SELECT count(*) FROM wiki_repair_drafts")) { assertEquals(1, r.getInt(1)); }
            try (var r = stmt.executeQuery("SELECT count(*) FROM wiki_repair_followups")) { assertEquals(0, r.getInt(1)); }
            try (var r = stmt.executeQuery("SELECT count(*) FROM wiki_repair_statements")) { assertEquals(1, r.getInt(1)); }
            try (var r = stmt.executeQuery("SELECT count(*) FROM wiki_repair_revisions")) { assertEquals(1, r.getInt(1)); }
        }
    }

    @Test
    void corruptExistingV6BackupRefusesMigrationAndPreservesV5Database() throws Exception {
        Path db = createV5Database();
        Path backup = db.resolveSibling("llm-wiki.db.before-level-prune-v6.bak");
        Files.writeString(backup, "corrupt backup bytes");
        assertThrows(RuntimeException.class, () -> new WikiStore(db));
        assertEquals("corrupt backup bytes", Files.readString(backup));
        try (var conn = DriverManager.getConnection("jdbc:sqlite:" + db); var stmt = conn.createStatement();
             var r = stmt.executeQuery("PRAGMA user_version")) {
            assertEquals(5, r.getInt(1));
        }
    }

    @Test
    void semanticIndexDeleteByLevelsRemovesOnlyRetiredLevels() throws Exception {
        try (WikiSemanticIndex index = new WikiSemanticIndex(dir.resolve("sem-index"), 2)) {
            float[] vec = {1f, 0f};
            index.indexDocument("dh", "h1", "ENTRY_SUMMARY", WikiLevel.HOUR, dayStart, dayStart.plusSeconds(3600), "h", "h", "h", "h", vec);
            index.indexDocument("db", "b1", "ENTRY_SUMMARY", WikiLevel.BIWEEK, dayStart, dayEnd, "b", "b", "b", "b", vec);
            index.indexDocument("dd", "d1", "ENTRY_SUMMARY", WikiLevel.DAY, dayStart, dayEnd, "d", "d", "d", "d", vec);
            index.deleteByLevels(List.of("HOUR", "BIWEEK"));
            // Second call is idempotent
            index.deleteByLevels(List.of("HOUR", "BIWEEK"));
            var hits = index.search(vec, 10, null, null, null);
            assertEquals(1, hits.size());
            assertEquals("DAY", hits.getFirst().level());
        }
    }

    @Test
    void wikiLevelActiveHelpersRejectRetiredValues() {
        assertEquals(List.of(WikiLevel.HALF_DAY, WikiLevel.DAY, WikiLevel.WEEK, WikiLevel.MONTH), WikiLevel.activeLevels());
        assertFalse(WikiLevel.HOUR.isActive());
        assertFalse(WikiLevel.BIWEEK.isActive());
        assertTrue(WikiLevel.HALF_DAY.isActive());
        assertThrows(IllegalArgumentException.class, () -> WikiLevel.parseActive("HOUR"));
        assertThrows(IllegalArgumentException.class, () -> WikiLevel.parseActive("BIWEEK"));
        assertEquals(WikiLevel.DAY, WikiLevel.parseActive(" day "));
    }
}
