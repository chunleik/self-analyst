package com.selfanalyst.desktop.service;

import com.selfanalyst.events.model.Event;
import com.selfanalyst.events.statistics.ActivityCalendar;
import com.selfanalyst.events.statistics.ActivityStatistics;
import com.selfanalyst.events.store.EventStore;
import com.selfanalyst.memory.GrowthProfile;
import com.selfanalyst.memory.MemoryStore;
import com.selfanalyst.wiki.WikiLevel;
import com.selfanalyst.wiki.WikiPeriod;
import com.selfanalyst.wiki.WikiTitleSampler;

import java.net.InetAddress;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.time.format.DateTimeFormatter;
import java.util.Set;
import java.util.Comparator;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Produces local-only summary data from AW events without requiring an LLM.
 * <p>
 * Queries window and AFK buckets, computes per-period statistics, and formats
 * them as structured "local facts" suitable for direct display or later LLM enrichment.
 */
public class SummaryService implements SummaryFactSource {

    private static final DateTimeFormatter ISO = DateTimeFormatter.ISO_INSTANT;
    private static final ZoneId ZONE = ZoneId.systemDefault();
    static final int TITLE_FACT_BUDGET_CHARS = 4000;

    private final com.selfanalyst.i18n.Lang lang;
    private String message(String key) { return com.selfanalyst.i18n.Messages.text(lang, key); }
    private String duration(double seconds) { return formatDuration(seconds, lang); }
    private final EventStore eventStore;
    private final MemoryStore memoryStore;
    private final String windowBucket;
    private final String afkBucket;
    private final String contentBucket;
    private final java.util.function.Supplier<com.selfanalyst.wiki.WikiPrivacyPolicy> privacy;

    public SummaryService(EventStore eventStore, MemoryStore memoryStore) { this(eventStore, memoryStore, com.selfanalyst.i18n.Lang.chinese()); }
    public SummaryService(EventStore eventStore, MemoryStore memoryStore, com.selfanalyst.i18n.Lang lang) {
        this(eventStore, memoryStore, lang, com.selfanalyst.wiki.WikiPrivacyPolicy.none());
    }

    public SummaryService(EventStore eventStore, MemoryStore memoryStore, com.selfanalyst.i18n.Lang lang,
                          com.selfanalyst.wiki.WikiPrivacyPolicy privacy) {
        this(eventStore, memoryStore, lang,
                () -> privacy == null ? com.selfanalyst.wiki.WikiPrivacyPolicy.none() : privacy);
    }

    public SummaryService(EventStore eventStore, MemoryStore memoryStore, com.selfanalyst.i18n.Lang lang,
                          java.util.function.Supplier<com.selfanalyst.wiki.WikiPrivacyPolicy> privacy) {
        this.lang = lang;
        this.eventStore = eventStore;
        this.memoryStore = memoryStore;
        this.privacy = Objects.requireNonNull(privacy);
        String host = getHostname();
        this.windowBucket = "watcher-window_" + host;
        this.afkBucket = "watcher-afk_" + host;
        this.contentBucket = "watcher-content_" + host;
    }

    @Override
    public com.selfanalyst.wiki.WikiPrivacyPolicy privacyPolicy() {
        return Objects.requireNonNull(privacy.get());
    }

    String windowBucket() {
        return windowBucket;
    }

    String afkBucket() {
        return afkBucket;
    }

    String contentBucket() {
        return contentBucket;
    }

    // ── Public API ───────────────────────────────────────────────

    /** Current activity snapshot (last ~2 hours). */
    public LocalFacts getCurrentStatus() {
        return getCurrentStatus(Instant.now());
    }

    public LocalFacts getCurrentStatus(Instant now) {
        Instant twoHoursAgo = now.minus(Duration.ofHours(2));
        return currentWindowFacts(twoHoursAgo, now, message("period.now"));
    }

    @Override
    public LocalFacts currentStatus(Instant now) {
        return getCurrentStatus(now);
    }

    /** Local facts for an arbitrary period, without LLM enhancement. */
    public LocalFacts factsFor(Instant start, Instant end, String label) {
        return computeFacts(start, end, label);
    }

    @Override
    public LocalFacts currentWindowFacts(Instant start, Instant end, String label) {
        return computeFacts(start, end, label, true);
    }

