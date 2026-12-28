package com.eyelesscode.task_by_task.notification;

import com.eyelesscode.task_by_task.group.GroupMembershipRepository;
import com.eyelesscode.task_by_task.task.Task;
import com.eyelesscode.task_by_task.user.User;
import java.util.Objects;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Resolves the target recipient for task due and pre-due reminder notifications ({@code RNF-20},
 * {@code RF-28}, {@code RF-20}):
 *
 * <ul>
 *   <li>If {@code task.assignedUser != null}: notifies {@code assignedUser}.
 *   <li>If {@code task.assignedUser == null} in a {@code SHARED} group ({@code memberCount >= 2}):
 *       returns {@link Optional#empty()} ({@code no-op}).
 *   <li>If {@code task.assignedUser == null} in an {@code INDIVIDUAL} group: notifies {@code
 *       task.group.creator}.
 * </ul>
 */
@Component
public class TaskNotificationRecipientResolver {

    private final GroupMembershipRepository groupMembershipRepository;

    @Autowired
    public TaskNotificationRecipientResolver(GroupMembershipRepository groupMembershipRepository) {
        this.groupMembershipRepository = groupMembershipRepository;
    }

    TaskNotificationRecipientResolver() {
        this.groupMembershipRepository = null;
    }

    public Optional<User> resolveRecipient(Task task) {
        Objects.requireNonNull(task, "task must not be null");
        if (task.getAssignedUser() != null) {
            return Optional.of(task.getAssignedUser());
        }
        if (task.getGroup() == null || task.getGroup().getCreator() == null) {
            return Optional.empty();
        }
        if (groupMembershipRepository != null
                && groupMembershipRepository.countByGroupId(task.getGroup().getId()) >= 2L) {
            return Optional.empty();
        }
        return Optional.of(task.getGroup().getCreator());
    }
}
