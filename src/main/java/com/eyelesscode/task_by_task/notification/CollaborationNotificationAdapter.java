package com.eyelesscode.task_by_task.notification;

import com.eyelesscode.task_by_task.shared.notification.CollaborationNotificationPort;
import com.eyelesscode.task_by_task.shared.time.DateTimeProvider;
import com.eyelesscode.task_by_task.user.User;
import com.eyelesscode.task_by_task.user.UserRepository;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/**
 * Default adapter implementing {@link CollaborationNotificationPort}: persists in-app {@link
 * Notification} rows within the caller's transaction (TX1) and publishes {@link
 * WebPushDispatchEvent} for {@code INVITATION_RECEIVED} and {@code TASK_ASSIGNED} so delivery runs
 * strictly {@code AFTER_COMMIT} ({@code COL-REQ-01}, {@code COL-REQ-05}, {@code RF-27}, {@code
 * RF-30}).
 */
@Component
public class CollaborationNotificationAdapter implements CollaborationNotificationPort {

    private final UserRepository userRepository;
    private final NotificationRepository notificationRepository;
    private final PushSubscriptionRepository pushSubscriptionRepository;
    private final NotificationContentFormatter contentFormatter;
    private final ApplicationEventPublisher eventPublisher;
    private final DateTimeProvider dateTimeProvider;

    public CollaborationNotificationAdapter(
            UserRepository userRepository,
            NotificationRepository notificationRepository,
            PushSubscriptionRepository pushSubscriptionRepository,
            NotificationContentFormatter contentFormatter,
            ApplicationEventPublisher eventPublisher,
            DateTimeProvider dateTimeProvider) {
        this.userRepository = userRepository;
        this.notificationRepository = notificationRepository;
        this.pushSubscriptionRepository = pushSubscriptionRepository;
        this.contentFormatter = contentFormatter;
        this.eventPublisher = eventPublisher;
        this.dateTimeProvider = dateTimeProvider;
    }

    @Override
    public void notifyInvitationReceived(
            Long recipientUserId,
            Long groupId,
            Long invitationId,
            String inviterName,
            String groupName) {
        String content = contentFormatter.formatInvitationReceivedContent(inviterName, groupName);
        persistAndOptionallyPush(
                recipientUserId,
                NotificationEventType.INVITATION_RECEIVED,
                content,
                invitationId,
                true,
                NotificationContentFormatter.INVITATION_PUSH_NOTIFICATION_TITLE,
                null,
                groupId);
    }

    @Override
    public void notifyInvitationAccepted(
            Long creatorUserId,
            Long groupId,
            Long invitationId,
            String inviteeName,
            String groupName) {
        persistInApp(
                creatorUserId,
                NotificationEventType.INVITATION_ACCEPTED,
                contentFormatter.formatInvitationAcceptedContent(inviteeName, groupName),
                invitationId);
    }

    @Override
    public void notifyInvitationRejected(
            Long creatorUserId,
            Long groupId,
            Long invitationId,
            String inviteeName,
            String groupName) {
        persistInApp(
                creatorUserId,
                NotificationEventType.INVITATION_REJECTED,
                contentFormatter.formatInvitationRejectedContent(inviteeName, groupName),
                invitationId);
    }

    @Override
    public void notifyInvitationExpired(
            Long creatorUserId,
            Long groupId,
            Long invitationId,
            String inviteeName,
            String groupName) {
        persistInApp(
                creatorUserId,
                NotificationEventType.INVITATION_EXPIRED,
                contentFormatter.formatInvitationExpiredContent(inviteeName, groupName),
                invitationId);
    }

    @Override
    public void notifyMemberJoined(
            Long recipientUserId, Long groupId, String memberName, String groupName) {
        persistInApp(
                recipientUserId,
                NotificationEventType.MEMBER_JOINED,
                contentFormatter.formatMemberJoinedContent(memberName, groupName),
                groupId);
    }

    @Override
    public void notifyMemberLeft(
            Long recipientUserId, Long groupId, String memberName, String groupName) {
        persistInApp(
                recipientUserId,
                NotificationEventType.MEMBER_LEFT,
                contentFormatter.formatMemberLeftContent(memberName, groupName),
                groupId);
    }

    @Override
    public void notifyMemberKicked(Long recipientUserId, Long groupId, String groupName) {
        persistInApp(
                recipientUserId,
                NotificationEventType.MEMBER_KICKED,
                contentFormatter.formatMemberKickedContent(groupName),
                groupId);
    }