    /** Timeline entries for multiple periods. */
    public List<TimelineEntry> getTimeline() {
        return new SummaryWindowClassifier().slots(Instant.now(), lang).stream()
                .map(slot -> new TimelineEntry(slot.key(), slot.label(),
                        computeFacts(slot.start(), slot.end(), slot.label())))
                .toList();
    }

    /**
     * Computes multi-day behavior comparison data for advice generation.
     * Compares the most recent ~3 days against the preceding ~4 days.
     */
    @Override
    public BehaviorData behaviorData() {
        return getBehaviorData();
    }

    public BehaviorData getBehaviorData() {
        return getBehaviorData(Instant.now());
    }

    BehaviorData getBehaviorData(Instant now) {
        Instant sevenDaysAgo = now.minus(7, ChronoUnit.DAYS);

        var ranges = queryRanges(sevenDaysAgo, now);
        var statistics = statistics(ranges, sevenDaysAgo, now);
        if (statistics.estimated() || !"complete".equals(ranges.get(windowBucket).status())
                || !"complete".equals(ranges.get(afkBucket).status())) {
            return new BehaviorData(0, 0, 0, 0, 0, 0, 0, List.of());
        }
        List<Event> windowEvents = splitAtDayAndEvening(statistics.activeEvents());

        if (windowEvents.isEmpty()) {
            return new BehaviorData(0, 0, 0, 0, 0, 0, 0, List.of());
        }

        // Group events by local date
        Map<LocalDate, List<Event>> byDay = new LinkedHashMap<>();
        for (Event e : windowEvents) {
            LocalDate day = ActivityCalendar.date(e.timestamp(), ZONE);
            byDay.computeIfAbsent(day, k -> new ArrayList<>()).add(e);
        }

        List<LocalDate> sortedDays = new ArrayList<>(byDay.keySet());
        sortedDays.sort(Comparator.naturalOrder());

        int totalDays = sortedDays.size();

        // Split into recent (last half, min 1) and baseline (first half)
        int splitIdx = Math.max(1, totalDays / 2);
        List<LocalDate> recentDaysList = sortedDays.subList(Math.max(0, totalDays - splitIdx), totalDays);
        List<LocalDate> baselineDaysList = sortedDays.subList(0, Math.max(0, totalDays - splitIdx));

        // Compute per-period stats
        double recentEntertainment = 0;
        double recentEvening = 0;
        int recentSwitches = 0;
        for (LocalDate day : recentDaysList) {
            recentSwitches += statistics(ranges, ActivityCalendar.start(day, ZONE),
                    ActivityCalendar.start(day.plusDays(1), ZONE)).switchCount();
            for (Event e : byDay.get(day)) {
                if (e.duration() <= 0) continue;
                String app = extractApp(e.data());
                if (isEntertainmentApp(app)) {
                    recentEntertainment += e.duration();
                    ZonedDateTime eventTime = e.timestamp().atZone(ZONE);
                    if (eventTime.getHour() >= 22 || eventTime.getHour() < 4) {
                        recentEvening += e.duration();
                    }
                }
            }
        }

        double baselineEntertainment = 0;
        double baselineEvening = 0;
        int baselineSwitches = 0;
        for (LocalDate day : baselineDaysList) {
            baselineSwitches += statistics(ranges, ActivityCalendar.start(day, ZONE),
                    ActivityCalendar.start(day.plusDays(1), ZONE)).switchCount();
            for (Event e : byDay.get(day)) {
                if (e.duration() <= 0) continue;
                String app = extractApp(e.data());
                if (isEntertainmentApp(app)) {
                    baselineEntertainment += e.duration();
                    ZonedDateTime eventTime = e.timestamp().atZone(ZONE);
                    if (eventTime.getHour() >= 22 || eventTime.getHour() < 4) {
                        baselineEvening += e.duration();
                    }
                }
            }
        }

        int recentDayCount = Math.max(1, recentDaysList.size());
        int baselineDayCount = Math.max(1, baselineDaysList.size());

        // Top entertainment apps (across all days)
        Map<String, Double> entAppDurations = new LinkedHashMap<>();
        for (Event e : windowEvents) {
            if (e.duration() <= 0) continue;
            String app = extractApp(e.data());
            if (isEntertainmentApp(app)) {
                entAppDurations.merge(app, e.duration(), Double::sum);
            }
        }
        List<String> topEntApps = entAppDurations.entrySet().stream()
                .sorted(Map.Entry.<String, Double>comparingByValue().reversed())
                .limit(5)
                .map(e -> e.getKey() + " " + duration(e.getValue()))
                .toList();

        return new BehaviorData(
                totalDays,
                recentEntertainment / 60.0 / recentDayCount,
                baselineEntertainment / 60.0 / baselineDayCount,
                recentEvening / 60.0 / recentDayCount,
                baselineEvening / 60.0 / baselineDayCount,
                recentSwitches / recentDayCount,
                baselineSwitches / baselineDayCount,
                topEntApps
        );
    }

