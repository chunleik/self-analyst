package com.selfanalyst.desktop.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SummarySnapshotStoreTest {

    @TempDir
    Path tempDir;

    @Test
    void oldVersionsAndWrongTimezonesAreNotAuthoritative() throws Exception {
        SummarySnapshotStore store = new SummarySnapshotStore(tempDir);
        Files.writeString(tempDir.resolve(SummarySnapshotStore.FILE_NAME),
                "{\"assembledAt\":\"2026-09-15T00:00:00Z\",\"current\":{\"headline\":\"old\"},\"timeline\":[]}");
        assertTrue(store.load().isEmpty());
        store.save(new SummarySnapshot("2026-09-15T00:00:00Z", "same-fingerprint", Map.of(), List.of(), Map.of(),
                com.selfanalyst.events.statistics.ActivityStatistics.VERSION,
                com.selfanalyst.events.statistics.ActivityCalendar.VERSION, "UTC"));
        assertTrue(store.load(java.time.ZoneId.of("Asia/Shanghai")).isEmpty());
        assertTrue(store.load(java.time.ZoneId.of("UTC")).isPresent());
    }

    @Test
    void roundTripSurvivesNewStoreInstance() {
        SummarySnapshot snapshot = new SummarySnapshot(
                Instant.parse("2026-09-06T04:00:00Z").toString(),
                "fp-1",
                Map.of("headline", "当前在写代码"),
                List.of(Map.of("key", "yesterday", "headline", "昨天在开会")),
                Map.of("type", "suggestion", "title", "减少切换"));

        SummarySnapshotStore writer = new SummarySnapshotStore(tempDir);
        writer.save(snapshot);

        SummarySnapshotStore reader = new SummarySnapshotStore(tempDir);
        SummarySnapshot loaded = reader.load().orElseThrow();
        assertEquals("fp-1", loaded.currentWindowFingerprint());
        assertEquals("当前在写代码", loaded.current().get("headline"));
        assertEquals("昨天在开会", loaded.timeline().get(0).get("headline"));
        assertEquals("suggestion", loaded.behaviorAdvice().get("type"));
    }

    @Test
    void missingAndCorruptFilesAreEmpty() throws Exception {
        SummarySnapshotStore store = new SummarySnapshotStore(tempDir);
        assertTrue(store.load().isEmpty());

        Files.writeString(tempDir.resolve(SummarySnapshotStore.FILE_NAME), "{not-json");
        assertTrue(store.load().isEmpty());
    }

    @Test
    void roundTripPersistsRepairTargetInstantsAsIsoStrings() throws Exception {
        Instant start = Instant.parse("2026-12-24T20:00:00Z");
        Instant end = Instant.parse("2026-12-25T04:00:00Z");
        var rootTarget = new com.selfanalyst.wiki.WikiRepairService.Target(
                "half-1", com.selfanalyst.wiki.WikiLevel.HALF_DAY, start, end, "Asia/Shanghai", 2L);
        var childTarget = new com.selfanalyst.wiki.WikiRepairService.Target(
                "hour-1", com.selfanalyst.wiki.WikiLevel.HOUR, start, start.plusSeconds(3600), "Asia/Shanghai", 1L);
        SummarySnapshot snapshot = new SummarySnapshot(
                Instant.parse("2026-12-25T05:57:26Z").toString(),
                "fp-repair",
                Map.of("headline", "当前活动"),
                List.of(Map.of(
                        "key", "morning",
                        "label", "上午",
                        "summaryStatus", Map.of(
                                "state", "failed",
                                "repairTarget", rootTarget,
                                "dependencies", List.of(Map.of(
                                        "state", "failed",
                                        "repairTarget", childTarget))))),
                Map.of("type", "empty"),
                com.selfanalyst.events.statistics.ActivityStatistics.VERSION,
                com.selfanalyst.events.statistics.ActivityCalendar.VERSION,
                "Asia/Shanghai");

        SummarySnapshotStore writer = new SummarySnapshotStore(tempDir);
        assertTrue(writer.save(snapshot));

        String raw = Files.readString(tempDir.resolve(SummarySnapshotStore.FILE_NAME));
        assertTrue(raw.contains("\"periodStart\" : \"2026-12-24T20:00:00Z\""));
        assertTrue(raw.contains("\"periodEnd\" : \"2026-12-25T04:00:00Z\""));

        SummarySnapshotStore reader = new SummarySnapshotStore(tempDir);
        SummarySnapshot loaded = reader.load(java.time.ZoneId.of("Asia/Shanghai")).orElseThrow();
        Map<?, ?> status = (Map<?, ?>) loaded.timeline().get(0).get("summaryStatus");
        Map<?, ?> restoredRoot = (Map<?, ?>) status.get("repairTarget");
        assertEquals("half-1", restoredRoot.get("entryId"));
        assertEquals("HALF_DAY", restoredRoot.get("level"));
        assertEquals("2026-12-24T20:00:00Z", restoredRoot.get("periodStart"));
        assertEquals("2026-12-25T04:00:00Z", restoredRoot.get("periodEnd"));
        assertEquals(2, ((Number) restoredRoot.get("revision")).intValue());
        List<?> deps = (List<?>) status.get("dependencies");
        Map<?, ?> restoredChild = (Map<?, ?>) ((Map<?, ?>) deps.get(0)).get("repairTarget");
        assertEquals("hour-1", restoredChild.get("entryId"));
        assertEquals("2026-12-24T21:00:00Z", restoredChild.get("periodEnd"));
    }
}
