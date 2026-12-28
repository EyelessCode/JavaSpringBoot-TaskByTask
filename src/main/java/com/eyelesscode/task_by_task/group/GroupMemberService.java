package com.eyelesscode.task_by_task.group;

import com.eyelesscode.task_by_task.group.dto.GroupMemberResponse;
import com.eyelesscode.task_by_task.group.dto.UpdateMemberRoleRequest;
import com.eyelesscode.task_by_task.shared.error.FieldValidationException;
import com.eyelesscode.task_by_task.shared.error.ResourceConflictException;
import com.eyelesscode.task_by_task.shared.error.ResourceNotFoundException;
import com.eyelesscode.task_by_task.shared.error.ValidationErrorDetail;
import com.eyelesscode.task_by_task.shared.notification.CollaborationNotificationPort;
import com.eyelesscode.task_by_task.shared.security.SecurityUtils;
import com.eyelesscode.task_by_task.shared.time.DateTimeProvider;
import com.eyelesscode.task_by_task.user.User;
import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Application service for listing group members, changing roles, kicking members, and leaving
 * shared groups ({@code RF-08}, {@code RF-09}, {@code RF-19}, {@code RF-30}).
 */
@Service
public class GroupMemberService {

    static final String MEMBER_NOT_FOUND_MESSAGE = "Miembro no encontrado en el grupo";
    static final String CREATOR_ROLE_IMMUTABLE_MESSAGE =
            "El rol del creador del grupo no puede modificarse";
    static final String CREATOR_CANNOT_KICK_SELF_MESSAGE =
            "El creador no puede expulsarse ni abandonar el grupo; solo puede eliminarlo";
    static final String CREATOR_CANNOT_LEAVE_MESSAGE =
            "El creador no puede abandonar el grupo; solo puede eliminarlo";
    static final String INVALID_ROLE_VALUE_MESSAGE = "El rol debe ser MANAGER o VISITOR";

    private final GroupAuthorizationService groupAuthorizationService;
    private final GroupMembershipRepository groupMembershipRepository;
    private final GroupTaskCollaborationPort groupTaskCollaborationPort;
    private final CollaborationNotificationPort collaborationNotificationPort;
    private final DateTimeProvider dateTimeProvider;

    public GroupMemberService(
            GroupAuthorizationService groupAuthorizationService,
            GroupMembershipRepository groupMembershipRepository,
            GroupTaskCollaborationPort groupTaskCollaborationPort,
            CollaborationNotificationPort collaborationNotificationPort,
            DateTimeProvider dateTimeProvider) {
        this.groupAuthorizationService = groupAuthorizationService;
        this.groupMembershipRepository = groupMembershipRepository;
        this.groupTaskCollaborationPort = groupTaskCollaborationPort;
        this.collaborationNotificationPort = collaborationNotificationPort;
        this.dateTimeProvider = dateTimeProvider;
    }

    @Transactional(readOnly = true)
    public List<GroupMemberResponse> listMembers(Long groupId) {
        Long userId = SecurityUtils.getCurrentUserId();
        groupAuthorizationService.requireMember(groupId, userId);

        return groupMembershipRepository.findByGroupIdOrderByRoleAndJoinedAt(groupId).stream()
                .map(GroupMemberService::toResponse)
                .toList();
    }

    @Transactional
    public GroupMemberResponse updateMemberRole(
            Long groupId, Long targetUserId, UpdateMemberRoleRequest request) {
        if (request.role() == GroupRole.CREATOR) {
            throw new FieldValidationException(
                    List.of(new ValidationErrorDetail("role", INVALID_ROLE_VALUE_MESSAGE)));
        }

        Long actorId = SecurityUtils.getCurrentUserId();
        GroupAccessContext ctx =
                groupAuthorizationService.requireCreatorForUpdate(groupId, actorId);
        Group group = ctx.group();

        GroupMembership membership =
                groupMembershipRepository
                        .findByGroupIdAndUserId(groupId, targetUserId)
                        .orElseThrow(() -> new ResourceNotFoundException(MEMBER_NOT_FOUND_MESSAGE));

        GroupRole currentRole = GroupRole.valueOf(membership.getRole());
        if (currentRole == GroupRole.CREATOR) {
            throw new ResourceConflictException(CREATOR_ROLE_IMMUTABLE_MESSAGE);
        }

        GroupRole targetRole = request.role();
        if (currentRole != targetRole) {
            membership.setRole(targetRole.name());
            groupMembershipRepository.saveAndFlush(membership);
            collaborationNotificationPort.notifyRoleChanged(
                    targetUserId, groupId, group.getName(), targetRole.name());
        }

        return toResponse(membership);
    }

