package com.eyelesscode.task_by_task.group;

import com.eyelesscode.task_by_task.group.dto.CreateGroupRequest;
import com.eyelesscode.task_by_task.group.dto.GroupResponse;
import com.eyelesscode.task_by_task.group.dto.UpdateGroupRequest;
import com.eyelesscode.task_by_task.shared.error.BadRequestException;
import com.eyelesscode.task_by_task.shared.error.ResourceConflictException;
import com.eyelesscode.task_by_task.shared.error.ResourceNotFoundException;
import com.eyelesscode.task_by_task.shared.notification.CollaborationNotificationPort;
import com.eyelesscode.task_by_task.shared.pagination.KeysetCursor;
import com.eyelesscode.task_by_task.shared.pagination.KeysetCursorCodec;
import com.eyelesscode.task_by_task.shared.pagination.KeysetPage;
import com.eyelesscode.task_by_task.shared.security.SecurityUtils;
import com.eyelesscode.task_by_task.shared.time.DateTimeProvider;
import com.eyelesscode.task_by_task.user.User;
import com.eyelesscode.task_by_task.user.UserRepository;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class GroupService {

    private static final int MIN_PAGE_LIMIT = 1;
    private static final int MAX_PAGE_LIMIT = 50;

    private final GroupRepository groupRepository;
    private final GroupMembershipRepository groupMembershipRepository;
    private final GroupAuthorizationService groupAuthorizationService;
    private final GroupTaskCollaborationPort groupTaskCollaborationPort;
    private final GroupInvitationSchedulePort groupInvitationSchedulePort;
    private final CollaborationNotificationPort collaborationNotificationPort;
    private final UserRepository userRepository;
    private final DateTimeProvider dateTimeProvider;
    private final KeysetCursorCodec keysetCursorCodec;
    private final JdbcTemplate jdbcTemplate;

    public GroupService(
            GroupRepository groupRepository,
            GroupMembershipRepository groupMembershipRepository,
            GroupAuthorizationService groupAuthorizationService,
            GroupTaskCollaborationPort groupTaskCollaborationPort,
            GroupInvitationSchedulePort groupInvitationSchedulePort,
            CollaborationNotificationPort collaborationNotificationPort,
            UserRepository userRepository,
            DateTimeProvider dateTimeProvider,
            KeysetCursorCodec keysetCursorCodec,
            JdbcTemplate jdbcTemplate) {
        this.groupRepository = groupRepository;
        this.groupMembershipRepository = groupMembershipRepository;
        this.groupAuthorizationService = groupAuthorizationService;
        this.groupTaskCollaborationPort = groupTaskCollaborationPort;
        this.groupInvitationSchedulePort = groupInvitationSchedulePort;
        this.collaborationNotificationPort = collaborationNotificationPort;
        this.userRepository = userRepository;
        this.dateTimeProvider = dateTimeProvider;
        this.keysetCursorCodec = keysetCursorCodec;
        this.jdbcTemplate = jdbcTemplate;
    }

    @Transactional
    public GroupResponse createGroup(CreateGroupRequest request) {
        Long userId = SecurityUtils.getCurrentUserId();
        User user =
                userRepository
                        .findById(userId)
                        .orElseThrow(() -> new ResourceNotFoundException("Usuario no encontrado"));

        Instant now = dateTimeProvider.now();
        Group savedGroup = groupRepository.save(new Group(user, request.name(), false, now, now));
        groupMembershipRepository.save(new GroupMembership(savedGroup, user, "CREATOR", now));

        return GroupMapper.toResponse(savedGroup);
    }

    @Transactional(readOnly = true)
    public GroupResponse getGroup(Long groupId) {
        Long userId = SecurityUtils.getCurrentUserId();
        GroupAccessContext ctx = groupAuthorizationService.requireMember(groupId, userId);
        return GroupMapper.toResponse(ctx.group(), ctx.memberCount(), ctx.role());
    }

    @Transactional(readOnly = true)
    public KeysetPage<GroupResponse> listGroups(String cursor, int limit) {
        if (limit < MIN_PAGE_LIMIT || limit > MAX_PAGE_LIMIT) {
            throw new BadRequestException("El límite de paginación debe estar entre 1 y 50");
        }

        Long userId = SecurityUtils.getCurrentUserId();
        Pageable pageable = PageRequest.of(0, limit + 1);

        List<GroupMembership> memberships;
        if (cursor == null) {
            memberships = groupRepository.findFirstPageMembershipsByUserId(userId, pageable);
        } else {
            KeysetCursor.GroupCursor decoded = keysetCursorCodec.decodeGroupCursor(cursor);
            memberships =
                    groupRepository.findNextPageMembershipsByUserId(
                            userId,
                            decoded.isPersonal(),
                            decoded.createdAt(),
                            decoded.id(),
                            pageable);
        }

        Map<Long, Integer> memberCountsByGroupId =
                memberships.isEmpty()
                        ? Map.of()
                        : groupMembershipRepository
                                .countMembersByGroupIdIn(
                                        memberships.stream()
                                                .map(m -> m.getGroup().getId())
                                                .toList())
                                .stream()
                                .collect(
                                        Collectors.toMap(
                                                GroupMembershipRepository.GroupMemberCountProjection
                                                        ::getGroupId,
                                                p -> Math.toIntExact(p.getMemberCount())));

        List<GroupResponse> responses =
                memberships.stream()
                        .map(
                                m ->
                                        GroupMapper.toResponse(
                                                m.getGroup(),
                                                memberCountsByGroupId.getOrDefault(
                                                        m.getGroup().getId(), 1),
                                                GroupRole.valueOf(m.getRole())))
                        .toList();
        String nextCursor = null;
        if (responses.size() > limit) {
            GroupResponse last = responses.get(limit - 1);
            nextCursor =
                    keysetCursorCodec.encodeGroupCursor(
                            last.isPersonal(), last.createdAt(), last.id());
        }

        return KeysetPage.of(responses, limit, nextCursor);
    }

    @Transactional
    public GroupResponse renameGroup(Long groupId, UpdateGroupRequest request) {
        Long userId = SecurityUtils.getCurrentUserId();
        GroupAccessContext ctx = groupAuthorizationService.requireCreator(groupId, userId);
        Group group = ctx.group();

        group.setName(request.name());
        group.setUpdatedAt(dateTimeProvider.now());
        Group savedGroup = groupRepository.save(group);

        return GroupMapper.toResponse(savedGroup, ctx.memberCount(), ctx.role());
    }

    @Transactional
    public void deleteGroup(Long groupId) {
        Long userId = SecurityUtils.getCurrentUserId();
        Group group =
                groupRepository
                        .findByIdForUpdate(groupId)
                        .orElseThrow(() -> new ResourceNotFoundException("Grupo no encontrado"));

        if (!group.getCreator().getId().equals(userId)) {
            throw new AccessDeniedException("No tiene permisos para realizar esta acción");
        }

        if (group.isPersonal()) {
            throw new ResourceConflictException(
                    "El grupo Personal no puede ser eliminado ni convertido en compartido");
        }

        List<GroupMembership> memberships =
                groupMembershipRepository.findByGroupIdOrderByRoleAndJoinedAt(groupId);
        if (memberships.size() >= 2) {
            Map<Long, List<String>> assignedTitlesByUser =
                    groupTaskCollaborationPort.getAssignedTaskTitlesByUser(groupId);
            for (GroupMembership member : memberships) {
                Long memberId = member.getUser().getId();
                if (!memberId.equals(userId)) {
                    List<String> titles = assignedTitlesByUser.getOrDefault(memberId, List.of());
                    collaborationNotificationPort.notifyGroupDeleted(
                            memberId, groupId, group.getName(), titles);
                }
            }
        }

        groupInvitationSchedulePort.cancelAllForGroup(groupId);
        jdbcTemplate.update(
                """
                DELETE FROM scheduled_tasks
                WHERE (task_name = 'task-due-notification'
                       AND task_instance IN (SELECT 'task-due-' || t.id FROM tasks t WHERE t.group_id = ?))
                   OR (task_name = 'task-reminder-notification'
                       AND split_part(task_instance, '-', 3) IN (SELECT t.id::text FROM tasks t WHERE t.group_id = ?))
                """,
                groupId,
                groupId);

        groupMembershipRepository.deleteAll(memberships);
        groupMembershipRepository.flush();
        groupRepository.delete(group);
        groupRepository.flush();
    }
}
