package com.selfanalyst.scheduler;

import com.fasterxml.jackson.databind.JsonNode;
import com.selfanalyst.scheduler.ScheduledTaskModels.MisfirePolicy;
import com.selfanalyst.scheduler.ScheduledTaskModels.ScheduleKind;
import com.selfanalyst.scheduler.ScheduledTaskModels.ScheduledTask;
import com.selfanalyst.scheduler.ScheduledTaskModels.TriggerType;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.util.BitSet;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Pure deterministic local-timezone schedule and misfire calculator (SPEC-SCH-002).
 */
public final class ScheduleCalculator {

    /** Normal scheduler polling jitter tolerance treated as on-time SCHEDULED rather than CATCH_UP. */
    public static final Duration ON_TIME_TOLERANCE = Duration.ofSeconds(60);
    private static final int MAX_CRON_SEARCH_YEARS = 4;

    private ScheduleCalculator() {}

    public record DueEvaluation(Instant slotToRun, TriggerType triggerType, Instant nextFutureRunAt) {
        public boolean shouldRun() {
            return slotToRun != null && triggerType != null;
        }
    }

    public static ZoneId parseZone(String timezone) {
        if (timezone == null || timezone.isBlank()) {
            return ZoneId.systemDefault();
        }
        try {
            return ZoneId.of(timezone.trim());
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid timezone: " + timezone);
        }
    }

    public static void validate(ScheduleKind kind, JsonNode spec, ZoneId zone) {
        Objects.requireNonNull(kind, "scheduleKind");
        Objects.requireNonNull(zone, "zone");
        if (spec == null || !spec.isObject()) {
            throw new IllegalArgumentException("scheduleSpec must be a JSON object");
        }
        switch (kind) {
            case ONCE -> parseOnce(spec, zone);
            case DAILY, WEEKDAYS -> parseHourMinute(spec);
            case WEEKLY -> {
                parseHourMinute(spec);
                parseDaysOfWeek(spec);
            }
            case MONTHLY -> {
                parseHourMinute(spec);
                parseDayOfMonth(spec);
            }
            case CRON -> {
                CronSpec cron = parseCron(spec);
                if (cron.nextAfter(ZonedDateTime.now(zone)).isEmpty()) {
                    throw new IllegalArgumentException("Cron expression has no valid trigger date within 4 years");
                }
            }
        }
    }

    /**
     * Computes the earliest scheduled trigger strictly after {@code afterExclusive}.
     */
    public static Optional<Instant> nextRunAfter(
            ScheduleKind kind, JsonNode spec, ZoneId zone, Instant afterExclusive) {
        Objects.requireNonNull(kind, "scheduleKind");
        Objects.requireNonNull(spec, "scheduleSpec");
        Objects.requireNonNull(zone, "zone");
        Objects.requireNonNull(afterExclusive, "afterExclusive");

        ZonedDateTime base = afterExclusive.atZone(zone);
        return switch (kind) {
            case ONCE -> {
                Instant target = parseOnce(spec, zone);
                yield target.isAfter(afterExclusive) ? Optional.of(target) : Optional.empty();
            }
            case DAILY -> {
                LocalTime time = parseHourMinute(spec);
                ZonedDateTime candidate = base.toLocalDate().atTime(time).atZone(zone);
                if (!candidate.toInstant().isAfter(afterExclusive)) {
                    candidate = base.toLocalDate().plusDays(1).atTime(time).atZone(zone);
                }
                yield Optional.of(candidate.toInstant());
            }
            case WEEKDAYS -> {
                LocalTime time = parseHourMinute(spec);
                LocalDate date = base.toLocalDate();
                for (int i = 0; i < 8; i++) {
                    DayOfWeek dow = date.getDayOfWeek();
                    if (dow != DayOfWeek.SATURDAY && dow != DayOfWeek.SUNDAY) {
                        ZonedDateTime candidate = date.atTime(time).atZone(zone);
                        if (candidate.toInstant().isAfter(afterExclusive)) {
                            yield Optional.of(candidate.toInstant());
                        }
                    }
                    date = date.plusDays(1);
                }
                yield Optional.empty();
            }
            case WEEKLY -> {
                LocalTime time = parseHourMinute(spec);
                Set<DayOfWeek> days = parseDaysOfWeek(spec);
                LocalDate date = base.toLocalDate();
                for (int i = 0; i < 15; i++) {
                    if (days.contains(date.getDayOfWeek())) {
                        ZonedDateTime candidate = date.atTime(time).atZone(zone);
                        if (candidate.toInstant().isAfter(afterExclusive)) {
                            yield Optional.of(candidate.toInstant());
                        }
                    }
                    date = date.plusDays(1);
                }
                yield Optional.empty();
            }
            case MONTHLY -> {
                LocalTime time = parseHourMinute(spec);
                int dayOfMonth = parseDayOfMonth(spec);
                YearMonth ym = YearMonth.from(base);
                for (int i = 0; i < 24; i++) {
                    int clampedDay = Math.min(dayOfMonth, ym.lengthOfMonth());
                    ZonedDateTime candidate = ym.atDay(clampedDay).atTime(time).atZone(zone);
                    if (candidate.toInstant().isAfter(afterExclusive)) {
                        yield Optional.of(candidate.toInstant());
                    }
                    ym = ym.plusMonths(1);
                }
                yield Optional.empty();
            }
            case CRON -> parseCron(spec).nextAfter(base).map(ZonedDateTime::toInstant);
        };
    }

