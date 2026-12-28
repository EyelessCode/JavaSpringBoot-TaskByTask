package com.eyelesscode.task_by_task.notification;

/** Supported notification event types stored in {@code notifications.event_type}. */
public enum NotificationEventType {
    TASK_DUE,
    TASK_REMINDER,
    INVITATION_RECEIVED,
    INVITATION_ACCEPTED,
    INVITATION_REJECTED,
    INVITATION_EXPIRED,
    MEMBER_JOINED,
    MEMBER_LEFT,
    MEMBER_KICKED,
    ROLE_CHANGED,
    TASK_ASSIGNED,
    TASK_UNASSIGNED,
    TASK_COMPLETION_CHANGED,
    TASK_UPDATED,
    TASK_DELETED,
    GROUP_DELETED
}
