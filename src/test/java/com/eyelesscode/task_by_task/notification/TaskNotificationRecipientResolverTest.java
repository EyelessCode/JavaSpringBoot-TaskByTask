package com.eyelesscode.task_by_task.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.eyelesscode.task_by_task.group.Group;
import com.eyelesscode.task_by_task.task.Task;
import com.eyelesscode.task_by_task.user.User;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class TaskNotificationRecipientResolverTest {

    private static final Instant NOW = Instant.parse("2027-01-10T12:00:00Z");
    private final TaskNotificationRecipientResolver resolver =
            new TaskNotificationRecipientResolver();

    private static User user(Long id, String email) {
        User u = new User(email, "user" + id, "User " + id, "hash", "UTC", "24H", NOW, NOW);
        u.setId(id);
        return u;
    }

    @Test
    @DisplayName("RNF-20: prioriza assignedUser cuando está presente")
    void resolvesAssignedUserWhenPresent() {
        User creator = user(1L, "creator@example.com");
        User assignee = user(2L, "assignee@example.com");
        Group group = new Group(creator, "Personal", true, NOW, NOW);
        Task task = new Task(group, assignee, "Tarea", null, false, null, null, null, NOW, NOW);

        assertThat(resolver.resolveRecipient(task)).containsSame(assignee);
    }

    @Test
    @DisplayName("RNF-20: recurre al creador del grupo cuando assignedUser es nulo")
    void fallsBackToGroupCreatorWhenUnassigned() {
        User creator = user(1L, "creator@example.com");
        Group group = new Group(creator, "Personal", true, NOW, NOW);
        Task task = new Task(group, null, "Tarea", null, false, null, null, null, NOW, NOW);

        assertThat(resolver.resolveRecipient(task)).containsSame(creator);
    }

    @Test
    @DisplayName("Devuelve Optional.empty() si no hay assignedUser ni creator")
    void returnsEmptyWhenNeitherAssignedUserNorCreatorExists() {
        Task task = new Task(null, null, "Huérfana", null, false, null, null, null, NOW, NOW);

        assertThat(resolver.resolveRecipient(task)).isEmpty();
        assertThatThrownBy(() -> resolver.resolveRecipient(null))
                .isInstanceOf(NullPointerException.class);
    }
}
