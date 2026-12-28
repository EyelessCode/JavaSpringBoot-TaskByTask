package com.eyelesscode.task_by_task.group;

import com.eyelesscode.task_by_task.group.dto.CreateGroupInvitationRequest;
import com.eyelesscode.task_by_task.group.dto.GroupInvitationResponse;
import com.eyelesscode.task_by_task.shared.error.BadRequestException;
import com.eyelesscode.task_by_task.shared.error.ResourceConflictException;
import com.eyelesscode.task_by_task.shared.error.ResourceNotFoundException;
import com.eyelesscode.task_by_task.shared.notification.CollaborationNotificationPort;
import com.eyelesscode.task_by_task.shared.security.SecurityUtils;
import com.eyelesscode.task_by_task.shared.time.DateTimeProvider;
import com.eyelesscode.task_by_task.user.User;
import com.eyelesscode.task_by_task.user.UserRepository;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Application service for in-app group invitations ({@code RF-10}, {@code SHG-REQ-05}, {@code
 * SHG-REQ-07}) enforcing deadlock-free locking order {@code groups -> group_invitations -> tasks}.
 */
@Service
public class GroupInvitationService {

    static final int MAX_MEMBERS = 5;
    static final Duration INVITATION_TTL = Duration.ofHours(24);

    static final String PERSONAL_GROUP_FORBIDDEN_MESSAGE =
            "El grupo Personal no puede ser eliminado ni convertido en compartido";
    static final String GROUP_FULL_MESSAGE = "El grupo está lleno";
    static final String USER_NOT_FOUND_MESSAGE = "Usuario no encontrado";
    static final String SELF_INVITE_MESSAGE = "No puedes invitarte a ti mismo a un grupo";
    static final String ALREADY_MEMBER_MESSAGE = "El usuario ya es miembro de este grupo";
    static final String DUPLICATE_PENDING_MESSAGE =
            "Ya existe una invitación pendiente para este usuario en este grupo";
    static final String INVITATION_NOT_FOUND_MESSAGE = "Invitación no encontrada";
    static final String INVITATION_EXPIRED_MESSAGE = "La invitación ha caducado";
    static final String INVITATION_NOT_PENDING_MESSAGE = "La invitación ya no está pendiente";

    private final GroupAuthorizationService groupAuthorizationService;
    private final GroupMembershipRepository groupMembershipRepository;
    private final GroupInvitationRepository groupInvitationRepository;
    private final GroupInvitationSchedulePort groupInvitationSchedulePort;
    private final GroupInvitationExpirationHandler expirationHandler;
    private final GroupTaskCollaborationPort groupTaskCollaborationPort;
    private final CollaborationNotificationPort collaborationNotificationPort;
    private final UserRepository userRepository;
    private final DateTimeProvider dateTimeProvider;

    public GroupInvitationService(
            GroupAuthorizationService groupAuthorizationService,
            GroupMembershipRepository groupMembershipRepository,
            GroupInvitationRepository groupInvitationRepository,
            GroupInvitationSchedulePort groupInvitationSchedulePort,
            GroupInvitationExpirationHandler expirationHandler,
            GroupTaskCollaborationPort groupTaskCollaborationPort,
            CollaborationNotificationPort collaborationNotificationPort,
            UserRepository userRepository,
            DateTimeProvider dateTimeProvider) {
        this.groupAuthorizationService = groupAuthorizationService;
        this.groupMembershipRepository = groupMembershipRepository;
        this.groupInvitationRepository = groupInvitationRepository;
        this.groupInvitationSchedulePort = groupInvitationSchedulePort;
        this.expirationHandler = expirationHandler;
        this.groupTaskCollaborationPort = groupTaskCollaborationPort;
        this.collaborationNotificationPort = collaborationNotificationPort;
        this.userRepository = userRepository;
        this.dateTimeProvider = dateTimeProvider;
    }

    /** Specific conflict committed cleanly when an overdue invitation is lazily expired. */
    public static final class InvitationExpiredException extends ResourceConflictException {
        public InvitationExpiredException() {
            super(INVITATION_EXPIRED_MESSAGE);
        }
    }