    @Transactional
    public void kickMember(Long groupId, Long targetUserId) {
        Long actorId = SecurityUtils.getCurrentUserId();
        GroupAccessContext ctx =
                groupAuthorizationService.requireCreatorForUpdate(groupId, actorId);
        Group group = ctx.group();

        if (actorId.equals(targetUserId)) {
            throw new ResourceConflictException(CREATOR_CANNOT_KICK_SELF_MESSAGE);
        }

        GroupMembership targetMembership =
                groupMembershipRepository
                        .findByGroupIdAndUserId(groupId, targetUserId)
                        .orElseThrow(() -> new ResourceNotFoundException(MEMBER_NOT_FOUND_MESSAGE));

        List<GroupTaskCollaborationPort.UnassignedTaskInfo> unassignedTasks =
                groupTaskCollaborationPort.unassignMemberTasksAndCancelJobs(groupId, targetUserId);

        groupMembershipRepository.delete(targetMembership);
        groupMembershipRepository.flush();

        long remainingCount = groupMembershipRepository.countByGroupId(groupId);
        if (remainingCount == 1L) {
            Instant now = dateTimeProvider.now().truncatedTo(ChronoUnit.MICROS);
            ZoneId creatorZone = dateTimeProvider.parseZoneId(group.getCreator().getTimezone());
            groupTaskCollaborationPort.onRevertedToIndividual(groupId, creatorZone, now);
        }

        collaborationNotificationPort.notifyMemberKicked(targetUserId, groupId, group.getName());
        for (GroupTaskCollaborationPort.UnassignedTaskInfo task : unassignedTasks) {
            collaborationNotificationPort.notifyTaskUnassigned(
                    targetUserId, groupId, task.taskId(), task.title(), group.getName());
        }
    }

    @Transactional
    public void leaveGroup(Long groupId) {
        Long actorId = SecurityUtils.getCurrentUserId();
        GroupAccessContext ctx = groupAuthorizationService.requireMemberForUpdate(groupId, actorId);
        Group group = ctx.group();

        if (ctx.role().isCreator()) {
            throw new ResourceConflictException(CREATOR_CANNOT_LEAVE_MESSAGE);
        }

        GroupMembership myMembership =
                groupMembershipRepository
                        .findByGroupIdAndUserId(groupId, actorId)
                        .orElseThrow(() -> new ResourceNotFoundException(MEMBER_NOT_FOUND_MESSAGE));
        String actorName = myMembership.getUser().getDisplayName();

        groupTaskCollaborationPort.unassignMemberTasksAndCancelJobs(groupId, actorId);
        groupMembershipRepository.delete(myMembership);
        groupMembershipRepository.flush();

        List<GroupMembership> remaining =
                groupMembershipRepository.findByGroupIdOrderByRoleAndJoinedAt(groupId);
        if (remaining.size() == 1) {
            Instant now = dateTimeProvider.now().truncatedTo(ChronoUnit.MICROS);
            ZoneId creatorZone = dateTimeProvider.parseZoneId(group.getCreator().getTimezone());
            groupTaskCollaborationPort.onRevertedToIndividual(groupId, creatorZone, now);
        }

        for (GroupMembership member : remaining) {
            collaborationNotificationPort.notifyMemberLeft(
                    member.getUser().getId(), groupId, actorName, group.getName());
        }
    }

    private static GroupMemberResponse toResponse(GroupMembership membership) {
        User user = membership.getUser();
        return new GroupMemberResponse(
                user.getId(),
                user.getUsername(),
                user.getDisplayName(),
                GroupRole.valueOf(membership.getRole()),
                membership.getJoinedAt());
    }
}