    /**
     * Evaluates whether a due task should run now (SCHEDULED or CATCH_UP) or be skipped,
     * and computes the next future trigger strictly after {@code now}.
     */
    public static DueEvaluation evaluateDue(ScheduledTask task, Instant now) {
        Objects.requireNonNull(task, "task");
        Objects.requireNonNull(now, "now");
        ZoneId zone = parseZone(task.timezone());
        Instant nextRunAt = task.nextRunAt();
        if (nextRunAt == null || nextRunAt.isAfter(now)) {
            return new DueEvaluation(null, null, nextRunAt);
        }

        Instant nextFuture = task.scheduleKind() == ScheduleKind.ONCE
                ? null
                : nextRunAfter(task.scheduleKind(), task.scheduleSpec(), zone, now).orElse(null);

        Duration overdue = Duration.between(nextRunAt, now);
        if (!overdue.isNegative() && overdue.compareTo(ON_TIME_TOLERANCE) <= 0) {
            return new DueEvaluation(nextRunAt, TriggerType.SCHEDULED, nextFuture);
        }

        if (task.misfirePolicy() == MisfirePolicy.SKIP) {
            return new DueEvaluation(null, null, nextFuture);
        }

        // CATCH_UP_ONCE: find the latest scheduled slot <= now and >= nextRunAt
        Instant latestSlot = findLatestSlotAtOrBefore(task, zone, nextRunAt, now);
        Duration slotAge = Duration.between(latestSlot, now);
        if (slotAge.compareTo(ON_TIME_TOLERANCE) <= 0) {
            return new DueEvaluation(latestSlot, TriggerType.SCHEDULED, nextFuture);
        }
        Duration window = Duration.ofMinutes(Math.max(1, task.misfireWindowMinutes()));
        if (slotAge.compareTo(window) <= 0) {
            return new DueEvaluation(latestSlot, TriggerType.CATCH_UP, nextFuture);
        }
        return new DueEvaluation(null, null, nextFuture);
    }

