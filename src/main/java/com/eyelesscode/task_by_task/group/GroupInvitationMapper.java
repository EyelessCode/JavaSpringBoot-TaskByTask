package com.eyelesscode.task_by_task.group;

import com.eyelesscode.task_by_task.group.dto.GroupInvitationResponse;
import java.util.Objects;

/** Explicit manual mapper from {@link GroupInvitation} to {@link GroupInvitationResponse}. */
public final class GroupInvitationMapper {

    private GroupInvitationMapper() {}

    public static GroupInvitationResponse toResponse(GroupInvitation invitation) {
        Objects.requireNonNull(invitation, "invitation must not be null");
        return new GroupInvitationResponse(
                invitation.getId(),
                invitation.getGroup().getId(),
                invitation.getGroup().getName(),
                invitation.getInviter().getId(),
                invitation.getInviter().getUsername(),
                invitation.getInviter().getDisplayName(),
                invitation.getInvitee().getId(),
                invitation.getInvitee().getUsername(),
                invitation.getInvitee().getDisplayName(),
                invitation.getStatus(),
                invitation.getCreatedAt(),
                invitation.getExpiresAt(),
                invitation.getRespondedAt());
    }
}
