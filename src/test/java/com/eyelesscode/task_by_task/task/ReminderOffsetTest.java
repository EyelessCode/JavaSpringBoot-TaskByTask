package com.eyelesscode.task_by_task.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.eyelesscode.task_by_task.shared.time.DateTimeProvider;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class ReminderOffsetTest {

    private static final ZoneId BOGOTA = ZoneId.of("America/Bogota");
    private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");
    private static final ZoneId MADRID = ZoneId.of("Europe/Madrid");

    @Test
    @DisplayName("Debe exponer exactamente los 5 offsets fijos en orden determinista")
    void shouldExposeFiveFixedOffsetsInDeterministicOrder() {
        assertThat(ReminderOffset.values())
                .containsExactly(
                        ReminderOffset.MINUTES_15,
                        ReminderOffset.MINUTES_30,
                        ReminderOffset.HOURS_1,
                        ReminderOffset.HOURS_6,
                        ReminderOffset.DAYS_1);

        List<ReminderOffset> shuffled =
                Arrays.asList(
                        ReminderOffset.DAYS_1,
                        ReminderOffset.MINUTES_15,
                        ReminderOffset.HOURS_6,
                        ReminderOffset.MINUTES_30,
                        ReminderOffset.HOURS_1);
        assertThat(
                        shuffled.stream()
                                .sorted(Comparator.comparingInt(ReminderOffset::sortOrder))
                                .toList())
                .containsExactly(ReminderOffset.values());
        assertThat(ReminderOffset.MINUTES_15.sortOrder()).isEqualTo(1);
        assertThat(ReminderOffset.DAYS_1.sortOrder()).isEqualTo(5);
    }

    @Test
    @DisplayName("Debe exponer etiquetas en español para cada offset")
    void shouldExposeSpanishLabels() {
        assertThat(ReminderOffset.MINUTES_15.spanishLabel()).isEqualTo("15 minutos antes");
        assertThat(ReminderOffset.MINUTES_30.spanishLabel()).isEqualTo("30 minutos antes");
        assertThat(ReminderOffset.HOURS_1.spanishLabel()).isEqualTo("1 hora antes");
        assertThat(ReminderOffset.HOURS_6.spanishLabel()).isEqualTo("6 horas antes");
        assertThat(ReminderOffset.DAYS_1.spanishLabel()).isEqualTo("1 día antes");
    }

    @Test
    @DisplayName("Debe calcular el instante de disparo de cada offset relativo al vencimiento")
    void shouldCalculateTriggerInstantForEachOffset() {
        LocalDate date = LocalDate.of(2027, 3, 10);
        LocalTime time = LocalTime.of(18, 0);
        Instant due = ZonedDateTime.of(date, time, BOGOTA).toInstant();

        assertThat(ReminderOffset.MINUTES_15.calculateTriggerInstant(date, time, BOGOTA))
                .isEqualTo(due.minus(Duration.ofMinutes(15)));
        assertThat(ReminderOffset.MINUTES_30.calculateTriggerInstant(date, time, BOGOTA))
                .isEqualTo(due.minus(Duration.ofMinutes(30)));
        assertThat(ReminderOffset.HOURS_1.calculateTriggerInstant(date, time, BOGOTA))
                .isEqualTo(due.minus(Duration.ofHours(1)));
        assertThat(ReminderOffset.HOURS_6.calculateTriggerInstant(date, time, BOGOTA))
                .isEqualTo(due.minus(Duration.ofHours(6)));
        assertThat(ReminderOffset.DAYS_1.calculateTriggerInstant(date, time, BOGOTA))
                .isEqualTo(due.minus(Duration.ofDays(1)));
    }

    @Test
    @DisplayName("EC-10: DAYS_1 conserva la hora local de pared al cruzar el inicio de DST")
    void shouldPreserveWallClockForOneDayAcrossDstSpringForward() {
        // 2027-03-14 es el cambio de horario (spring forward) en America/New_York
        LocalDate date = LocalDate.of(2027, 3, 14);
        LocalTime time = LocalTime.of(10, 0);

        Instant trigger = ReminderOffset.DAYS_1.calculateTriggerInstant(date, time, NEW_YORK);

        assertThat(trigger)
                .isEqualTo(ZonedDateTime.of(LocalDate.of(2027, 3, 13), time, NEW_YORK).toInstant());
        Instant due = ZonedDateTime.of(date, time, NEW_YORK).toInstant();
        assertThat(Duration.between(trigger, due)).isEqualTo(Duration.ofHours(23));
    }

    @Test
    @DisplayName("EC-10: DAYS_1 conserva la hora local de pared al cruzar el fin de DST")
    void shouldPreserveWallClockForOneDayAcrossDstFallBack() {
        // 2027-10-31 termina el horario de verano en Europe/Madrid
        LocalDate date = LocalDate.of(2027, 10, 31);
        LocalTime time = LocalTime.of(9, 30);

        Instant trigger = ReminderOffset.DAYS_1.calculateTriggerInstant(date, time, MADRID);

        assertThat(trigger)
                .isEqualTo(ZonedDateTime.of(LocalDate.of(2027, 10, 30), time, MADRID).toInstant());
        Instant due = ZonedDateTime.of(date, time, MADRID).toInstant();
        assertThat(Duration.between(trigger, due)).isEqualTo(Duration.ofHours(25));
    }

    @Test
    @DisplayName("Debe truncar el instante de disparo a microsegundos")
    void shouldTruncateTriggerInstantToMicros() {
        LocalDate date = LocalDate.of(2027, 3, 10);
        LocalTime time = LocalTime.of(18, 0, 0, 123_456_789);

        Instant trigger = ReminderOffset.MINUTES_15.calculateTriggerInstant(date, time, BOGOTA);

        assertThat(trigger.getNano() % 1_000).isZero();
    }

    @Test
    @DisplayName("Debe rechazar argumentos nulos al calcular el instante de disparo")
    void shouldRejectNullArguments() {
        LocalDate date = LocalDate.of(2027, 3, 10);
        LocalTime time = LocalTime.of(18, 0);
        assertThatThrownBy(() -> ReminderOffset.HOURS_1.calculateTriggerInstant(null, time, BOGOTA))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> ReminderOffset.HOURS_1.calculateTriggerInstant(date, null, BOGOTA))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> ReminderOffset.HOURS_1.calculateTriggerInstant(date, time, null))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    @DisplayName(
            "DateTimeProvider.calculateDueInstant debe calcular el vencimiento en microsegundos")
    void shouldCalculateDueInstantWithDateTimeProvider() {
        DateTimeProvider provider =
                new DateTimeProvider(
                        Clock.fixed(Instant.parse("2027-01-01T00:00:00Z"), ZoneOffset.UTC));
        LocalDate date = LocalDate.of(2027, 3, 10);
        LocalTime time = LocalTime.of(18, 0, 0, 123_456_789);

        Instant due = provider.calculateDueInstant(date, time, BOGOTA);

        assertThat(due).isEqualTo(Instant.parse("2027-03-10T23:00:00.123456Z"));
        assertThatThrownBy(() -> provider.calculateDueInstant(null, time, BOGOTA))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> provider.calculateDueInstant(date, null, BOGOTA))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> provider.calculateDueInstant(date, time, null))
                .isInstanceOf(NullPointerException.class);
    }
}
