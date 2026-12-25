package com.selfanalyst.scheduler;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.selfanalyst.scheduler.ScheduledTaskModels.DeliveryMode;
import com.selfanalyst.scheduler.ScheduledTaskModels.MisfirePolicy;
import com.selfanalyst.scheduler.ScheduledTaskModels.ScheduleKind;
import com.selfanalyst.scheduler.ScheduledTaskModels.ScheduledTask;
import com.selfanalyst.scheduler.ScheduledTaskModels.TaskStatus;
import com.selfanalyst.scheduler.ScheduledTaskModels.TriggerType;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class ScheduleCalculatorTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");

    @Test
    void weekdaysSkipsWeekendForAShareClose() {
        ObjectNode spec = MAPPER.createObjectNode().put("hour", 15).put("minute", 5);
        // Friday 2026-12-25 15:06 Asia/Shanghai -> next is Monday 2026-12-28 15:05
        Instant fridayAfterClose = ZonedDateTime.of(2026, 12, 25, 15, 6, 0, 0, SHANGHAI).toInstant();
        Optional<Instant> next = ScheduleCalculator.nextRunAfter(ScheduleKind.WEEKDAYS, spec, SHANGHAI, fridayAfterClose);
        assertTrue(next.isPresent());
        ZonedDateTime expected = ZonedDateTime.of(2026, 12, 28, 15, 5, 0, 0, SHANGHAI);
        assertEquals(expected.toInstant(), next.get());
    }

    @Test
    void monthlyClamps31stToFebLastDayInNonLeapAndLeapYear() {
        ObjectNode spec = MAPPER.createObjectNode().put("dayOfMonth", 31).put("hour", 18).put("minute", 0);
        // Non-leap 2027-01-31 18:01 -> 2027-02-28 18:00
        Instant jan2027 = ZonedDateTime.of(2027, 1, 31, 18, 1, 0, 0, SHANGHAI).toInstant();
        assertEquals(
                ZonedDateTime.of(2027, 2, 28, 18, 0, 0, 0, SHANGHAI).toInstant(),
                ScheduleCalculator.nextRunAfter(ScheduleKind.MONTHLY, spec, SHANGHAI, jan2027).orElseThrow());

        // Leap 2028-01-31 18:01 -> 2028-02-29 18:00
        Instant jan2028 = ZonedDateTime.of(2028, 1, 31, 18, 1, 0, 0, SHANGHAI).toInstant();
        assertEquals(
                ZonedDateTime.of(2028, 2, 29, 18, 0, 0, 0, SHANGHAI).toInstant(),
                ScheduleCalculator.nextRunAfter(ScheduleKind.MONTHLY, spec, SHANGHAI, jan2028).orElseThrow());
    }

    @Test
    void weeklyAndDailyAndOnceAndCronComputeAccurately() {
        ObjectNode daily = MAPPER.createObjectNode().put("hour", 0).put("minute", 10);
        Instant lateNight = ZonedDateTime.of(2026, 12, 31, 23, 55, 0, 0, SHANGHAI).toInstant();
        assertEquals(
                ZonedDateTime.of(2027, 1, 1, 0, 10, 0, 0, SHANGHAI).toInstant(),
                ScheduleCalculator.nextRunAfter(ScheduleKind.DAILY, daily, SHANGHAI, lateNight).orElseThrow());

        ObjectNode weekly = MAPPER.createObjectNode().put("hour", 9).put("minute", 30);
        weekly.putArray("daysOfWeek").add(2).add(4); // Tue, Thu
        Instant mon = ZonedDateTime.of(2026, 12, 21, 10, 0, 0, 0, SHANGHAI).toInstant();
        assertEquals(
                ZonedDateTime.of(2026, 12, 22, 9, 30, 0, 0, SHANGHAI).toInstant(),
                ScheduleCalculator.nextRunAfter(ScheduleKind.WEEKLY, weekly, SHANGHAI, mon).orElseThrow());

        ObjectNode once = MAPPER.createObjectNode().put("runAt", "2026-12-25T20:00");
        Instant before = ZonedDateTime.of(2026, 12, 25, 19, 0, 0, 0, SHANGHAI).toInstant();
        Instant after = ZonedDateTime.of(2026, 12, 25, 20, 0, 0, 0, SHANGHAI).toInstant();
        assertEquals(after, ScheduleCalculator.nextRunAfter(ScheduleKind.ONCE, once, SHANGHAI, before).orElseThrow());
        assertTrue(ScheduleCalculator.nextRunAfter(ScheduleKind.ONCE, once, SHANGHAI, after).isEmpty());

        ObjectNode cron = MAPPER.createObjectNode().put("expression", "5 15 * * 1-5");
        Instant friAfter = ZonedDateTime.of(2026, 12, 25, 15, 6, 0, 0, SHANGHAI).toInstant();
        assertEquals(
                ZonedDateTime.of(2026, 12, 28, 15, 5, 0, 0, SHANGHAI).toInstant(),
                ScheduleCalculator.nextRunAfter(ScheduleKind.CRON, cron, SHANGHAI, friAfter).orElseThrow());
    }

    @Test
    void catchUpOnceWithinWindowRunsLatestAndAvoidsMultiDayStorm() {
        ObjectNode spec = MAPPER.createObjectNode().put("hour", 15).put("minute", 5);
        Instant mondaySlot = ZonedDateTime.of(2026, 12, 21, 15, 5, 0, 0, SHANGHAI).toInstant();
        ScheduledTask task = sampleTask(ScheduleKind.WEEKDAYS, spec, MisfirePolicy.CATCH_UP_ONCE, 120, mondaySlot);

        // Woke up 35 minutes late on Monday -> CATCH_UP Monday slot, next is Tuesday
        Instant monday1540 = ZonedDateTime.of(2026, 12, 21, 15, 40, 0, 0, SHANGHAI).toInstant();
        var withinWindow = ScheduleCalculator.evaluateDue(task, monday1540);
        assertTrue(withinWindow.shouldRun());
        assertEquals(TriggerType.CATCH_UP, withinWindow.triggerType());
        assertEquals(mondaySlot, withinWindow.slotToRun());
        assertEquals(ZonedDateTime.of(2026, 12, 22, 15, 5, 0, 0, SHANGHAI).toInstant(), withinWindow.nextFutureRunAt());

        // Returned after 4 days at Thursday 18:00 (outside 2h window of Thu 15:05) -> skip all, advance to Fri 15:05
        Instant thu1800 = ZonedDateTime.of(2026, 12, 24, 18, 0, 0, 0, SHANGHAI).toInstant();
        var beyondWindow = ScheduleCalculator.evaluateDue(task, thu1800);
        assertFalse(beyondWindow.shouldRun());
        assertEquals(ZonedDateTime.of(2026, 12, 25, 15, 5, 0, 0, SHANGHAI).toInstant(), beyondWindow.nextFutureRunAt());

        // Returned after 4 days at Thursday 16:00 (within 2h window of Thu 15:05) -> runs ONLY Thu 15:05 once
        Instant thu1600 = ZonedDateTime.of(2026, 12, 24, 16, 0, 0, 0, SHANGHAI).toInstant();
        var latestInWindow = ScheduleCalculator.evaluateDue(task, thu1600);
        assertTrue(latestInWindow.shouldRun());
        assertEquals(TriggerType.CATCH_UP, latestInWindow.triggerType());
        assertEquals(ZonedDateTime.of(2026, 12, 24, 15, 5, 0, 0, SHANGHAI).toInstant(), latestInWindow.slotToRun());
        assertEquals(ZonedDateTime.of(2026, 12, 25, 15, 5, 0, 0, SHANGHAI).toInstant(), latestInWindow.nextFutureRunAt());
    }

    @Test
    void skipMisfirePolicySkipsOverdueAndRunsOnTime() {
        ObjectNode spec = MAPPER.createObjectNode().put("hour", 15).put("minute", 5);
        Instant slot = ZonedDateTime.of(2026, 12, 21, 15, 5, 0, 0, SHANGHAI).toInstant();
        ScheduledTask task = sampleTask(ScheduleKind.WEEKDAYS, spec, MisfirePolicy.SKIP, 120, slot);

        var onTime = ScheduleCalculator.evaluateDue(task, slot.plusSeconds(15));
        assertTrue(onTime.shouldRun());
        assertEquals(TriggerType.SCHEDULED, onTime.triggerType());
        assertEquals(slot, onTime.slotToRun());

        var overdue = ScheduleCalculator.evaluateDue(task, slot.plusSeconds(180));
        assertFalse(overdue.shouldRun());
        assertEquals(ZonedDateTime.of(2026, 12, 22, 15, 5, 0, 0, SHANGHAI).toInstant(), overdue.nextFutureRunAt());
    }

    @Test
    void invalidCronIsRejected() {
        ObjectNode badFields = MAPPER.createObjectNode().put("expression", "5 15 * *");
        assertThrows(IllegalArgumentException.class,
                () -> ScheduleCalculator.validate(ScheduleKind.CRON, badFields, SHANGHAI));
        ObjectNode impossibleDate = MAPPER.createObjectNode().put("expression", "0 12 31 2 *");
        assertThrows(IllegalArgumentException.class,
                () -> ScheduleCalculator.validate(ScheduleKind.CRON, impossibleDate, SHANGHAI));
    }

    private static ScheduledTask sampleTask(
            ScheduleKind kind, ObjectNode spec, MisfirePolicy policy, int windowMinutes, Instant nextRunAt) {
        Instant now = Instant.parse("2026-12-20T00:00:00Z");
        return new ScheduledTask(
                "0123456789abcdef", "A股收盘总结", "总结今日A股", TaskStatus.ENABLED,
                kind, spec, SHANGHAI.getId(), policy, windowMinutes,
                DeliveryMode.BOUND_SESSION, "0123456789abcdef0123456789abcdef", null, null,
                List.of(), nextRunAt, null, null, null, now, now);
    }
}
