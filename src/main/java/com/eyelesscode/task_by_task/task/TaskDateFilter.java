package com.eyelesscode.task_by_task.task;

import com.eyelesscode.task_by_task.shared.error.BadRequestException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Objects;
import java.util.Optional;

/**
 * Pure, resolved date-range filter implementing {@code FLT-REQ-02}, {@code FLT-REQ-03}, and the
 * strict sequential validation order of {@code FLT-REQ-04}.
 */
public record TaskDateFilter(
        TaskDateField field,
        Instant createdFromInclusive,
        Instant createdToExclusive,
        LocalDate dueFromInclusive,
        LocalDate dueToInclusive) {

    public static final String MISSING_DATE_FIELD_MESSAGE =
            "Debe especificar 'dateField' (CREATED o DUE) al filtrar por rango de fechas.";
    public static final String MISSING_DATE_BOUNDS_MESSAGE =
            "Debe especificar al menos 'dateFrom' o 'dateTo' al filtrar por rango de fechas.";
    public static final String INVALID_DATE_ORDER_MESSAGE =
            "La fecha final no puede ser anterior a la fecha inicial.";
    public static final String FUTURE_CREATED_DATE_MESSAGE =
            "No se aceptan fechas futuras al filtrar por fecha de creación.";

    public static Optional<TaskDateFilter> resolve(
            TaskDateField dateField,
            LocalDate dateFrom,
            LocalDate dateTo,
            ZoneId userZone,
            LocalDate todayInUserZone) {
        Objects.requireNonNull(userZone, "userZone must not be null");
        Objects.requireNonNull(todayInUserZone, "todayInUserZone must not be null");

        if (dateField == null && dateFrom == null && dateTo == null) {
            return Optional.empty();
        }
        // Step 2: dateFrom/dateTo without dateField
        if (dateField == null) {
            throw new BadRequestException(MISSING_DATE_FIELD_MESSAGE);
        }
        // Step 3: dateField without dateFrom and dateTo
        if (dateFrom == null && dateTo == null) {
            throw new BadRequestException(MISSING_DATE_BOUNDS_MESSAGE);
        }
        // Step 4: dateTo < dateFrom
        if (dateFrom != null && dateTo != null && dateTo.isBefore(dateFrom)) {
            throw new BadRequestException(INVALID_DATE_ORDER_MESSAGE);
        }
        // Step 5: future date rejected when dateField == CREATED
        if (dateField == TaskDateField.CREATED) {
            if ((dateFrom != null && dateFrom.isAfter(todayInUserZone))
                    || (dateTo != null && dateTo.isAfter(todayInUserZone))) {
                throw new BadRequestException(FUTURE_CREATED_DATE_MESSAGE);
            }
            Instant fromUtc = dateFrom != null ? dateFrom.atStartOfDay(userZone).toInstant() : null;
            Instant toExclusiveUtc =
                    dateTo != null ? dateTo.plusDays(1).atStartOfDay(userZone).toInstant() : null;
            return Optional.of(
                    new TaskDateFilter(TaskDateField.CREATED, fromUtc, toExclusiveUtc, null, null));
        }

        return Optional.of(new TaskDateFilter(TaskDateField.DUE, null, null, dateFrom, dateTo));
    }
}
