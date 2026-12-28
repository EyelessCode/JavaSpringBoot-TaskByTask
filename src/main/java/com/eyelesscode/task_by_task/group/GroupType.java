package com.eyelesscode.task_by_task.group;

/** Derived group type based on current member count (RF-08). */
public enum GroupType {
    INDIVIDUAL,
    SHARED;

    public static GroupType fromMemberCount(int memberCount) {
        return memberCount >= 2 ? SHARED : INDIVIDUAL;
    }
}
