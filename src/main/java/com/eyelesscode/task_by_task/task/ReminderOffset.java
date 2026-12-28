package com.eyelesscode.task_by_task.task;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.function.UnaryOperator;

/** Fixed, non-customizable pre-due reminder offsets (RF-20, Appendix B). */
public enum ReminderOffset {
    MINUTES_15(1, "15 minutos antes", dueZdt -> dueZdt.minusMinutes(15)),
    MINUTES_30(2, "30 minutos antes", dueZdt -> dueZdt.minusMinutes(30)),
    HOURS_1(3, "1 hora antes", dueZdt -> dueZdt.minusHours(1)),
    HOURS_6(4, "6 horas antes", dueZdt -> dueZdt.minusHours(6)),
    // minusDays preserves local wall-clock time across DST transitions (EC-10)
    DAYS_1(5, "1 día antes", dueZdt -> dueZdt.minusDays(1));

    private final int sortOrder;
    private final String spanishLabel;
    private final UnaryOperator<ZonedDateTime> subtractor;

    ReminderOffset(int sortOrder, String spanishLabel, UnaryOperator<ZonedDateTime> subtractor) {
        this.sortOrder = sortOrder;
        this.spanishLabel = spanishLabel;
        this.subtractor = subtractor;
    }

    public int sortOrder() {
        return sortOrder;
    }

    public String spanishLabel() {
        return spanishLabel;
    }

    public Instant calculateTriggerInstant(LocalDate dueDate, LocalTime dueTime, ZoneId userZone) {
        Objects.requireNonNull(dueDate, "dueDate must not be null");
        Objects.requireNonNull(dueTime, "dueTime must not be null");
        Objects.requireNonNull(userZone, "userZone must not be null");
        ZonedDateTime dueZdt = ZonedDateTime.of(dueDate, dueTime, userZone);
        return subtractor.apply(dueZdt).toInstant().truncatedTo(ChronoUnit.MICROS);
    }
}