    @Transactional
    public GroupInvitationResponse createInvitation(
            Long groupId, CreateGroupInvitationRequest request) {
        Long actorId = SecurityUtils.getCurrentUserId();
        GroupAccessContext ctx =
                groupAuthorizationService.requireCreatorForUpdate(groupId, actorId);
        Group group = ctx.group();

        if (group.isPersonal()) {
            throw new ResourceConflictException(PERSONAL_GROUP_FORBIDDEN_MESSAGE);
        }
        if (ctx.memberCount() >= MAX_MEMBERS) {
            throw new ResourceConflictException(GROUP_FULL_MESSAGE);
        }

        String identifier = request.identifier();
        User invitee =
                userRepository
                        .findByEmailIgnoreCase(identifier)
                        .or(() -> userRepository.findByUsernameIgnoreCase(identifier))
                        .orElseThrow(() -> new ResourceNotFoundException(USER_NOT_FOUND_MESSAGE));

        if (invitee.getId().equals(actorId)) {
            throw new BadRequestException(SELF_INVITE_MESSAGE);
        }
        if (groupMembershipRepository.existsByGroupIdAndUserId(groupId, invitee.getId())) {
            throw new ResourceConflictException(ALREADY_MEMBER_MESSAGE);
        }

        Instant now = dateTimeProvider.now().truncatedTo(ChronoUnit.MICROS);
        Optional<GroupInvitation> existingPending =
                groupInvitationRepository.findPendingByGroupIdAndInviteeId(
                        groupId, invitee.getId());
        if (existingPending.isPresent()) {
            GroupInvitation existing = existingPending.get();
            if (existing.getExpiresAt().isAfter(now)) {
                throw new ResourceConflictException(DUPLICATE_PENDING_MESSAGE);
            }
            // Overdue: transition lazily if still PENDING; even if another thread expired it
            // concurrently (returning false), allow re-invitation per INV-REQ-07.
            expirationHandler.expireInvitationIfDue(existing, now);
        }

        User inviter = group.getCreator();
        Instant expiresAt = now.plus(INVITATION_TTL);
        GroupInvitation saved =
                groupInvitationRepository.saveAndFlush(
                        new GroupInvitation(
                                group,
                                inviter,
                                invitee,
                                GroupInvitationStatus.PENDING,
                                now,
                                expiresAt,
                                null));

        groupInvitationSchedulePort.scheduleOrReschedule(saved.getId(), expiresAt);
        collaborationNotificationPort.notifyInvitationReceived(
                invitee.getId(), groupId, saved.getId(), inviter.getDisplayName(), group.getName());

        return GroupInvitationMapper.toResponse(saved);
    }

    @Transactional
    public List<GroupInvitationResponse> listGroupPendingInvitations(Long groupId) {
        Long actorId = SecurityUtils.getCurrentUserId();
        groupAuthorizationService.requireCreator(groupId, actorId);

        Instant now = dateTimeProvider.now().truncatedTo(ChronoUnit.MICROS);
        List<GroupInvitation> pending =
                groupInvitationRepository.findByGroupIdAndStatusOrderByCreatedAtDescIdDesc(
                        groupId, GroupInvitationStatus.PENDING);

        List<GroupInvitationResponse> active = new ArrayList<>();
        for (GroupInvitation invitation : pending) {
            if (!expirationHandler.expireInvitationIfDue(invitation, now)) {
                active.add(GroupInvitationMapper.toResponse(invitation));
            }
        }
        return active;
    }

    @Transactional
    public List<GroupInvitationResponse> listIncomingPendingInvitations() {
        Long userId = SecurityUtils.getCurrentUserId();
        Instant now = dateTimeProvider.now().truncatedTo(ChronoUnit.MICROS);
        List<GroupInvitation> pending =
                groupInvitationRepository.findByInviteeIdAndStatusOrderByCreatedAtDescIdDesc(
                        userId, GroupInvitationStatus.PENDING);

        List<GroupInvitationResponse> active = new ArrayList<>();
        for (GroupInvitation invitation : pending) {
            if (!expirationHandler.expireInvitationIfDue(invitation, now)) {
                active.add(GroupInvitationMapper.toResponse(invitation));
            }
        }
        return active;
    }

