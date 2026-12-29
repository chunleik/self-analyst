package com.selfanalyst.wiki;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class WikiToolsTest {

    @Test
    void pendingBudgetReasonAndCountersRemainVisibleWithoutPrivateConfiguration() throws Exception {
        var entry = new WikiEntry("budget-entry", WikiLevel.HALF_DAY, t1, t2, tz.getId(), WikiStatus.PENDING,
                null, null, List.of(), new WikiEntry.WikiMetrics(0, 0, 0, List.of(), Map.of()), List.of(),
                null, null, 0, null, null, t1, t1, null);
        store.upsert(entry);
        store.markGenerationFailure(entry, null, Map.of("state", "period_budget", "reason", "WIKI_PERIOD_BUDGET_EXHAUSTED",
                "calls", 12, "maxCalls", 12, "tokens", 200000, "maxTokens", 256000,
                "configurationStamp", "PRIVATE_CONFIG"), Instant.parse("9999-12-31T00:00:00Z"), false);
        String result = tools.queryWiki(t1.toString(), t2.toString(), "HALF_DAY");
        assertTrue(result.contains("generationProgress")); assertTrue(result.contains("period_budget"));
        assertFalse(result.contains("PRIVATE_CONFIG"));
        var status = new com.fasterxml.jackson.databind.ObjectMapper().readTree(tools.wikiStatus(t1.toString(), t2.toString()));
        assertEquals(1, status.path("HALF_DAY").path("paused").asInt());
        assertFalse(status.has("HOUR"));
        assertFalse(status.has("BIWEEK"));
    }

    @TempDir
    Path tempDir;

    private WikiStore store;
    private WikiTools tools;
    private final ZoneId tz = ZoneId.systemDefault();
    private final Instant t1 = Instant.parse("2026-06-01T10:00:00Z");
    private final Instant t2 = Instant.parse("2026-06-01T11:00:00Z");

    @BeforeEach
    void setUp() {
        store = new WikiStore(tempDir.resolve("test-tools.db"));
        tools = new WikiTools(store);
    }

    @AfterEach
    void tearDown() {
        if (store != null) {
            store.close();
        }
    }

    @Test
    void shouldAutoSelectLevelByRange() {
        // ≤2d → HALF_DAY (including short 4h range)
        Instant shortEnd = t1.plusSeconds(4 * 3600);
        String result = tools.queryWiki(t1.toString(), shortEnd.toString(), null);
        assertTrue(result.contains("entries"));

        // >6h ≤2d → HALF_DAY
        Instant medEnd = t1.plusSeconds(48 * 3600);
        result = tools.queryWiki(t1.toString(), medEnd.toString(), null);
        assertTrue(result.contains("entries"));

        // >2d ≤14d → DAY
        Instant longEnd = t1.plusSeconds(10 * 24 * 3600L);
        result = tools.queryWiki(t1.toString(), longEnd.toString(), null);
        assertTrue(result.contains("entries"));

        // Retired explicit levels are rejected clearly
        String retiredHour = tools.queryWiki(t1.toString(), shortEnd.toString(), "HOUR");
        assertTrue(retiredHour.contains("Invalid level"));
        assertTrue(retiredHour.contains("HALF_DAY, DAY, WEEK, MONTH"));
        String retiredBiweek = tools.queryWiki(t1.toString(), longEnd.toString(), "BIWEEK");
        assertTrue(retiredBiweek.contains("Invalid level"));
        String retiredSemantic = tools.semanticSearchWiki("test", null, null, "HOUR", 5);
        assertTrue(retiredSemantic.contains("fallbackSuggestion"));
    }

    @Test
    void shouldRespectExplicitLevel() {
        store.upsert(new WikiEntry("id-1", WikiLevel.HALF_DAY, t1, t2, tz.getId(), WikiStatus.SUMMARIZED,
                "test summary", "test task", List.of(),
                new WikiEntry.WikiMetrics(3600, 0, 5, List.of(), Map.of()),
                List.of(), "test-model", "wiki-v1", 0, null, null,
                Instant.now(), Instant.now(), Instant.now()));

        String result = tools.queryWiki(t1.toString(), t2.plusSeconds(3600).toString(), "HALF_DAY");
        assertTrue(result.contains("test summary"));
    }

    @Test
    void shouldReportPendingAndFailedRanges() {
        store.upsert(new WikiEntry("id-p", WikiLevel.HALF_DAY, t1, t2, tz.getId(), WikiStatus.PENDING,
                null, null, List.of(),
                new WikiEntry.WikiMetrics(0, 0, 0, List.of(), Map.of()),
                List.of(), null, null, 0, null, null,
                Instant.now(), Instant.now(), null));

        store.upsert(new WikiEntry("id-f", WikiLevel.HALF_DAY, t2, Instant.parse("2026-06-01T12:00:00Z"),
                tz.getId(), WikiStatus.FAILED, null, null, List.of(),
                new WikiEntry.WikiMetrics(0, 0, 0, List.of(), Map.of()),
                List.of(), null, null, 1, null, "timeout",
                Instant.now(), Instant.now(), null));

        String result = tools.queryWiki(t1.toString(),
                Instant.parse("2026-06-01T13:00:00Z").toString(), "HALF_DAY");
        assertTrue(result.contains("pending"));
    }

    @Test
    void shouldReturnSemanticSearchFallbackWhenNotAvailable() {
        String result = tools.semanticSearchWiki("test query", null, null, null, 0);
        assertTrue(result.contains("fallbackSuggestion"));
        assertTrue(result.contains("queryWiki"));
    }

    @Test
    void shouldReportHasSemanticIndexFalse() {
        assertFalse(tools.hasSemanticIndex());
    }
    @Test
    void repairedStatementsRoundTripAndSemanticSearchRejectsOldContent() throws Exception {
        String sourceId = "user_statement:synthetic-query";
        var segment = new WikiEntry.TaskSegment("部署", "已完成甲服务部署。", List.of("用户确认陈述"), List.of(),
                "medium", List.of(sourceId), "user_confirmed");
        var source = new WikiEvidencePolicy.ConfirmedSource(segment.title(), segment.summary(), List.of(sourceId), List.of("repaired"));
        var entry = new WikiEntry("repaired", WikiLevel.HALF_DAY, t1, t2, "UTC", WikiStatus.SUMMARIZED,
                segment.summary(), segment.title(), List.of(segment), new WikiEntry.WikiMetrics(90, 0, 0, List.of(),
                Map.of(WikiEvidencePolicy.PROVENANCE_KEY, Map.of(sourceId, source))), List.of(), "repair", "v10", 0,
                null, null, t1, t2, t2);
        store.upsert(entry);
        String query = tools.queryWiki(t1.toString(), t2.toString(), "HALF_DAY");
        assertTrue(query.contains(sourceId)); assertTrue(query.contains("user_confirmed"));
        try (var index = new com.selfanalyst.wiki.semantic.WikiSemanticIndex(tempDir.resolve("semantic"), 2)) {
            float[] vector = {1f, 0f};
            // Old vector documents for the same entry must not surface their stale assertions.
            index.indexDocument("old", entry.id(), "ENTRY_SUMMARY", entry.level(), t1, t2,
                    "旧的未经确认表述", "旧的未经确认表述", "旧主题", "旧的未经确认表述", vector);
            var semantic = new WikiTools(store, index, texts -> List.of(vector), 8);
            var json = new com.fasterxml.jackson.databind.ObjectMapper();
            assertTrue(json.readTree(semantic.semanticSearchWiki("部署", null, null, null, 8)).path("results").isEmpty());
            String canonical = entry.summary() + " " + entry.primaryTask() + " HALF_DAY level summary 2026-06-01 10:00 to 2026-06-01 11:00 "
                    + segment.title() + " source:user_confirmed (user self-report)";
            index.indexDocument("new", entry.id(), "ENTRY_SUMMARY", entry.level(), t1, t2,
                    canonical, entry.summary(), entry.primaryTask(), canonical, vector);
            var result = json.readTree(semantic.semanticSearchWiki("部署", null, null, null, 8)).path("results");
            assertEquals(1, result.size());
            assertEquals("user_confirmed", result.get(0).path("taskSegments").get(0).path("claimType").asText());
            assertTrue(result.get(0).path("userStatementProvenance").has(sourceId));
        }
    }

}
