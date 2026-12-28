package com.eyelesscode.task_by_task.group;

/** Resolved membership and cardinality context for an authorized group access check (RF-09). */
public record GroupAccessContext(Group group, GroupRole role, int memberCount) {

    public boolean isShared() {
        return memberCount >= 2;
    }

    public GroupType type() {
        return GroupType.fromMemberCount(memberCount);
    }
}
