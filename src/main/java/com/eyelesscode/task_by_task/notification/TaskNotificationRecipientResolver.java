package com.eyelesscode.task_by_task.notification;

import com.eyelesscode.task_by_task.task.Task;
import com.eyelesscode.task_by_task.user.User;
import java.util.Objects;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * Resolves the target recipient for task due and pre-due reminder notifications ({@code RNF-20}).
 *
 * <p>Currently targets {@code task.assignedUser} when present, or {@code task.group.creator} for
 * individual groups. Structured as a single extension point so future shared groups ({@code
 * 007-shared-groups-and-collaboration}) can return {@link Optional#empty()} for unassigned tasks.
 */
@Component
public class TaskNotificationRecipientResolver {

    public Optional<User> resolveRecipient(Task task) {
        Objects.requireNonNull(task, "task must not be null");
        if (task.getAssignedUser() != null) {
            return Optional.of(task.getAssignedUser());
        }
        if (task.getGroup() != null && task.getGroup().getCreator() != null) {
            return Optional.of(task.getGroup().getCreator());
        }
        return Optional.empty();
    }
}