    @Transactional(noRollbackFor = InvitationExpiredException.class)
    public GroupInvitationResponse acceptInvitation(Long invitationId) {
        Long userId = SecurityUtils.getCurrentUserId();
        GroupInvitation unlocked =
                groupInvitationRepository
                        .findByIdWithDetails(invitationId)
                        .orElseThrow(
                                () -> new ResourceNotFoundException(INVITATION_NOT_FOUND_MESSAGE));
        if (!unlocked.getInvitee().getId().equals(userId)) {
            throw new AccessDeniedException(GroupAuthorizationService.ACCESS_DENIED_MESSAGE);
        }

        // Strict deadlock-free lock order: groups -> group_invitations -> tasks
        Long groupId = unlocked.getGroup().getId();
        Group group =
                groupAuthorizationService
                        .requireGroupForUpdate(groupId)
                        .orElseThrow(
                                () ->
                                        new ResourceNotFoundException(
                                                GroupAuthorizationService.GROUP_NOT_FOUND_MESSAGE));

        GroupInvitation invitation =
                groupInvitationRepository
                        .findByIdForUpdateWithDetails(invitationId)
                        .orElseThrow(
                                () -> new ResourceNotFoundException(INVITATION_NOT_FOUND_MESSAGE));

        Instant now = dateTimeProvider.now().truncatedTo(ChronoUnit.MICROS);
        if (invitation.getStatus() == GroupInvitationStatus.PENDING
                && !invitation.getExpiresAt().isAfter(now)) {
            expirationHandler.expireInvitationIfDue(invitation, now);
            throw new InvitationExpiredException();
        }
        if (invitation.getStatus() != GroupInvitationStatus.PENDING) {
            throw new ResourceConflictException(INVITATION_NOT_PENDING_MESSAGE);
        }

        long currentMemberCount = groupMembershipRepository.countByGroupId(groupId);
        if (currentMemberCount >= MAX_MEMBERS) {
            throw new ResourceConflictException(GROUP_FULL_MESSAGE);
        }

        if (currentMemberCount == 1L) {
            groupTaskCollaborationPort.onConvertedToShared(groupId);
        }

        List<GroupMembership> existingMembers =
                groupMembershipRepository.findByGroupIdOrderByRoleAndJoinedAt(groupId);

        User invitee = invitation.getInvitee();
        groupMembershipRepository.saveAndFlush(
                new GroupMembership(group, invitee, GroupRole.VISITOR.name(), now));

        invitation.setStatus(GroupInvitationStatus.ACCEPTED);
        invitation.setRespondedAt(now);
        groupInvitationRepository.saveAndFlush(invitation);
        groupInvitationSchedulePort.cancel(invitationId);

        collaborationNotificationPort.notifyInvitationAccepted(
                invitation.getInviter().getId(),
                groupId,
                invitationId,
                invitee.getDisplayName(),
                group.getName());
        for (GroupMembership member : existingMembers) {
            Long memberId = member.getUser().getId();
            if (!memberId.equals(invitee.getId())) {
                collaborationNotificationPort.notifyMemberJoined(
                        memberId, groupId, invitee.getDisplayName(), group.getName());
            }
        }

        return GroupInvitationMapper.toResponse(invitation);
    }

    @Transactional(noRollbackFor = InvitationExpiredException.class)
    public GroupInvitationResponse rejectInvitation(Long invitationId) {
        Long userId = SecurityUtils.getCurrentUserId();
        GroupInvitation unlocked =
                groupInvitationRepository
                        .findByIdWithDetails(invitationId)
                        .orElseThrow(
                                () -> new ResourceNotFoundException(INVITATION_NOT_FOUND_MESSAGE));
        if (!unlocked.getInvitee().getId().equals(userId)) {
            throw new AccessDeniedException(GroupAuthorizationService.ACCESS_DENIED_MESSAGE);
        }

        // Strict deadlock-free lock order: groups -> group_invitations
        Long groupId = unlocked.getGroup().getId();
        groupAuthorizationService.requireGroupForUpdate(groupId);

        GroupInvitation invitation =
                groupInvitationRepository
                        .findByIdForUpdateWithDetails(invitationId)
                        .orElseThrow(
                                () -> new ResourceNotFoundException(INVITATION_NOT_FOUND_MESSAGE));

        Instant now = dateTimeProvider.now().truncatedTo(ChronoUnit.MICROS);
        if (invitation.getStatus() == GroupInvitationStatus.PENDING
                && !invitation.getExpiresAt().isAfter(now)) {
            expirationHandler.expireInvitationIfDue(invitation, now);
            throw new InvitationExpiredException();
        }
        if (invitation.getStatus() != GroupInvitationStatus.PENDING) {
            throw new ResourceConflictException(INVITATION_NOT_PENDING_MESSAGE);
        }

        invitation.setStatus(GroupInvitationStatus.REJECTED);
        invitation.setRespondedAt(now);
        groupInvitationRepository.saveAndFlush(invitation);
        groupInvitationSchedulePort.cancel(invitationId);

        collaborationNotificationPort.notifyInvitationRejected(
                invitation.getInviter().getId(),
                groupId,
                invitationId,
                invitation.getInvitee().getDisplayName(),
                invitation.getGroup().getName());

        return GroupInvitationMapper.toResponse(invitation);
    }
}
