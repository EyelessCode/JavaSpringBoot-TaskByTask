package com.eyelesscode.task_by_task.user;

/**
 * Port allowing {@code user} to execute collaborative group/task/invitation cleanup before account
 * deletion ({@code RF-05}, {@code COL-REQ-04}) without introducing a circular dependency on {@code
 * group} or {@code task}.
 */
public interface UserAccountCollaborationPort {

    void prepareUserAccountDeletion(Long userId, String userDisplayName);
}
