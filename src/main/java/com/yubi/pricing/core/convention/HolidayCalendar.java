package com.yubi.pricing.core.convention;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.Collections;
import java.util.Set;

/**
 * Immutable market holiday calendar for deterministic business-day adjustment.
 */
public final class HolidayCalendar {

    private static final HolidayCalendar WEEKEND_ONLY = new HolidayCalendar("WEEKEND_ONLY", Collections.emptySet());
    private static final HolidayCalendar IN_DEBT = new HolidayCalendar("IN_DEBT", Set.of(
            LocalDate.of(2025, 1, 26), LocalDate.of(2025, 3, 31), LocalDate.of(2025, 4, 14),
            LocalDate.of(2025, 5, 1), LocalDate.of(2025, 8, 15), LocalDate.of(2025, 10, 2),
            LocalDate.of(2025, 12, 25),
            LocalDate.of(2026, 1, 26), LocalDate.of(2026, 5, 1), LocalDate.of(2026, 8, 15),
            LocalDate.of(2026, 10, 2), LocalDate.of(2026, 12, 25),
            LocalDate.of(2027, 1, 26), LocalDate.of(2027, 5, 1), LocalDate.of(2027, 8, 15),
            LocalDate.of(2027, 10, 2), LocalDate.of(2027, 12, 25)
    ));

    private final String code;
    private final Set<LocalDate> holidays;

    public HolidayCalendar(String code, Set<LocalDate> holidays) {
        this.code = (code == null || code.isBlank()) ? "CUSTOM" : code;
        this.holidays = Set.copyOf(holidays);
    }

    public static HolidayCalendar weekendOnly() {
        return WEEKEND_ONLY;
    }

    public static HolidayCalendar indianDebtMarket() {
        return IN_DEBT;
    }

    public static HolidayCalendar fromCode(String code) {
        return fromCode(code, Collections.emptySet());
    }

    public static HolidayCalendar fromCode(String code, Set<LocalDate> extraHolidays) {
        HolidayCalendar base;
        if (code == null || code.isBlank() || "WEEKEND_ONLY".equalsIgnoreCase(code)) {
            base = WEEKEND_ONLY;
        } else if ("IN_DEBT".equalsIgnoreCase(code) || "INDIA".equalsIgnoreCase(code)) {
            base = IN_DEBT;
        } else {
            throw new IllegalArgumentException("Unsupported calendar code: " + code);
        }
        if (extraHolidays == null || extraHolidays.isEmpty()) {
            return base;
        }
        var merged = new java.util.HashSet<>(base.holidays);
        merged.addAll(extraHolidays);
        return new HolidayCalendar(base.code + "+CUSTOM", merged);
    }

    public Set<LocalDate> holidays() {
        return holidays;
    }

    public String code() {
        return code;
    }

    public boolean isBusinessDay(LocalDate date) {
        DayOfWeek dow = date.getDayOfWeek();
        return dow != DayOfWeek.SATURDAY && dow != DayOfWeek.SUNDAY && !holidays.contains(date);
    }

    /**
     * Adjusts a scheduled date according to the supplied {@link BusinessDayConvention}.
     */
    public LocalDate adjust(LocalDate date, BusinessDayConvention convention) {
        if (convention == BusinessDayConvention.UNADJUSTED || isBusinessDay(date)) {
            return date;
        }
        return switch (convention) {
            case UNADJUSTED -> date;
            case FOLLOWING -> stepToBusinessDay(date, 1);
            case PRECEDING -> stepToBusinessDay(date, -1);
            case MODIFIED_FOLLOWING -> {
                LocalDate forward = stepToBusinessDay(date, 1);
                yield forward.getMonth() == date.getMonth() ? forward : stepToBusinessDay(date, -1);
            }
        };
    }

    private LocalDate stepToBusinessDay(LocalDate start, int direction) {
        LocalDate cursor = start;
        while (!isBusinessDay(cursor)) {
            cursor = cursor.plusDays(direction);
        }
        return cursor;
    }
}
