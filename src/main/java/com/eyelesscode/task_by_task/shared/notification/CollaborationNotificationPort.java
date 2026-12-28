package com.eyelesscode.task_by_task.shared.notification;

import java.util.List;

/**
 * Decoupled port allowing {@code user}, {@code group}, {@code tag}, and {@code task} modules to
 * emit collaborative in-app notifications ({@code RF-30}) and trigger best-effort {@code
 * AFTER_COMMIT} Web Push delivery ({@code RF-27}) without depending on the {@code notification}
 * package.
 */
public interface CollaborationNotificationPort {

    void notifyInvitationReceived(
            Long recipientUserId,
            Long groupId,
            Long invitationId,
            String inviterName,
            String groupName);

    void notifyInvitationAccepted(
            Long creatorUserId,
            Long groupId,
            Long invitationId,
            String inviteeName,
            String groupName);

    void notifyInvitationRejected(
            Long creatorUserId,
            Long groupId,
            Long invitationId,
            String inviteeName,
            String groupName);

    void notifyInvitationExpired(
            Long creatorUserId,
            Long groupId,
            Long invitationId,
            String inviteeName,
            String groupName);

    void notifyMemberJoined(
            Long recipientUserId, Long groupId, String memberName, String groupName);

    void notifyMemberLeft(Long recipientUserId, Long groupId, String memberName, String groupName);

    void notifyMemberKicked(Long recipientUserId, Long groupId, String groupName);

    void notifyRoleChanged(Long recipientUserId, Long groupId, String groupName, String newRole);

    void notifyTaskAssigned(
            Long recipientUserId,
            Long groupId,
            Long taskId,
            String actorName,
            String taskTitle,
            String groupName);

    void notifyTaskUnassigned(
            Long recipientUserId, Long groupId, Long taskId, String taskTitle, String groupName);

    void notifyTaskCompletionChanged(
            Long recipientUserId,
            Long groupId,
            Long taskId,
            String actorName,
            String taskTitle,
            String groupName,
            boolean completed);

    void notifyTaskUpdated(
            Long recipientUserId,
            Long groupId,
            Long taskId,
            String actorName,
            String taskTitle,
            String groupName);

    void notifyTaskDeleted(
            Long recipientUserId,
            Long groupId,
            String actorName,
            String taskTitle,
            String groupName);

    void notifyGroupDeleted(
            Long recipientUserId, Long groupId, String groupName, List<String> assignedTaskTitles);
}
