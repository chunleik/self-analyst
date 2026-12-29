package com.selfanalyst.wiki;

import java.util.List;
import java.util.Locale;

public enum WikiLevel {
    @Deprecated
    HOUR,
    HALF_DAY,
    DAY,
    WEEK,
    @Deprecated
    BIWEEK,
    MONTH;

    private static final List<WikiLevel> ACTIVE_LEVELS = List.of(HALF_DAY, DAY, WEEK, MONTH);

    /** Returns the active summary levels in processing order (finest to coarsest). */
    public static List<WikiLevel> activeLevels() {
        return ACTIVE_LEVELS;
    }

    /** Returns true when this level is actively generated and queried. */
    public boolean isActive() {
        return this != HOUR && this != BIWEEK;
    }

    /** Parses a level name and rejects retired or unknown levels. */
    public static WikiLevel parseActive(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("Invalid level: " + raw);
        }
        WikiLevel level = valueOf(raw.strip().toUpperCase(Locale.ROOT));
        if (!level.isActive()) {
            throw new IllegalArgumentException("Retired level: " + level.name());
        }
        return level;
    }
}
