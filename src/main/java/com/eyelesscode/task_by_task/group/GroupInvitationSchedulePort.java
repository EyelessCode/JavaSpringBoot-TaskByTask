package com.eyelesscode.task_by_task.group;

import java.time.Instant;

/**
 * Port for scheduling, rescheduling, or canceling 24-hour group invitation expiration jobs ({@code
 * RF-10}) in {@code scheduled_tasks}.
 */
public interface GroupInvitationSchedulePort {

    String TASK_NAME = "group-invitation-expiration";
    String INSTANCE_PREFIX = "group-invitation-expire-";

    static String instanceId(Long invitationId) {
        return INSTANCE_PREFIX + invitationId;
    }

    void scheduleOrReschedule(Long invitationId, Instant executionTime);

    void cancel(Long invitationId);

    void cancelAllForGroup(Long groupId);

    void cancelAllForUser(Long userId);
}
