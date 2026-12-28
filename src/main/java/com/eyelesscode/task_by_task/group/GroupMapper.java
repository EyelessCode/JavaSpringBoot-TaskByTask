package com.eyelesscode.task_by_task.group;

import com.eyelesscode.task_by_task.group.dto.GroupResponse;
import java.util.Objects;

public final class GroupMapper {

    private GroupMapper() {}

    public static GroupResponse toResponse(Group group) {
        return toResponse(group, 1, GroupRole.CREATOR);
    }

    public static GroupResponse toResponse(
            Group group, int memberCount, GroupRole currentUserRole) {
        Objects.requireNonNull(group, "group must not be null");
        Objects.requireNonNull(currentUserRole, "currentUserRole must not be null");
        return new GroupResponse(
                group.getId(),
                group.getName(),
                group.isPersonal(),
                group.getCreator().getId(),
                GroupType.fromMemberCount(memberCount),
                memberCount,
                currentUserRole,
                group.getCreatedAt(),
                group.getUpdatedAt());
    }
}