    // ── Compute helpers ──────────────────────────────────────────

    private LocalFacts computeFacts(Instant start, Instant end, String label) {
        return computeFacts(start, end, label, false);
    }

    private LocalFacts computeFacts(Instant start, Instant end, String label, boolean includeTitles) {
        var privacy = Objects.requireNonNull(this.privacy.get());
        var ranges = queryRanges(start, end, includeTitles);
        var statistics = statistics(ranges, start, end);
        WikiTitleSampler.Selection titleFacts = includeTitles
                ? WikiTitleSampler.sample(new WikiPeriod(WikiLevel.HALF_DAY, start, end, ZONE.getId()),
                        statistics.activeEvents(), ranges.get(windowBucket).events(),
                        ranges.get(contentBucket).events(), TITLE_FACT_BUDGET_CHARS, privacy)
                : emptyTitleFacts();
        if (includeTitles) {
            Map<String, Object> titleCoverage = new LinkedHashMap<>(titleFacts.coverage());
            titleCoverage.put("privacyFingerprint", privacy.fingerprint());
            titleCoverage.put("contentStatus", ranges.get(contentBucket).status());
            Map<String, Double> appSeconds = new LinkedHashMap<>();
            statistics.apps().entrySet().stream()
                    .sorted(Map.Entry.<String, Double>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
                    .limit(5).forEach(entry -> appSeconds.put(entry.getKey(), entry.getValue()));
            titleCoverage.put("appSeconds", Collections.unmodifiableMap(appSeconds));
            titleFacts = new WikiTitleSampler.Selection(titleFacts.facts(), titleFacts.jsonLines(),
                    Collections.unmodifiableMap(titleCoverage));
        }
        Map<String, Double> appDurations = statistics.apps();
        Map<String, Map<String, Double>> appTitleDurations = statistics.titles();
        double effectiveActive = statistics.activeSeconds();
        double afkTime = statistics.afkSeconds();
        String coverage = "failed".equals(ranges.get(windowBucket).status()) ? "failed"
                : statistics.estimated() || !"complete".equals(ranges.get(afkBucket).status()) ? "estimated" : "complete";

        // Top apps (sorted by duration desc, max 5)
        List<String> topApps = appDurations.entrySet().stream()
                .sorted(Map.Entry.<String, Double>comparingByValue().reversed())
                .limit(5)
                .map(e -> e.getKey() + " " + duration(e.getValue()))
                .toList();

        // Headline: show top app + its most-used window title
        String headline;
        if (topApps.isEmpty()) {
            headline = "failed".equals(coverage) ? message("local.queryFailed")
                    : statistics.unknownSeconds() > 0 ? message("local.unknownOnly")
                    : statistics.windowCount() > 0 ? message("local.inactiveOnly")
                    : message("local.empty").formatted(label);
        } else {
            Map.Entry<String, Double> topAppEntry = appDurations.entrySet().stream()
                    .max(Map.Entry.comparingByValue())
                    .orElseThrow();
            String topAppName = topAppEntry.getKey();
            String topTitle = appTitleDurations.getOrDefault(topAppName, Map.of())
                    .entrySet().stream()
                    .max(Map.Entry.comparingByValue())
                    .map(e -> abbreviate(e.getKey(), 40))
                    .orElse("");
            String titleSuffix = topTitle.isEmpty() ? "" : " (" + topTitle + ")";
            headline = message("local.headline").formatted(topAppName, titleSuffix, duration(topAppEntry.getValue()));
        }

        // Evidence lines
        List<String> evidence = new ArrayList<>();
        if (!topApps.isEmpty()) {
            evidence.add(message("local.apps").formatted(String.join(", ", topApps)));
        }
        // Top 3 window titles for the leading app
        String leadingApp = appDurations.entrySet().stream()
                .max(Map.Entry.comparingByValue())
                .map(Map.Entry::getKey)
                .orElse(null);
        if (leadingApp != null) {
            List<String> topTitles = appTitleDurations.getOrDefault(leadingApp, Map.of())
                    .entrySet().stream()
                    .sorted(Map.Entry.<String, Double>comparingByValue().reversed())
                    .limit(3)
                    .map(e -> abbreviate(e.getKey(), 50) + " " + duration(e.getValue()))
                    .toList();
            if (!topTitles.isEmpty()) {
                evidence.add(message("local.windows").formatted(String.join("; ", topTitles)));
            }
        }
        evidence.add(message("local.activity").formatted(duration(effectiveActive), duration(afkTime)));
        evidence.add(message("local.switches").formatted(statistics.switchCount()));
        if (statistics.unknownSeconds() > 0) evidence.add(message("local.unknownActivity").formatted(duration(statistics.unknownSeconds())));
        if ("estimated".equals(coverage)) evidence.add(message("local.estimated"));
        if ("failed".equals(coverage)) evidence.add(message("local.queryFailed"));

        // Build goal context if memory is available
        String goalContext = "";
        if (memoryStore != null) {
            GrowthProfile profile = memoryStore.profile();
            List<GrowthProfile.Goal> activeGoals = profile.getGoals().stream()
                    .filter(GrowthProfile.Goal::active).toList();
            if (!activeGoals.isEmpty()) {
                goalContext = message("local.goals").formatted(activeGoals.size(), activeGoals.stream().map(GrowthProfile.Goal::description).collect(Collectors.joining(", ")));
            }
        }

        return new LocalFacts(headline, evidence, topApps,
                duration(effectiveActive), duration(afkTime),
                statistics.switchCount(), goalContext, statistics.unknownSeconds(), coverage, titleFacts);
    }

    private Map<String, EventStore.EventRange> queryRanges(Instant start, Instant end) {
        return queryRanges(start, end, false);
    }

    private Map<String, EventStore.EventRange> queryRanges(Instant start, Instant end, boolean includeTitles) {
        List<String> buckets = includeTitles ? List.of(windowBucket, "aw-" + windowBucket,
                afkBucket, "aw-" + afkBucket, contentBucket, "aw-" + contentBucket)
                : List.of(windowBucket, afkBucket);
        try {
            Map<String, EventStore.EventRange> ranges = eventStore.queryIntersecting(buckets, start, end);
            if (!includeTitles) return ranges;
            Map<String, EventStore.EventRange> selected = new LinkedHashMap<>();
            for (String bucket : List.of(windowBucket, afkBucket, contentBucket)) {
                EventStore.EventRange range = ranges.get(bucket);
                // Match Wiki's source selection: an existing product bucket remains authoritative,
                // including empty or failed reads. Imported buckets only replace a missing source.
                if ("missing".equals(range.status())) range = ranges.get("aw-" + bucket);
                selected.put(bucket, range);
            }
            return selected;
        } catch (Exception error) {
            var failed = new EventStore.EventRange(List.of(), "failed");
            Map<String, EventStore.EventRange> ranges = new LinkedHashMap<>();
            buckets.forEach(bucket -> ranges.put(bucket, failed));
            return ranges;
        }
    }

    private static WikiTitleSampler.Selection emptyTitleFacts() {
        return new WikiTitleSampler.Selection(List.of(), "", Map.of());
    }

    private ActivityStatistics.Result statistics(Map<String, EventStore.EventRange> ranges, Instant start, Instant end) {
        return ActivityStatistics.compute(ranges.get(windowBucket).events(), ranges.get(afkBucket).events(), start, end);
    }

    private static List<Event> splitAtDayAndEvening(List<Event> events) {
        List<Event> result = new ArrayList<>();
        for (Event event : events) {
            Instant cursor = event.timestamp(), end = ActivityStatistics.end(event);
            while (cursor.isBefore(end)) {
                LocalDate day = ActivityCalendar.date(cursor, ZONE);
                Instant next = ActivityCalendar.start(day.plusDays(1), ZONE);
                Instant evening = day.atTime(22, 0).atZone(ZONE).toInstant();
                if (evening.isAfter(cursor) && evening.isBefore(next)) next = evening;
                if (next.isAfter(end)) next = end;
                result.add(new Event(cursor, Duration.between(cursor, next).toNanos() / 1e9, event.data()));
                cursor = next;
            }
        }
        return result;
    }

    private static String extractApp(Map<String, Object> data) {
        if (data == null) return "unknown";
        Object app = data.get("app");
        return app != null ? app.toString() : "unknown";
    }

    private static String extractTitle(Map<String, Object> data) {
        if (data == null) return "";
        Object title = data.get("title");
        return title != null ? title.toString().trim() : "";
    }

    private static String abbreviate(String s, int maxLen) {
        if (s == null || s.length() <= maxLen) return s;
        return s.substring(0, maxLen - 1) + "…";
    }

    private static final Set<String> ENTERTAINMENT_KEYWORDS = Set.of(
            "youtube", "bilibili", "douyin", "tiktok", "netflix", "iqiyi",
            "youku", "tencent video", "qq音乐", "网易云音乐", "spotify",
            "steam", "epic", "游戏", "video", "twitch", "斗鱼", "huya"
    );

    private static boolean isEntertainmentApp(String app) {
        if (app == null) return false;
        String lower = app.toLowerCase();
        for (String kw : ENTERTAINMENT_KEYWORDS) {
            if (lower.contains(kw)) return true;
        }
        return false;
    }

    static String formatDuration(double seconds) { return formatDuration(seconds, com.selfanalyst.i18n.Lang.chinese()); }
    static String formatDuration(double seconds, com.selfanalyst.i18n.Lang lang) {
        long minutes = (long) (seconds / 60);
        if (seconds < 60) return com.selfanalyst.i18n.Messages.text(lang, "duration.seconds").formatted((int) seconds);
        if (minutes < 60) return com.selfanalyst.i18n.Messages.text(lang, "duration.minutes").formatted(minutes);
        return minutes % 60 == 0 ? com.selfanalyst.i18n.Messages.text(lang, "duration.hours").formatted(minutes / 60)
                : com.selfanalyst.i18n.Messages.text(lang, "duration.hoursMinutes").formatted(minutes / 60, minutes % 60);
    }

    private static String getHostname() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (Exception e) {
            return "unknown";
        }
    }

