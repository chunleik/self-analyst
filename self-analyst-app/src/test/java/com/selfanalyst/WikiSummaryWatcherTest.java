package com.selfanalyst;

import com.selfanalyst.events.model.Bucket;
import com.selfanalyst.events.model.Event;
import com.selfanalyst.events.store.BucketStore;
import com.selfanalyst.events.store.Database;
import com.selfanalyst.events.store.EventStore;
import com.selfanalyst.events.store.PulseTimeConfig;
import com.selfanalyst.wiki.WikiLevel;
import com.selfanalyst.wiki.WikiStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Method;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class WikiSummaryWatcherTest {

    @Test
    void timelineBucketsUseWikiPrefixNotWatcherAndRejectRetiredLevels() {
        assertEquals("wiki", WikiSummaryWatcher.CLIENT);
        String halfday = WikiSummaryWatcher.timelineBucketId(WikiLevel.HALF_DAY, "testhost");
        String daily = WikiSummaryWatcher.timelineBucketId(WikiLevel.DAY, "testhost");
        assertEquals("wiki-halfday_testhost", halfday);
        assertEquals("wiki-daily_testhost", daily);
        assertFalse(halfday.startsWith("aw-watcher-"));
        assertTrue(daily.startsWith("wiki-"));
        assertThrows(IllegalArgumentException.class, () -> WikiSummaryWatcher.timelineBucketId(WikiLevel.HOUR, "testhost"));
        assertThrows(IllegalArgumentException.class, () -> WikiSummaryWatcher.timelineBucketId(WikiLevel.BIWEEK, "testhost"));
    }

    @Test
    void syncRemovesLegacyHourlyBucketIdempotently(@TempDir Path dir) throws Exception {
        Database db = new Database(dir.resolve("events"));
        BucketStore buckets = new BucketStore(db);
        EventStore events = new EventStore(db, PulseTimeConfig.DEFAULT);
        String host = java.net.InetAddress.getLocalHost().getHostName();
        String legacyId = "wiki-hourly_" + host;
        buckets.create(Bucket.create(legacyId, "legacy", "summary", "wiki", host));
        events.insertEvent(legacyId, new Event(Instant.parse("2026-10-01T01:00:00Z"), 3600, Map.of("title", "old")));
        try (WikiStore wiki = new WikiStore(dir.resolve("wiki.db"))) {
            WikiSummaryWatcher watcher = new WikiSummaryWatcher(wiki, buckets, events);
            Method sync = WikiSummaryWatcher.class.getDeclaredMethod("sync");
            sync.setAccessible(true);
            sync.invoke(watcher);
            assertTrue(buckets.get(legacyId).isEmpty());
            // Re-running sync is idempotent
            sync.invoke(watcher);
            assertTrue(buckets.get(legacyId).isEmpty());
        } finally {
            db.close();
        }
    }
}