    @Override
    public void notifyRoleChanged(
            Long recipientUserId, Long groupId, String groupName, String newRole) {
        persistInApp(
                recipientUserId,
                NotificationEventType.ROLE_CHANGED,
                contentFormatter.formatRoleChangedContent(groupName, newRole),
                groupId);
    }

    @Override
    public void notifyTaskAssigned(
            Long recipientUserId,
            Long groupId,
            Long taskId,
            String actorName,
            String taskTitle,
            String groupName) {
        String content =
                contentFormatter.formatTaskAssignedContent(actorName, taskTitle, groupName);
        persistAndOptionallyPush(
                recipientUserId,
                NotificationEventType.TASK_ASSIGNED,
                content,
                taskId,
                true,
                NotificationContentFormatter.TASK_ASSIGNED_PUSH_NOTIFICATION_TITLE,
                taskId,
                groupId);
    }

    @Override
    public void notifyTaskUnassigned(
            Long recipientUserId, Long groupId, Long taskId, String taskTitle, String groupName) {
        persistInApp(
                recipientUserId,
                NotificationEventType.TASK_UNASSIGNED,
                contentFormatter.formatTaskUnassignedContent(taskTitle, groupName),
                taskId);
    }

    @Override
    public void notifyTaskCompletionChanged(
            Long recipientUserId,
            Long groupId,
            Long taskId,
            String actorName,
            String taskTitle,
            String groupName,
            boolean completed) {
        persistInApp(
                recipientUserId,
                NotificationEventType.TASK_COMPLETION_CHANGED,
                contentFormatter.formatTaskCompletionChangedContent(
                        actorName, taskTitle, groupName, completed),
                taskId);
    }

    @Override
    public void notifyTaskUpdated(
            Long recipientUserId,
            Long groupId,
            Long taskId,
            String actorName,
            String taskTitle,
            String groupName) {
        persistInApp(
                recipientUserId,
                NotificationEventType.TASK_UPDATED,
                contentFormatter.formatTaskUpdatedContent(actorName, taskTitle, groupName),
                taskId);
    }

    @Override
    public void notifyTaskDeleted(
            Long recipientUserId,
            Long groupId,
            String actorName,
            String taskTitle,
            String groupName) {
        persistInApp(
                recipientUserId,
                NotificationEventType.TASK_DELETED,
                contentFormatter.formatTaskDeletedContent(actorName, taskTitle, groupName),
                null);
    }

    @Override
    public void notifyGroupDeleted(
            Long recipientUserId, Long groupId, String groupName, List<String> assignedTaskTitles) {
        persistInApp(
                recipientUserId,
                NotificationEventType.GROUP_DELETED,
                contentFormatter.formatGroupDeletedContent(groupName, assignedTaskTitles),
                null);
    }

    private void persistInApp(
            Long recipientUserId,
            NotificationEventType eventType,
            String content,
            Long referenceId) {
        persistAndOptionallyPush(
                recipientUserId, eventType, content, referenceId, false, null, null, null);
    }

    private void persistAndOptionallyPush(
            Long recipientUserId,
            NotificationEventType eventType,
            String content,
            Long referenceId,
            boolean sendPush,
            String pushTitle,
            Long pushTaskId,
            Long pushGroupId) {
        if (recipientUserId == null) {
            return;
        }
        Optional<User> recipientOpt = userRepository.findById(recipientUserId);
        if (recipientOpt.isEmpty()) {
            return;
        }
        User recipient = recipientOpt.get();
        Instant now = dateTimeProvider.now().truncatedTo(ChronoUnit.MICROS);
        Notification saved =
                notificationRepository.saveAndFlush(
                        new Notification(recipient, eventType, content, false, referenceId, now));
        if (!sendPush) {
            return;
        }
        List<WebPushDeliveryDispatcher.SubscriptionSnapshot> snapshots =
                pushSubscriptionRepository.findAllByUserId(recipientUserId).stream()
                        .map(
                                sub ->
                                        new WebPushDeliveryDispatcher.SubscriptionSnapshot(
                                                sub.getId(),
                                                sub.getEndpoint(),
                                                sub.getP256dh(),
                                                sub.getAuth()))
                        .toList();
        WebPushPayload payload =
                new WebPushPayload(
                        saved.getId(),
                        eventType.name(),
                        pushTitle,
                        content,
                        pushTaskId,
                        pushGroupId,
                        referenceId,
                        now);
        eventPublisher.publishEvent(new WebPushDispatchEvent(payload, snapshots, now));
    }
}