    // ── Data classes ─────────────────────────────────────────────

    public record LocalFacts(
            String headline,
            List<String> evidence,
            List<String> topApps,
            String activeTime,
            String afkTime,
            int switchCount,
            String goalContext,
            double unknownActivitySeconds,
            String coverage,
            WikiTitleSampler.Selection titleFacts) {
        public LocalFacts {
            titleFacts = titleFacts == null ? emptyTitleFacts() : titleFacts;
        }

        public LocalFacts(String headline, List<String> evidence, List<String> topApps,
                          String activeTime, String afkTime, int switchCount, String goalContext,
                          double unknownActivitySeconds, String coverage) {
            this(headline, evidence, topApps, activeTime, afkTime, switchCount, goalContext,
                    unknownActivitySeconds, coverage, emptyTitleFacts());
        }

        public LocalFacts(String headline, List<String> evidence, List<String> topApps,
                          String activeTime, String afkTime, int switchCount, String goalContext) {
            this(headline, evidence, topApps, activeTime, afkTime, switchCount, goalContext, 0, "complete");
        }
    }

    public record TimelineEntry(
            String key,
            String label,
            LocalFacts facts) {
    }

    /**
     * Multi-day behavior comparison data for generating advice.
     * Compares recent period (last ~3 days) vs baseline (preceding ~4 days).
     */
    public record BehaviorData(
            int totalDays,
            double recentDailyEntertainmentMin,
            double baselineDailyEntertainmentMin,
            double recentDailyEveningMin,
            double baselineDailyEveningMin,
            int recentDailySwitches,
            int baselineDailySwitches,
            List<String> topEntertainmentApps) {

        public boolean hasEnoughData() {
            return totalDays >= 3;
        }
    }
}