    private static Instant findLatestSlotAtOrBefore(
            ScheduledTask task, ZoneId zone, Instant firstDueSlot, Instant now) {
        if (task.scheduleKind() == ScheduleKind.ONCE) {
            return firstDueSlot;
        }
        // Jump close to the misfire window start so multi-year gaps never loop millions of times.
        Instant windowStart = now.minus(Duration.ofMinutes(Math.max(1, task.misfireWindowMinutes())))
                .minus(Duration.ofDays(32));
        Instant cursor = firstDueSlot.isAfter(windowStart) ? firstDueSlot : windowStart;
        Instant latest = firstDueSlot;

        // If we jumped ahead of firstDueSlot, step from cursor - 1s to locate slots near now.
        if (cursor.isAfter(firstDueSlot)) {
            Optional<Instant> candidate = nextRunAfter(
                    task.scheduleKind(), task.scheduleSpec(), zone, cursor.minusSeconds(1));
            if (candidate.isEmpty() || candidate.get().isAfter(now)) {
                return firstDueSlot;
            }
            latest = candidate.get();
        }

        int guard = 0;
        while (guard++ < 100_000) {
            Optional<Instant> next = nextRunAfter(task.scheduleKind(), task.scheduleSpec(), zone, latest);
            if (next.isEmpty() || next.get().isAfter(now)) {
                break;
            }
            latest = next.get();
        }
        return latest;
    }

    private static Instant parseOnce(JsonNode spec, ZoneId zone) {
        String raw = requiredText(spec, "runAt");
        try {
            if (raw.endsWith("Z") || raw.matches(".*[+-]\\d{2}:\\d{2}$")) {
                return Instant.parse(raw);
            }
            LocalDateTime ldt = LocalDateTime.parse(raw);
            return ldt.atZone(zone).toInstant();
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("Invalid once.runAt: " + raw);
        }
    }

    private static LocalTime parseHourMinute(JsonNode spec) {
        int hour = requiredInt(spec, "hour", 0, 23);
        int minute = requiredInt(spec, "minute", 0, 59);
        return LocalTime.of(hour, minute);
    }

    private static Set<DayOfWeek> parseDaysOfWeek(JsonNode spec) {
        JsonNode node = spec.get("daysOfWeek");
        if (node == null || !node.isArray() || node.isEmpty()) {
            throw new IllegalArgumentException("weekly.daysOfWeek must be a non-empty array of integers 1..7");
        }
        EnumSet<DayOfWeek> days = EnumSet.noneOf(DayOfWeek.class);
        for (JsonNode item : node) {
            if (!item.isIntegralNumber() || !item.canConvertToInt()) {
                throw new IllegalArgumentException("weekly.daysOfWeek entries must be integers 1..7");
            }
            int d = item.intValue();
            if (d < 1 || d > 7) {
                throw new IllegalArgumentException("weekly.daysOfWeek out of range: " + d);
            }
            days.add(DayOfWeek.of(d));
        }
        return days;
    }

    private static int parseDayOfMonth(JsonNode spec) {
        return requiredInt(spec, "dayOfMonth", 1, 31);
    }

    private static String requiredText(JsonNode spec, String field) {
        JsonNode node = spec.get(field);
        if (node == null || !node.isTextual() || node.textValue().isBlank()) {
            throw new IllegalArgumentException("Missing required field: " + field);
        }
        return node.textValue().trim();
    }

    private static int requiredInt(JsonNode spec, String field, int min, int max) {
        JsonNode node = spec.get(field);
        if (node == null || !node.isIntegralNumber() || !node.canConvertToInt()) {
            throw new IllegalArgumentException("Missing integer field: " + field);
        }
        int val = node.intValue();
        if (val < min || val > max) {
            throw new IllegalArgumentException(field + " must be in " + min + ".." + max);
        }
        return val;
    }

    private static CronSpec parseCron(JsonNode spec) {
        String expr = requiredText(spec, "expression");
        String[] parts = expr.split("\\s+");
        if (parts.length != 5) {
            throw new IllegalArgumentException("Cron expression must have exactly 5 fields");
        }
        BitSet minutes = parseCronField(parts[0], 0, 59, false);
        BitSet hours = parseCronField(parts[1], 0, 23, false);
        BitSet dom = parseCronField(parts[2], 1, 31, false);
        BitSet months = parseCronField(parts[3], 1, 12, false);
        BitSet dow = parseCronField(parts[4], 0, 7, true);
        boolean domWildcard = "*".equals(parts[2]);
        boolean dowWildcard = "*".equals(parts[4]);
        return new CronSpec(minutes, hours, dom, months, dow, domWildcard, dowWildcard);
    }

