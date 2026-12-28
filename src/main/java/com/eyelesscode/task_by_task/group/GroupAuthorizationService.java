package com.eyelesscode.task_by_task.group;

import com.eyelesscode.task_by_task.shared.error.ResourceNotFoundException;
import java.util.Optional;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

/**
 * Centralizes closed-role authorization checks ({@code CREATOR}, {@code MANAGER}, {@code VISITOR})
 * across groups, members, invitations, tasks, subtasks, reminders, and tags ({@code RF-09}).
 */
@Service
public class GroupAuthorizationService {

    public static final String GROUP_NOT_FOUND_MESSAGE = "Grupo no encontrado";
    public static final String ACCESS_DENIED_MESSAGE =
            "No tiene permisos para realizar esta acción";

    private final GroupRepository groupRepository;
    private final GroupMembershipRepository groupMembershipRepository;

    public GroupAuthorizationService(
            GroupRepository groupRepository, GroupMembershipRepository groupMembershipRepository) {
        this.groupRepository = groupRepository;
        this.groupMembershipRepository = groupMembershipRepository;
    }

    public Optional<Group> requireGroupForUpdate(Long groupId) {
        return groupRepository.findByIdForUpdateWithCreator(groupId);
    }

    public GroupAccessContext requireMember(Long groupId, Long userId) {
        Group group =
                groupRepository
                        .findByIdWithCreator(groupId)
                        .orElseThrow(() -> new ResourceNotFoundException(GROUP_NOT_FOUND_MESSAGE));
        return resolveAccessContext(group, userId);
    }

    public GroupAccessContext requireMemberForUpdate(Long groupId, Long userId) {
        Group group =
                groupRepository
                        .findByIdForUpdateWithCreator(groupId)
                        .orElseThrow(() -> new ResourceNotFoundException(GROUP_NOT_FOUND_MESSAGE));
        return resolveAccessContext(group, userId);
    }

    public GroupAccessContext requireManagerOrCreator(Long groupId, Long userId) {
        GroupAccessContext ctx = requireMember(groupId, userId);
        if (!ctx.role().canManageTasksAndTags()) {
            throw new AccessDeniedException(ACCESS_DENIED_MESSAGE);
        }
        return ctx;
    }

    public GroupAccessContext requireManagerOrCreatorForUpdate(Long groupId, Long userId) {
        GroupAccessContext ctx = requireMemberForUpdate(groupId, userId);
        if (!ctx.role().canManageTasksAndTags()) {
            throw new AccessDeniedException(ACCESS_DENIED_MESSAGE);
        }
        return ctx;
    }

    public GroupAccessContext requireCreator(Long groupId, Long userId) {
        GroupAccessContext ctx = requireMember(groupId, userId);
        if (!ctx.role().isCreator()) {
            throw new AccessDeniedException(ACCESS_DENIED_MESSAGE);
        }
        return ctx;
    }

    public GroupAccessContext requireCreatorForUpdate(Long groupId, Long userId) {
        GroupAccessContext ctx = requireMemberForUpdate(groupId, userId);
        if (!ctx.role().isCreator()) {
            throw new AccessDeniedException(ACCESS_DENIED_MESSAGE);
        }
        return ctx;
    }

    public void requireTaskCompletionPermission(
            GroupAccessContext ctx, Long taskAssignedUserId, Long userId) {
        if (ctx.role().canManageTasksAndTags()) {
            return;
        }
        if (ctx.role() == GroupRole.VISITOR
                && taskAssignedUserId != null
                && taskAssignedUserId.equals(userId)) {
            return;
        }
        throw new AccessDeniedException(ACCESS_DENIED_MESSAGE);
    }

    private GroupAccessContext resolveAccessContext(Group group, Long userId) {
        GroupMembership membership =
                groupMembershipRepository
                        .findByGroupIdAndUserId(group.getId(), userId)
                        .orElseThrow(() -> new AccessDeniedException(ACCESS_DENIED_MESSAGE));
        GroupRole role = GroupRole.valueOf(membership.getRole());
        int memberCount = Math.toIntExact(groupMembershipRepository.countByGroupId(group.getId()));
        return new GroupAccessContext(group, role, memberCount);
    }
}
