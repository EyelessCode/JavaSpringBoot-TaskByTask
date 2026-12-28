package com.eyelesscode.task_by_task.task;

import java.time.Instant;

/**
 * Port for scheduling, rescheduling, or canceling pre-due reminder notifications (RF-20) in {@code
 * scheduled_tasks}.
 */
public interface TaskReminderSchedulePort {

    String TASK_NAME = "task-reminder-notification";
    String INSTANCE_PREFIX = "task-reminder-";

    static String instanceId(Long taskId, ReminderOffset offset) {
        return INSTANCE_PREFIX + taskId + "-" + offset.name();
    }

    void scheduleOrReschedule(Long taskId, ReminderOffset offset, Instant executionTime);

    void cancel(Long taskId, ReminderOffset offset);

    void cancelAllForTask(Long taskId);
}
