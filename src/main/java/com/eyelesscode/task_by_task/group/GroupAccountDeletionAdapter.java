package com.eyelesscode.task_by_task.group;

import com.eyelesscode.task_by_task.shared.notification.CollaborationNotificationPort;
import com.eyelesscode.task_by_task.shared.time.DateTimeProvider;
import com.eyelesscode.task_by_task.user.UserAccountCollaborationPort;
import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * Implements {@link UserAccountCollaborationPort} for {@code DELETE /api/v1/users/me} ({@code
 * RF-05}, {@code COL-REQ-04}), locking groups strictly in {@code group.id ASC} order to avoid
 * deadlocks.
 */
@Component
public class GroupAccountDeletionAdapter implements UserAccountCollaborationPort {

    private final GroupRepository groupRepository;
    private final GroupMembershipRepository groupMembershipRepository;
    private final GroupTaskCollaborationPort groupTaskCollaborationPort;
    private final GroupInvitationSchedulePort groupInvitationSchedulePort;
    private final CollaborationNotificationPort collaborationNotificationPort;
    private final DateTimeProvider dateTimeProvider;

    public GroupAccountDeletionAdapter(
            GroupRepository groupRepository,
            GroupMembershipRepository groupMembershipRepository,
            GroupTaskCollaborationPort groupTaskCollaborationPort,
            GroupInvitationSchedulePort groupInvitationSchedulePort,
            CollaborationNotificationPort collaborationNotificationPort,
            DateTimeProvider dateTimeProvider) {
        this.groupRepository = groupRepository;
        this.groupMembershipRepository = groupMembershipRepository;
        this.groupTaskCollaborationPort = groupTaskCollaborationPort;
        this.groupInvitationSchedulePort = groupInvitationSchedulePort;
        this.collaborationNotificationPort = collaborationNotificationPort;
        this.dateTimeProvider = dateTimeProvider;
    }

    @Override
    public void prepareUserAccountDeletion(Long userId, String userDisplayName) {
        Instant now = dateTimeProvider.now().truncatedTo(ChronoUnit.MICROS);
        List<Long> groupIds =
                groupMembershipRepository.findByUserIdWithGroupOrderedByGroupId(userId).stream()
                        .map(m -> m.getGroup().getId())
                        .toList();

        for (Long groupId : groupIds) {
            Optional<Group> groupOpt = groupRepository.findByIdForUpdateWithCreator(groupId);
            if (groupOpt.isEmpty()) {
                continue;
            }
            Group group = groupOpt.get();
            List<GroupMembership> memberships =
                    groupMembershipRepository.findByGroupIdOrderByRoleAndJoinedAt(groupId);

            if (group.getCreator().getId().equals(userId)) {
                if (memberships.size() >= 2) {
                    Map<Long, List<String>> assignedTitlesByUser =
                            groupTaskCollaborationPort.getAssignedTaskTitlesByUser(groupId);
                    for (GroupMembership member : memberships) {
                        Long memberId = member.getUser().getId();
                        if (!memberId.equals(userId)) {
                            List<String> titles =
                                    assignedTitlesByUser.getOrDefault(memberId, List.of());
                            collaborationNotificationPort.notifyGroupDeleted(
                                    memberId, groupId, group.getName(), titles);
                        }
                    }
                }
                groupInvitationSchedulePort.cancelAllForGroup(groupId);
                groupMembershipRepository.deleteAll(memberships);
                groupMembershipRepository.flush();
                groupRepository.delete(group);
                groupRepository.flush();
            } else {
                groupTaskCollaborationPort.unassignMemberTasksAndCancelJobs(groupId, userId);
                memberships.stream()
                        .filter(m -> m.getUser().getId().equals(userId))
                        .findFirst()
                        .ifPresent(
                                m -> {
                                    groupMembershipRepository.delete(m);
                                    groupMembershipRepository.flush();
                                });

                List<GroupMembership> remaining =
                        groupMembershipRepository.findByGroupIdOrderByRoleAndJoinedAt(groupId);
                if (remaining.size() == 1) {
                    ZoneId creatorZone =
                            dateTimeProvider.parseZoneId(group.getCreator().getTimezone());
                    groupTaskCollaborationPort.onRevertedToIndividual(groupId, creatorZone, now);
                }
                for (GroupMembership member : remaining) {
                    collaborationNotificationPort.notifyMemberLeft(
                            member.getUser().getId(), groupId, userDisplayName, group.getName());
                }
            }
        }

        groupInvitationSchedulePort.cancelAllForUser(userId);
    }
}
