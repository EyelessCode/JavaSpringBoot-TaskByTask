package com.eyelesscode.task_by_task.task;

import com.eyelesscode.task_by_task.task.dto.ReminderResponse;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Objects;

/** Explicit manual mapper from {@link TaskReminder} to {@link ReminderResponse}. */
public final class TaskReminderMapper {

    private TaskReminderMapper() {}

    public static ReminderResponse toResponse(
            TaskReminder reminder, LocalDate dueDate, LocalTime dueTime, ZoneId userZone) {
        Objects.requireNonNull(reminder, "reminder must not be null");
        Objects.requireNonNull(dueDate, "dueDate must not be null");
        Objects.requireNonNull(dueTime, "dueTime must not be null");
        Objects.requireNonNull(userZone, "userZone must not be null");

        Instant triggerAt =
                reminder.getOffset().calculateTriggerInstant(dueDate, dueTime, userZone);
        return new ReminderResponse(
                reminder.getId(),
                reminder.getTask().getId(),
                reminder.getOffset(),
                triggerAt,
                reminder.getCreatedAt());
    }
}
