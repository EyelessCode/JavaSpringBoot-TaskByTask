package com.eyelesscode.task_by_task.notification;

import static org.assertj.core.api.Assertions.assertThat;

import com.eyelesscode.task_by_task.notification.dto.NotificationResponse;
import com.eyelesscode.task_by_task.task.ReminderOffset;
import com.eyelesscode.task_by_task.user.User;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class NotificationContentFormatterTest {

    private final NotificationContentFormatter formatter = new NotificationContentFormatter();

    @Test
    @DisplayName(
            "Formats date+time tasks in 24H (HH:mm) and 12H (h:mm a AM/PM) with dd/MM/yyyy (RNF-14,"
                    + " RF-04)")
    void formatsDateTimeIn24hAnd12h() {
        String content24h =
                formatter.formatTaskDueContent(
                        "Entregar informe",
                        "Universidad",
                        LocalDate.of(2026, 11, 18),
                        LocalTime.of(14, 30),
                        "24H");
        assertThat(content24h)
                .isEqualTo(
                        "La tarea \"Entregar informe\" del grupo \"Universidad\" vence el"
                                + " 18/11/2026 a las 14:30.");

        String content12hPm =
                formatter.formatTaskDueContent(
                        "Entregar informe",
                        "Universidad",
                        LocalDate.of(2026, 11, 18),
                        LocalTime.of(14, 30),
                        "12H");
        assertThat(content12hPm)
                .isEqualTo(
                        "La tarea \"Entregar informe\" del grupo \"Universidad\" vence el"
                                + " 18/11/2026 a las 2:30 PM.");

        String content12hAm =
                formatter.formatTaskDueContent(
                        "Desayuno",
                        "Personal",
                        LocalDate.of(2026, 5, 3),
                        LocalTime.of(9, 5),
                        "12h");
        assertThat(content12hAm)
                .isEqualTo(
                        "La tarea \"Desayuno\" del grupo \"Personal\" vence el 03/05/2026 a las"
                                + " 9:05 AM.");
    }

    @Test
    @DisplayName("Formats date-only tasks without fabricating 00:00 or 09:00 (NTF-REQ-15)")
    void formatsDateOnlyWithoutFabricatingTime() {
        String content =
                formatter.formatTaskDueContent(
                        "Pagar servicios", "Personal", LocalDate.of(2026, 11, 20), null, "12H");

        assertThat(content)
                .isEqualTo(
                        "La tarea \"Pagar servicios\" del grupo \"Personal\" vence el 20/11/2026.")
                .doesNotContain("00:00", "09:00", "9:00", "a las");
    }

    @Test
    @DisplayName(
            "Normalizes line breaks/tabs and truncates safely to <= 500 characters with ellipsis"
                    + " (EC-09)")
    void normalizesLineBreaksAndTruncatesSafelyTo500Chars() {
        String multiline =
                formatter.formatTaskDueContent(
                        "Línea 1\r\nLínea 2\tFin",
                        "Grupo\nA",
                        LocalDate.of(2026, 11, 18),
                        null,
                        "24H");
        assertThat(multiline)
                .isEqualTo(
                        "La tarea \"Línea 1 Línea 2 Fin\" del grupo \"Grupo A\" vence el"
                                + " 18/11/2026.");

        String hugeTitle = "X".repeat(600);
        String truncated =
                formatter.formatTaskDueContent(
                        hugeTitle,
                        "Personal",
                        LocalDate.of(2026, 11, 18),
                        LocalTime.of(16, 45),
                        "24H");

        assertThat(truncated).hasSize(500).endsWith("...");
    }

    @Test
    @DisplayName("NotificationMapper maps Notification entity to NotificationResponse")
    void notificationMapperMapsAllFields() {
        Instant now = Instant.parse("2026-11-18T15:00:00Z");
        User user = new User("u@example.com", "user1", "User One", "hash", "UTC", "24H", now, now);
        Notification notification =
                new Notification(user, NotificationEventType.TASK_DUE, "Contenido", false, now);
        notification.setId(77L);

        NotificationResponse res = NotificationMapper.toResponse(notification);
        assertThat(res.id()).isEqualTo(77L);
        assertThat(res.eventType()).isEqualTo("TASK_DUE");
        assertThat(res.content()).isEqualTo("Contenido");
        assertThat(res.read()).isFalse();
        assertThat(res.createdAt()).isEqualTo(now);
    }

    @Test
    @DisplayName(
            "Formats task reminder content for all 5 offsets, 24H/12H, line breaks and <= 500"
                    + " chars (REM-REQ-18, RNF-14)")
    void formatsTaskReminderContentAcrossOffsetsAndFormats() {
        assertThat(NotificationContentFormatter.REMINDER_PUSH_NOTIFICATION_TITLE)
                .isEqualTo("Recordatorio de tarea");

        String r24h =
                formatter.formatTaskReminderContent(
                        "Entregar informe",
                        "Universidad",
                        LocalDate.of(2027, 1, 10),
                        LocalTime.of(15, 30),
                        ReminderOffset.MINUTES_15,
                        "24H");
        assertThat(r24h)
                .isEqualTo(
                        "Recordatorio (15 minutos antes): la tarea \"Entregar informe\" del grupo"
                                + " \"Universidad\" vence el 10/01/2027 a las 15:30.");

        String r12h =
                formatter.formatTaskReminderContent(
                        "Cita\r\nmédica",
                        "Personal\tA",
                        LocalDate.of(2027, 1, 10),
                        LocalTime.of(15, 5),
                        ReminderOffset.DAYS_1,
                        "12H");
        assertThat(r12h)
                .isEqualTo(
                        "Recordatorio (1 día antes): la tarea \"Cita médica\" del grupo"
                                + " \"Personal A\" vence el 10/01/2027 a las 3:05 PM.");

        for (ReminderOffset offset : ReminderOffset.values()) {
            String msg =
                    formatter.formatTaskReminderContent(
                            "Tarea",
                            "Grupo",
                            LocalDate.of(2027, 1, 10),
                            LocalTime.of(9, 0),
                            offset,
                            "24H");
            assertThat(msg).contains(offset.spanishLabel()).contains("10/01/2027 a las 09:00.");
        }

        String truncated =
                formatter.formatTaskReminderContent(
                        "X".repeat(600),
                        "Personal",
                        LocalDate.of(2027, 1, 10),
                        LocalTime.of(16, 45),
                        ReminderOffset.HOURS_6,
                        "24H");
        assertThat(truncated).hasSize(500).endsWith("...");
    }

    @Test
    @DisplayName(
            "Formats all 14 collaborative events in Spanish, GROUP_DELETED 0/1/N tasks, line"
                    + " breaks and <= 500 chars (COL-REQ-01, RNF-14)")
    void formatsAllCollaborativeEventsInSpanish() {
        assertThat(NotificationContentFormatter.INVITATION_PUSH_NOTIFICATION_TITLE)
                .isEqualTo("Invitación a grupo");
        assertThat(NotificationContentFormatter.TASK_ASSIGNED_PUSH_NOTIFICATION_TITLE)
                .isEqualTo("Nueva tarea asignada");

        assertThat(formatter.formatInvitationReceivedContent("Ana", "Equipo\nA"))
                .isEqualTo("Ana te ha invitado a unirte al grupo \"Equipo A\".");
        assertThat(formatter.formatInvitationAcceptedContent("Luis", "Equipo A"))
                .isEqualTo("Luis aceptó tu invitación y se unió al grupo \"Equipo A\".");
        assertThat(formatter.formatInvitationRejectedContent("Luis", "Equipo A"))
                .isEqualTo("Luis rechazó tu invitación al grupo \"Equipo A\".");
        assertThat(formatter.formatInvitationExpiredContent("Luis", "Equipo A"))
                .isEqualTo("La invitación para Luis al grupo \"Equipo A\" ha expirado.");
        assertThat(formatter.formatMemberJoinedContent("Luis", "Equipo A"))
                .isEqualTo("Luis se ha unido al grupo \"Equipo A\".");
        assertThat(formatter.formatMemberLeftContent("Luis", "Equipo A"))
                .isEqualTo("Luis ha salido del grupo \"Equipo A\".");
        assertThat(formatter.formatMemberKickedContent("Equipo A"))
                .isEqualTo("Has sido expulsado del grupo \"Equipo A\".");
        assertThat(formatter.formatRoleChangedContent("Equipo A", "MANAGER"))
                .isEqualTo("Tu rol en el grupo \"Equipo A\" ha cambiado a Gestor.");
        assertThat(formatter.formatRoleChangedContent("Equipo A", "VISITOR"))
                .isEqualTo("Tu rol en el grupo \"Equipo A\" ha cambiado a Visitante.");
        assertThat(formatter.formatTaskAssignedContent("Ana", "Diseño", "Equipo A"))
                .isEqualTo("Ana te asignó la tarea \"Diseño\" en el grupo \"Equipo A\".");
        assertThat(formatter.formatTaskUnassignedContent("Diseño", "Equipo A"))
                .isEqualTo("La tarea \"Diseño\" del grupo \"Equipo A\" ya no está asignada a ti.");
        assertThat(formatter.formatTaskCompletionChangedContent("Ana", "Diseño", "Equipo A", true))
                .isEqualTo("Ana completó tu tarea asignada \"Diseño\" en el grupo \"Equipo A\".");
        assertThat(formatter.formatTaskCompletionChangedContent("Ana", "Diseño", "Equipo A", false))
                .isEqualTo("Ana reabrió tu tarea asignada \"Diseño\" en el grupo \"Equipo A\".");
        assertThat(formatter.formatTaskUpdatedContent("Ana", "Diseño", "Equipo A"))
                .isEqualTo("Ana actualizó tu tarea asignada \"Diseño\" en el grupo \"Equipo A\".");
        assertThat(formatter.formatTaskDeletedContent("Ana", "Diseño", "Equipo A"))
                .isEqualTo("Ana eliminó tu tarea asignada \"Diseño\" del grupo \"Equipo A\".");

        // GROUP_DELETED selective task details (0, 1, N)
        assertThat(formatter.formatGroupDeletedContent("Equipo A", List.of()))
                .isEqualTo("El grupo compartido \"Equipo A\" fue eliminado.")
                .doesNotContain("tarea");
        assertThat(formatter.formatGroupDeletedContent("Equipo A", List.of("Informe")))
                .isEqualTo(
                        "El grupo compartido \"Equipo A\" fue eliminado. Tu tarea asignada"
                                + " afectada fue: \"Informe\".");
        assertThat(formatter.formatGroupDeletedContent("Equipo A", List.of("T1", "T2")))
                .isEqualTo(
                        "El grupo compartido \"Equipo A\" fue eliminado. Tus 2 tareas asignadas"
                                + " afectadas fueron: \"T1\", \"T2\".");

        // Safe truncation <= 500 chars
        assertThat(formatter.formatTaskAssignedContent("Ana", "Z".repeat(600), "Equipo A"))
                .hasSize(500)
                .endsWith("...");
    }
}
