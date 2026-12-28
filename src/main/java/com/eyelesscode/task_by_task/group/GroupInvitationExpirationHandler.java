package com.eyelesscode.task_by_task.group;

import com.eyelesscode.task_by_task.shared.notification.CollaborationNotificationPort;
import com.eyelesscode.task_by_task.shared.time.DateTimeProvider;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Single atomic expiration handler shared by lazy expiration paths ({@code INV-REQ-01..05}) and the
 * {@code db-scheduler} {@code group-invitation-expiration} task ({@code INV-REQ-06}, {@code
 * EC-05}).
 */
@Service
public class GroupInvitationExpirationHandler {

    private static final Logger log =
            LoggerFactory.getLogger(GroupInvitationExpirationHandler.class);

    private final GroupInvitationRepository groupInvitationRepository;
    private final GroupInvitationSchedulePort groupInvitationSchedulePort;
    private final CollaborationNotificationPort collaborationNotificationPort;
    private final DateTimeProvider dateTimeProvider;

    public GroupInvitationExpirationHandler(
            GroupInvitationRepository groupInvitationRepository,
            GroupInvitationSchedulePort groupInvitationSchedulePort,
            CollaborationNotificationPort collaborationNotificationPort,
            DateTimeProvider dateTimeProvider) {
        this.groupInvitationRepository = groupInvitationRepository;
        this.groupInvitationSchedulePort = groupInvitationSchedulePort;
        this.collaborationNotificationPort = collaborationNotificationPort;
        this.dateTimeProvider = dateTimeProvider;
    }

    /**
     * Conditionally transitions a {@code PENDING} invitation with {@code expiresAt <= now} to
     * {@code EXPIRED}. Emits exactly one {@code INVITATION_EXPIRED} notification and cancels the
     * scheduled job only when this call performs the transition ({@code 1} row updated).
     */
    public boolean expireInvitationIfDue(GroupInvitation invitation, Instant now) {
        return expireInvitationIfDue(invitation, now, true);
    }

    private boolean expireInvitationIfDue(
            GroupInvitation invitation, Instant now, boolean cancelScheduledJob) {
        if (invitation.getStatus() != GroupInvitationStatus.PENDING
                || invitation.getExpiresAt().isAfter(now)) {
            return false;
        }
        Long invitationId = invitation.getId();
        Long inviterId = invitation.getInviter().getId();
        Long groupId = invitation.getGroup().getId();
        String groupName = invitation.getGroup().getName();
        String inviteeName = invitation.getInvitee().getDisplayName();

        int updated = groupInvitationRepository.expireIfPendingAndDue(invitationId, now);
        if (updated == 1) {
            if (cancelScheduledJob) {
                groupInvitationSchedulePort.cancel(invitationId);
            }
            collaborationNotificationPort.notifyInvitationExpired(
                    inviterId, groupId, invitationId, inviteeName, groupName);
            return true;
        }
        return false;
    }

    /**
     * Invoked by {@code db-scheduler} for {@code group-invitation-expire-{invitationId}}.
     *
     * @return non-empty future {@link Instant} if the job should be rescheduled, or empty when
     *     completed / no-op.
     */
    @Transactional
    public Optional<Instant> processExpirationJob(String taskInstanceId) {
        Long invitationId = parseInvitationId(taskInstanceId);
        if (invitationId == null) {
            log.warn(
                    "Identificador de instancia de expiración de invitación inválido '{}'; se"
                            + " descarta el job.",
                    taskInstanceId);
            return Optional.empty();
        }

        Optional<GroupInvitation> invitationOpt =
                groupInvitationRepository.findByIdWithDetails(invitationId);
        if (invitationOpt.isEmpty()) {
            return Optional.empty();
        }

        GroupInvitation invitation = invitationOpt.get();
        if (invitation.getStatus() != GroupInvitationStatus.PENDING) {
            return Optional.empty();
        }

        Instant now = dateTimeProvider.now().truncatedTo(ChronoUnit.MICROS);
        if (invitation.getExpiresAt().isAfter(now.plusSeconds(1))) {
            return Optional.of(invitation.getExpiresAt().truncatedTo(ChronoUnit.MICROS));
        }

        expireInvitationIfDue(invitation, now, false);
        return Optional.empty();
    }

    static Long parseInvitationId(String taskInstanceId) {
        if (taskInstanceId == null
                || !taskInstanceId.startsWith(GroupInvitationSchedulePort.INSTANCE_PREFIX)) {
            return null;
        }
        String suffix =
                taskInstanceId
                        .substring(GroupInvitationSchedulePort.INSTANCE_PREFIX.length())
                        .trim();
        if (suffix.isEmpty()) {
            return null;
        }
        try {
            long id = Long.parseLong(suffix);
            return id > 0 ? id : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }
}