    private static BitSet parseCronField(String field, int min, int max, boolean normalizeSunday) {
        if (field == null || field.isBlank()) {
            throw new IllegalArgumentException("Empty cron field");
        }
        BitSet bits = new BitSet(max + 1);
        for (String token : field.split(",")) {
            if (token.isEmpty()) {
                throw new IllegalArgumentException("Invalid cron token in: " + field);
            }
            int step = 1;
            String rangePart = token;
            int slash = token.indexOf('/');
            if (slash >= 0) {
                rangePart = token.substring(0, slash);
                String stepStr = token.substring(slash + 1);
                if (stepStr.isEmpty() || !stepStr.matches("\\d+")) {
                    throw new IllegalArgumentException("Invalid cron step: " + token);
                }
                step = Integer.parseInt(stepStr);
                if (step <= 0) {
                    throw new IllegalArgumentException("Cron step must be positive: " + token);
                }
            }
            int start;
            int end;
            if ("*".equals(rangePart)) {
                start = min;
                end = normalizeSunday ? 6 : max;
            } else if (rangePart.contains("-")) {
                String[] bounds = rangePart.split("-", -1);
                if (bounds.length != 2 || !bounds[0].matches("\\d+") || !bounds[1].matches("\\d+")) {
                    throw new IllegalArgumentException("Invalid cron range: " + token);
                }
                start = Integer.parseInt(bounds[0]);
                end = Integer.parseInt(bounds[1]);
                if (start < min || end > max || start > end) {
                    throw new IllegalArgumentException("Cron range out of bounds: " + token);
                }
            } else {
                if (!rangePart.matches("\\d+")) {
                    throw new IllegalArgumentException("Invalid cron value: " + token);
                }
                start = Integer.parseInt(rangePart);
                if (start < min || start > max) {
                    throw new IllegalArgumentException("Cron value out of bounds: " + token);
                }
                end = slash >= 0 ? (normalizeSunday ? 6 : max) : start;
            }
            for (int v = start; v <= end; v += step) {
                int normalized = (normalizeSunday && v == 7) ? 0 : v;
                bits.set(normalized);
            }
        }
        if (bits.isEmpty()) {
            throw new IllegalArgumentException("Cron field matches no values: " + field);
        }
        return bits;
    }

    private record CronSpec(
            BitSet minutes, BitSet hours, BitSet dom, BitSet months, BitSet dow,
            boolean domWildcard, boolean dowWildcard) {

        Optional<ZonedDateTime> nextAfter(ZonedDateTime base) {
            ZonedDateTime candidate = base.withSecond(0).withNano(0).plusMinutes(1);
            ZonedDateTime limit = candidate.plusYears(MAX_CRON_SEARCH_YEARS);
            while (!candidate.isAfter(limit)) {
                if (!months.get(candidate.getMonthValue())) {
                    candidate = candidate.plusMonths(1).withDayOfMonth(1).withHour(0).withMinute(0);
                    continue;
                }
                if (!matchesDay(candidate)) {
                    candidate = candidate.plusDays(1).withHour(0).withMinute(0);
                    continue;
                }
                if (!hours.get(candidate.getHour())) {
                    candidate = candidate.plusHours(1).withMinute(0);
                    continue;
                }
                if (!minutes.get(candidate.getMinute())) {
                    candidate = candidate.plusMinutes(1);
                    continue;
                }
                return Optional.of(candidate);
            }
            return Optional.empty();
        }

        private boolean matchesDay(ZonedDateTime dt) {
            boolean domMatch = dom.get(dt.getDayOfMonth());
            int cronDow = dt.getDayOfWeek() == DayOfWeek.SUNDAY ? 0 : dt.getDayOfWeek().getValue();
            boolean dowMatch = dow.get(cronDow);
            if (domWildcard && dowWildcard) return true;
            if (domWildcard) return dowMatch;
            if (dowWildcard) return domMatch;
            return domMatch || dowMatch;
        }
    }
}
