package com.eyelesscode.task_by_task.notification;

import com.eyelesscode.task_by_task.task.ReminderOffset;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * Formats localized Spanish due-notification messages complying with {@code RNF-14} ({@code
 * dd/MM/yyyy}), {@code RF-04} ({@code 24H}/{@code 12H}), and the 500-character column limit.
 */
@Component
public class NotificationContentFormatter {

    public static final int MAX_CONTENT_LENGTH = 500;
    public static final String PUSH_NOTIFICATION_TITLE = "Tarea por vencer";
    public static final String REMINDER_PUSH_NOTIFICATION_TITLE = "Recordatorio de tarea";
    public static final String INVITATION_PUSH_NOTIFICATION_TITLE = "Invitación a grupo";
    public static final String TASK_ASSIGNED_PUSH_NOTIFICATION_TITLE = "Nueva tarea asignada";

    private static final DateTimeFormatter DATE_FORMATTER =
            DateTimeFormatter.ofPattern("dd/MM/yyyy", Locale.ROOT);
    private static final DateTimeFormatter TIME_24H_FORMATTER =
            DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT);
    private static final DateTimeFormatter TIME_12H_FORMATTER =
            DateTimeFormatter.ofPattern("h:mm a", Locale.US);
    private static final Pattern LINE_BREAK_OR_TAB = Pattern.compile("[\\r\\n\\t]+");

    public String formatTaskDueContent(
            String taskTitle,
            String groupName,
            LocalDate dueDate,
            LocalTime dueTime,
            String recipientTimeFormat) {
        Objects.requireNonNull(taskTitle, "taskTitle must not be null");
        Objects.requireNonNull(groupName, "groupName must not be null");
        Objects.requireNonNull(dueDate, "dueDate must not be null");

        String cleanTitle = sanitizeInlineText(taskTitle);
        String cleanGroup = sanitizeInlineText(groupName);
        String dateFormatted = dueDate.format(DATE_FORMATTER);

        String message;
        if (dueTime == null) {
            message =
                    "La tarea \""
                            + cleanTitle
                            + "\" del grupo \""
                            + cleanGroup
                            + "\" vence el "
                            + dateFormatted
                            + ".";
        } else {
            boolean use12Hour = "12H".equalsIgnoreCase(recipientTimeFormat);
            String timeFormatted =
                    dueTime.format(use12Hour ? TIME_12H_FORMATTER : TIME_24H_FORMATTER);
            message =
                    "La tarea \""
                            + cleanTitle
                            + "\" del grupo \""
                            + cleanGroup
                            + "\" vence el "
                            + dateFormatted
                            + " a las "
                            + timeFormatted
                            + ".";
        }

        if (message.length() > MAX_CONTENT_LENGTH) {
            return message.substring(0, MAX_CONTENT_LENGTH - 3) + "...";
        }
        return message;
    }

    public String formatTaskReminderContent(
            String taskTitle,
            String groupName,
            LocalDate dueDate,
            LocalTime dueTime,
            ReminderOffset offset,
            String recipientTimeFormat) {
        Objects.requireNonNull(taskTitle, "taskTitle must not be null");
        Objects.requireNonNull(groupName, "groupName must not be null");
        Objects.requireNonNull(dueDate, "dueDate must not be null");
        Objects.requireNonNull(dueTime, "dueTime must not be null");
        Objects.requireNonNull(offset, "offset must not be null");

        String cleanTitle = sanitizeInlineText(taskTitle);
        String cleanGroup = sanitizeInlineText(groupName);
        String dateFormatted = dueDate.format(DATE_FORMATTER);
        boolean use12Hour = "12H".equalsIgnoreCase(recipientTimeFormat);
        String timeFormatted = dueTime.format(use12Hour ? TIME_12H_FORMATTER : TIME_24H_FORMATTER);

        String message =
                "Recordatorio ("
                        + offset.spanishLabel()
                        + "): la tarea \""
                        + cleanTitle
                        + "\" del grupo \""
                        + cleanGroup
                        + "\" vence el "
                        + dateFormatted
                        + " a las "
                        + timeFormatted
                        + ".";

        return truncate(message);
    }

    public String formatInvitationReceivedContent(String inviterName, String groupName) {
        return truncate(
                sanitizeInlineText(inviterName)
                        + " te ha invitado a unirte al grupo \""
                        + sanitizeInlineText(groupName)
                        + "\".");
    }

    public String formatInvitationAcceptedContent(String inviteeName, String groupName) {
        return truncate(
                sanitizeInlineText(inviteeName)
                        + " aceptó tu invitación y se unió al grupo \""
                        + sanitizeInlineText(groupName)
                        + "\".");
    }

    public String formatInvitationRejectedContent(String inviteeName, String groupName) {
        return truncate(
                sanitizeInlineText(inviteeName)
                        + " rechazó tu invitación al grupo \""
                        + sanitizeInlineText(groupName)
                        + "\".");
    }

    public String formatInvitationExpiredContent(String inviteeName, String groupName) {
        return truncate(
                "La invitación para "
                        + sanitizeInlineText(inviteeName)
                        + " al grupo \""
                        + sanitizeInlineText(groupName)
                        + "\" ha expirado.");
    }

    public String formatMemberJoinedContent(String memberName, String groupName) {
        return truncate(
                sanitizeInlineText(memberName)
                        + " se ha unido al grupo \""
                        + sanitizeInlineText(groupName)
                        + "\".");
    }

    public String formatMemberLeftContent(String memberName, String groupName) {
        return truncate(
                sanitizeInlineText(memberName)
                        + " ha salido del grupo \""
                        + sanitizeInlineText(groupName)
                        + "\".");
    }

    public String formatMemberKickedContent(String groupName) {
        return truncate("Has sido expulsado del grupo \"" + sanitizeInlineText(groupName) + "\".");
    }

    public String formatRoleChangedContent(String groupName, String newRole) {
        return truncate(
                "Tu rol en el grupo \""
                        + sanitizeInlineText(groupName)
                        + "\" ha cambiado a "
                        + spanishRoleLabel(newRole)
                        + ".");
    }

    public String formatTaskAssignedContent(String actorName, String taskTitle, String groupName) {
        return truncate(
                sanitizeInlineText(actorName)
                        + " te asignó la tarea \""
                        + sanitizeInlineText(taskTitle)
                        + "\" en el grupo \""
                        + sanitizeInlineText(groupName)
                        + "\".");
    }

    public String formatTaskUnassignedContent(String taskTitle, String groupName) {
        return truncate(
                "La tarea \""
                        + sanitizeInlineText(taskTitle)
                        + "\" del grupo \""
                        + sanitizeInlineText(groupName)
                        + "\" ya no está asignada a ti.");
    }

    public String formatTaskCompletionChangedContent(
            String actorName, String taskTitle, String groupName, boolean completed) {
        String stateLabel = completed ? "completó" : "reabrió";
        return truncate(
                sanitizeInlineText(actorName)
                        + " "
                        + stateLabel
                        + " tu tarea asignada \""
                        + sanitizeInlineText(taskTitle)
                        + "\" en el grupo \""
                        + sanitizeInlineText(groupName)
                        + "\".");
    }

    public String formatTaskUpdatedContent(String actorName, String taskTitle, String groupName) {
        return truncate(
                sanitizeInlineText(actorName)
                        + " actualizó tu tarea asignada \""
                        + sanitizeInlineText(taskTitle)
                        + "\" en el grupo \""
                        + sanitizeInlineText(groupName)
                        + "\".");
    }

    public String formatTaskDeletedContent(String actorName, String taskTitle, String groupName) {
        return truncate(
                sanitizeInlineText(actorName)
                        + " eliminó tu tarea asignada \""
                        + sanitizeInlineText(taskTitle)
                        + "\" del grupo \""
                        + sanitizeInlineText(groupName)
                        + "\".");
    }

    public String formatGroupDeletedContent(String groupName, List<String> assignedTaskTitles) {
        String base = "El grupo compartido \"" + sanitizeInlineText(groupName) + "\" fue eliminado";
        if (assignedTaskTitles == null || assignedTaskTitles.isEmpty()) {
            return truncate(base + ".");
        }
        String joined =
                assignedTaskTitles.stream()
                        .filter(Objects::nonNull)
                        .map(t -> "\"" + sanitizeInlineText(t) + "\"")
                        .collect(Collectors.joining(", "));
        if (assignedTaskTitles.size() == 1) {
            return truncate(base + ". Tu tarea asignada afectada fue: " + joined + ".");
        }
        return truncate(
                base
                        + ". Tus "
                        + assignedTaskTitles.size()
                        + " tareas asignadas afectadas fueron: "
                        + joined
                        + ".");
    }

    private static String spanishRoleLabel(String role) {
        if ("MANAGER".equalsIgnoreCase(role)) {
            return "Gestor";
        }
        if ("VISITOR".equalsIgnoreCase(role)) {
            return "Visitante";
        }
        if ("CREATOR".equalsIgnoreCase(role)) {
            return "Creador";
        }
        return sanitizeInlineText(role);
    }

    private static String truncate(String message) {
        if (message.length() > MAX_CONTENT_LENGTH) {
            return message.substring(0, MAX_CONTENT_LENGTH - 3) + "...";
        }
        return message;
    }

    private static String sanitizeInlineText(String raw) {
        if (raw == null) {
            return "";
        }
        return LINE_BREAK_OR_TAB.matcher(raw).replaceAll(" ").trim();
    }
}
