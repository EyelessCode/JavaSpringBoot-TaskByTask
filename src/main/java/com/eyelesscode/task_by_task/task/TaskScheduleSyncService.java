package com.eyelesscode.task_by_task.task;

import com.eyelesscode.task_by_task.shared.time.DateTimeProvider;
import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.Optional;
import org.springframework.stereotype.Service;

/**
 * Single coordinator keeping {@code task-due-notification} (TSK-REQ-11) and {@code
 * task-reminder-notification} (REM-REQ-10, REM-REQ-11) jobs in sync with a task's state.
 */
@Service
public class TaskScheduleSyncService {

    private final TaskDueSchedulePort taskDueSchedulePort;
    private final TaskReminderSchedulePort taskReminderSchedulePort;
    private final TaskReminderRepository taskReminderRepository;
    private final DateTimeProvider dateTimeProvider;

    public TaskScheduleSyncService(
            TaskDueSchedulePort taskDueSchedulePort,
            TaskReminderSchedulePort taskReminderSchedulePort,
            TaskReminderRepository taskReminderRepository,
            DateTimeProvider dateTimeProvider) {
        this.taskDueSchedulePort = taskDueSchedulePort;
        this.taskReminderSchedulePort = taskReminderSchedulePort;
        this.taskReminderRepository = taskReminderRepository;
        this.dateTimeProvider = dateTimeProvider;
    }

    public void syncDueAndReminders(Task task, ZoneId userZone, Instant now) {
        Objects.requireNonNull(task, "task must not be null");
        Objects.requireNonNull(userZone, "userZone must not be null");
        Objects.requireNonNull(now, "now must not be null");
        syncDue(task, userZone, now);
        syncReminders(task, userZone, now);
    }

    public void cancelAllJobsForTask(Long taskId) {
        Objects.requireNonNull(taskId, "taskId must not be null");
        taskDueSchedulePort.cancel(taskId);
        taskReminderSchedulePort.cancelAllForTask(taskId);
    }

    private void syncDue(Task task, ZoneId userZone, Instant now) {
        if (task.isCompleted()) {
            taskDueSchedulePort.cancel(task.getId());
            return;
        }
        Optional<Instant> triggerInstant =
                dateTimeProvider.calculateDueTriggerInstant(
                        task.getDueDate(), task.getDueTime(), userZone, now);
        if (triggerInstant.isPresent()) {
            taskDueSchedulePort.scheduleOrReschedule(
                    task.getId(), triggerInstant.get().truncatedTo(ChronoUnit.MICROS));
        } else {
            taskDueSchedulePort.cancel(task.getId());
        }
    }

    private void syncReminders(Task task, ZoneId userZone, Instant now) {
        Long taskId = task.getId();
        if (task.getDueDate() == null || task.getDueTime() == null) {
            taskReminderSchedulePort.cancelAllForTask(taskId);
            taskReminderRepository.deleteByTaskId(taskId);
            return;
        }
        if (task.isCompleted()) {
            taskReminderSchedulePort.cancelAllForTask(taskId);
            return;
        }
        for (TaskReminder reminder : taskReminderRepository.findByTaskId(taskId)) {
            ReminderOffset offset = reminder.getOffset();
            Instant triggerAt =
                    offset.calculateTriggerInstant(task.getDueDate(), task.getDueTime(), userZone);
            if (triggerAt.isAfter(now)) {
                taskReminderSchedulePort.scheduleOrReschedule(taskId, offset, triggerAt);
            } else {
                taskReminderSchedulePort.cancel(taskId, offset);
            }
        }
    }
}
