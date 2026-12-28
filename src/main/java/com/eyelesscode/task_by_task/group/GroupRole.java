package com.eyelesscode.task_by_task.group;

/** Closed set of membership roles inside a group (RF-09, Appendix B). */
public enum GroupRole {
    CREATOR,
    MANAGER,
    VISITOR;

    public boolean canManageTasksAndTags() {
        return this == CREATOR || this == MANAGER;
    }

    public boolean isCreator() {
        return this == CREATOR;
    }
}
