package com.eyelesscode.task_by_task.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.eyelesscode.task_by_task.shared.error.BadRequestException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class TaskDateFilterTest {

    private static final ZoneId BOGOTA = ZoneId.of("America/Bogota");
    private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");
    private static final ZoneId MADRID = ZoneId.of("Europe/Madrid");
    private static final LocalDate TODAY = LocalDate.of(2027, 3, 10);

    @Test
    @DisplayName("Sin parámetros de fecha devuelve Optional.empty()")
    void returnsEmptyWhenAllDateParamsAreNull() {
        assertThat(TaskDateFilter.resolve(null, null, null, BOGOTA, TODAY)).isEmpty();
    }

    @Test
    @DisplayName("FLT-REQ-04: evalúa estrictamente el orden secuencial pasos 2 -> 3 -> 4 -> 5")
    void enforcesStrictSequentialValidationOrder() {
        // Step 2: dateFrom/dateTo without dateField
        assertThatThrownBy(() -> TaskDateFilter.resolve(null, TODAY, null, BOGOTA, TODAY))
                .isInstanceOf(BadRequestException.class)
                .hasMessage(TaskDateFilter.MISSING_DATE_FIELD_MESSAGE);
        assertThatThrownBy(() -> TaskDateFilter.resolve(null, null, TODAY, BOGOTA, TODAY))
                .isInstanceOf(BadRequestException.class)
                .hasMessage(TaskDateFilter.MISSING_DATE_FIELD_MESSAGE);

        // Step 3: dateField without dateFrom or dateTo
        assertThatThrownBy(
                        () ->
                                TaskDateFilter.resolve(
                                        TaskDateField.CREATED, null, null, BOGOTA, TODAY))
                .isInstanceOf(BadRequestException.class)
                .hasMessage(TaskDateFilter.MISSING_DATE_BOUNDS_MESSAGE);
        assertThatThrownBy(
                        () -> TaskDateFilter.resolve(TaskDateField.DUE, null, null, BOGOTA, TODAY))
                .isInstanceOf(BadRequestException.class)
                .hasMessage(TaskDateFilter.MISSING_DATE_BOUNDS_MESSAGE);

        // Step 4 takes precedence over Step 5: CREATED with future dateFrom > dateTo -> date order
        // error!
        LocalDate futureFrom = TODAY.plusDays(5);
        LocalDate futureTo = TODAY.plusDays(2);
        assertThatThrownBy(
                        () ->
                                TaskDateFilter.resolve(
                                        TaskDateField.CREATED, futureFrom, futureTo, BOGOTA, TODAY))
                .isInstanceOf(BadRequestException.class)
                .hasMessage(TaskDateFilter.INVALID_DATE_ORDER_MESSAGE);

        // Step 5: future date on CREATED (either dateFrom or dateTo)
        assertThatThrownBy(
                        () ->
                                TaskDateFilter.resolve(
                                        TaskDateField.CREATED,
                                        TODAY.plusDays(1),
                                        null,
                                        BOGOTA,
                                        TODAY))
                .isInstanceOf(BadRequestException.class)
                .hasMessage(TaskDateFilter.FUTURE_CREATED_DATE_MESSAGE);
        assertThatThrownBy(
                        () ->
                                TaskDateFilter.resolve(
                                        TaskDateField.CREATED,
                                        TODAY.minusDays(1),
                                        TODAY.plusDays(1),
                                        BOGOTA,
                                        TODAY))
                .isInstanceOf(BadRequestException.class)
                .hasMessage(TaskDateFilter.FUTURE_CREATED_DATE_MESSAGE);
    }

    @Test
    @DisplayName(
            "EC-01: CREATED calcula límites [00:00, +1d 00:00) en ZoneId respetando días DST de"
                    + " 23h y 25h")
    void resolvesCreatedBoundsInUserZoneIncludingDst23hAnd25hDays() {
        // Spring forward in America/New_York: 2027-03-14 has 23 hours
        LocalDate springDay = LocalDate.of(2027, 3, 14);
        Optional<TaskDateFilter> spring =
                TaskDateFilter.resolve(
                        TaskDateField.CREATED, springDay, springDay, NEW_YORK, TODAY.plusDays(10));
        assertThat(spring).isPresent();
        assertThat(spring.get().createdFromInclusive())
                .isEqualTo(springDay.atStartOfDay(NEW_YORK).toInstant());
        assertThat(spring.get().createdToExclusive())
                .isEqualTo(springDay.plusDays(1).atStartOfDay(NEW_YORK).toInstant());
        assertThat(
                        Duration.between(
                                spring.get().createdFromInclusive(),
                                spring.get().createdToExclusive()))
                .isEqualTo(Duration.ofHours(23));

        // Fall back in Europe/Madrid: 2027-10-31 has 25 hours
        LocalDate fallDay = LocalDate.of(2027, 10, 31);
        Optional<TaskDateFilter> fall =
                TaskDateFilter.resolve(
                        TaskDateField.CREATED, fallDay, fallDay, MADRID, fallDay.plusDays(1));
        assertThat(fall).isPresent();
        assertThat(
                        Duration.between(
                                fall.get().createdFromInclusive(), fall.get().createdToExclusive()))
                .isEqualTo(Duration.ofHours(25));
    }

    @Test
    @DisplayName("EC-02 / EC-03: rangos abiertos, un solo día y fechas futuras en DUE")
    void supportsOpenRangesSingleDayAndFutureDueDates() {
        // Open lower bound on CREATED (only dateTo)
        TaskDateFilter onlyTo =
                TaskDateFilter.resolve(TaskDateField.CREATED, null, TODAY, BOGOTA, TODAY)
                        .orElseThrow();
        assertThat(onlyTo.createdFromInclusive()).isNull();
        assertThat(onlyTo.createdToExclusive())
                .isEqualTo(Instant.parse("2027-03-11T05:00:00Z")); // 2027-03-11 00:00 Bogota

        // Open upper bound on CREATED (only dateFrom)
        TaskDateFilter onlyFrom =
                TaskDateFilter.resolve(TaskDateField.CREATED, TODAY, null, BOGOTA, TODAY)
                        .orElseThrow();
        assertThat(onlyFrom.createdFromInclusive())
                .isEqualTo(Instant.parse("2027-03-10T05:00:00Z")); // 2027-03-10 00:00 Bogota
        assertThat(onlyFrom.createdToExclusive()).isNull();

        // DUE accepts future dates and open/single-day ranges
        LocalDate future = TODAY.plusDays(30);
        TaskDateFilter dueFilter =
                TaskDateFilter.resolve(TaskDateField.DUE, future, future, BOGOTA, TODAY)
                        .orElseThrow();
        assertThat(dueFilter.field()).isEqualTo(TaskDateField.DUE);
        assertThat(dueFilter.dueFromInclusive()).isEqualTo(future);
        assertThat(dueFilter.dueToInclusive()).isEqualTo(future);
        assertThat(dueFilter.createdFromInclusive()).isNull();
        assertThat(dueFilter.createdToExclusive()).isNull();
    }
}
