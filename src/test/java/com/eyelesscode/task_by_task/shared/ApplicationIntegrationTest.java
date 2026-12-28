package com.eyelesscode.task_by_task.shared;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.eyelesscode.task_by_task.auth.RecoveryCode;
import com.eyelesscode.task_by_task.auth.RecoveryCodeRepository;
import com.eyelesscode.task_by_task.group.Group;
import com.eyelesscode.task_by_task.group.GroupMembership;
import com.eyelesscode.task_by_task.group.GroupMembershipRepository;
import com.eyelesscode.task_by_task.group.GroupRepository;
import com.eyelesscode.task_by_task.notification.PushSubscription;
import com.eyelesscode.task_by_task.notification.PushSubscriptionRepository;
import com.eyelesscode.task_by_task.task.ReminderOffset;
import com.eyelesscode.task_by_task.task.Subtask;
import com.eyelesscode.task_by_task.task.SubtaskRepository;
import com.eyelesscode.task_by_task.task.Task;
import com.eyelesscode.task_by_task.task.TaskReminder;
import com.eyelesscode.task_by_task.task.TaskReminderRepository;
import com.eyelesscode.task_by_task.task.TaskRepository;
import com.eyelesscode.task_by_task.user.User;
import com.eyelesscode.task_by_task.user.UserRepository;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

class ApplicationIntegrationTest extends AbstractIntegrationTest {

    @Autowired private WebApplicationContext context;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private UserRepository userRepository;
    @Autowired private RecoveryCodeRepository recoveryCodeRepository;
    @Autowired private GroupRepository groupRepository;
    @Autowired private GroupMembershipRepository groupMembershipRepository;
    @Autowired private PushSubscriptionRepository pushSubscriptionRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private SubtaskRepository subtaskRepository;
    @Autowired private TaskReminderRepository taskReminderRepository;

    @Test
    @DisplayName(
            "Debe levantar el contexto de Spring Boot e inicializar el esquema completo vía Flyway")
    void shouldLoadContextAndInitializeSchemaWithFlyway() {
        // 1. Verificar que Flyway ejecutó la migración V1 exitosamente
        Integer flywayCount =
                jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM flyway_schema_history WHERE version = '1' AND success"
                                + " = TRUE",
                        Integer.class);
        assertThat(flywayCount).isEqualTo(1);

        // 2. Verificar que las 12 tablas de dominio e infraestructura existen en public schema
        List<String> tables =
                jdbcTemplate.queryForList(
                        "SELECT LOWER(table_name) FROM information_schema.tables WHERE table_schema"
                                + " = 'public'",
                        String.class);

        assertThat(tables)
                .contains(
                        "users",
                        "recovery_codes",
                        "groups",
                        "group_memberships",
                        "tags",
                        "tasks",
                        "task_tags",
                        "push_subscriptions",
                        "notifications",
                        "spring_session",
                        "spring_session_attributes",
                        "scheduled_tasks");
    }

    @Test
    @DisplayName(
            "Debe aplicar la migración V2 con las tablas subtasks y task_reminders y sus"
                    + " restricciones")
    void shouldApplyV2MigrationWithSubtasksAndRemindersTables() {
        Integer flywayV2Count =
                jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM flyway_schema_history WHERE version = '2' AND success"
                                + " = TRUE",
                        Integer.class);
        assertThat(flywayV2Count).isEqualTo(1);

        List<String> tables =
                jdbcTemplate.queryForList(
                        "SELECT LOWER(table_name) FROM information_schema.tables WHERE table_schema"
                                + " = 'public'",
                        String.class);
        assertThat(tables).contains("subtasks", "task_reminders");

        List<String> constraints =
                jdbcTemplate.queryForList(
                        "SELECT conname FROM pg_constraint WHERE conrelid IN"
                            + " ('public.subtasks'::regclass, 'public.task_reminders'::regclass)",
                        String.class);
        assertThat(constraints)
                .contains(
                        "chk_subtasks_title_len",
                        "chk_task_reminders_offset",
                        "uq_task_reminders_task_offset");

        List<String> indexes =
                jdbcTemplate.queryForList(
                        "SELECT indexname FROM pg_indexes WHERE schemaname = 'public' AND tablename"
                                + " = 'subtasks'",
                        String.class);
        assertThat(indexes).contains("idx_subtasks_task_order");
    }

    @Test
    @Transactional
    @DisplayName(
            "Debe persistir y consultar subtareas y recordatorios con ddl-auto=validate y"
                    + " eliminarlos en cascada")
    void shouldPersistAndQuerySubtasksAndReminders() {
        Instant now = Instant.parse("2027-01-01T12:00:00Z");
        User user =
                userRepository.saveAndFlush(
                        new User(
                                "subtasks@example.com",
                                "SubtaskUser1",
                                "Subtask User",
                                "{bcrypt}$2a$10$dummyhash",
                                "UTC",
                                "24H",
                                now,
                                now));
        Group group = groupRepository.saveAndFlush(new Group(user, "Personal", true, now, now));
        Task task =
                taskRepository.saveAndFlush(
                        new Task(
                                group,
                                null,
                                "Tarea con subtareas",
                                null,
                                false,
                                null,
                                LocalDate.of(2027, 1, 5),
                                LocalTime.of(10, 0),
                                now,
                                now));
        Task otherTask =
                taskRepository.saveAndFlush(
                        new Task(group, null, "Otra", null, false, null, null, null, now, now));

        Subtask first =
                subtaskRepository.saveAndFlush(new Subtask(task, "Paso 1", false, now, now));
        Subtask second =
                subtaskRepository.saveAndFlush(new Subtask(task, "Paso 2", true, now, now));
        subtaskRepository.saveAndFlush(new Subtask(otherTask, "Paso X", false, now, now));

        assertThat(subtaskRepository.findByTaskIdOrderByCreatedAtAscIdAsc(task.getId()))
                .extracting(Subtask::getId)
                .containsExactly(first.getId(), second.getId());
        assertThat(
                        subtaskRepository.findByTaskIdInOrderByCreatedAtAscIdAsc(
                                List.of(task.getId(), otherTask.getId())))
                .hasSize(3);
        assertThat(subtaskRepository.findByIdWithTaskGroupAndCreator(first.getId()))
                .hasValueSatisfying(
                        s ->
                                assertThat(s.getTask().getGroup().getCreator().getId())
                                        .isEqualTo(user.getId()));
        assertThat(subtaskRepository.countByTaskId(task.getId())).isEqualTo(2L);
        assertThat(subtaskRepository.countByTaskIdAndCompletedFalse(task.getId())).isEqualTo(1L);

        Instant later = now.plusSeconds(60);
        assertThat(subtaskRepository.updateCompletedByTaskId(task.getId(), true, later))
                .isEqualTo(1);
        assertThat(subtaskRepository.countByTaskIdAndCompletedFalse(task.getId())).isZero();
        assertThat(subtaskRepository.countByTaskIdAndCompletedFalse(otherTask.getId()))
                .isEqualTo(1L);

        Task reloadedTask = taskRepository.findById(task.getId()).orElseThrow();
        TaskReminder reminder =
                taskReminderRepository.saveAndFlush(
                        new TaskReminder(reloadedTask, ReminderOffset.HOURS_1, now));
        taskReminderRepository.saveAndFlush(
                new TaskReminder(reloadedTask, ReminderOffset.DAYS_1, now));
        assertThat(reminder.getId()).isNotNull();
        assertThat(taskReminderRepository.findByTaskId(task.getId()))
                .extracting(TaskReminder::getOffset)
                .containsExactlyInAnyOrder(ReminderOffset.HOURS_1, ReminderOffset.DAYS_1);
        assertThat(taskReminderRepository.findByTaskIdIn(List.of(task.getId(), otherTask.getId())))
                .hasSize(2);
        assertThat(
                        taskReminderRepository.findByTaskIdAndOffset(
                                task.getId(), ReminderOffset.HOURS_1))
                .isPresent();
        assertThat(
                        taskReminderRepository.existsByTaskIdAndOffset(
                                task.getId(), ReminderOffset.DAYS_1))
                .isTrue();
        assertThat(
                        taskReminderRepository.existsByTaskIdAndOffset(
                                task.getId(), ReminderOffset.MINUTES_15))
                .isFalse();

        taskReminderRepository.deleteByTaskId(task.getId());
        assertThat(taskReminderRepository.findByTaskId(task.getId())).isEmpty();

        taskReminderRepository.saveAndFlush(
                new TaskReminder(
                        taskRepository.findById(task.getId()).orElseThrow(),
                        ReminderOffset.MINUTES_30,
                        now));
        jdbcTemplate.update("DELETE FROM tasks WHERE id = ?", task.getId());
        Integer remainingSubtasks =
                jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM subtasks WHERE task_id = ?",
                        Integer.class,
                        task.getId());
        Integer remainingReminders =
                jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM task_reminders WHERE task_id = ?",
                        Integer.class,
                        task.getId());
        assertThat(remainingSubtasks).isZero();
        assertThat(remainingReminders).isZero();
    }

    @Test
    @Transactional
    @DisplayName(
            "Debe persistir y consultar entidades JPA base y sus repositorios con"
                    + " ddl-auto=validate")
    void shouldPersistAndQueryBaseEntitiesThroughRepositories() {
        Instant now = Instant.now();

        User user =
                new User(
                        "test@example.com",
                        "TestUser123",
                        "Test User",
                        "{bcrypt}$2a$10$dummyhash",
                        "UTC",
                        "24H",
                        now,
                        now);
        user = userRepository.saveAndFlush(user);
        assertThat(user.getId()).isNotNull();

        assertThat(userRepository.existsByEmailIgnoreCase("TEST@EXAMPLE.COM")).isTrue();
        assertThat(userRepository.existsByUsernameIgnoreCase("testuser123")).isTrue();
        assertThat(userRepository.findByEmailIgnoreCase("TEST@example.com")).isPresent();
        assertThat(userRepository.findByUsernameIgnoreCase("testuser123")).isPresent();
        assertThat(userRepository.existsByEmailIgnoreCaseAndIdNot("TEST@EXAMPLE.COM", user.getId()))
                .isFalse();
        assertThat(userRepository.existsByUsernameIgnoreCaseAndIdNot("testuser123", user.getId()))
                .isFalse();

        Group group = new Group(user, "Personal", true, now, now);
        group = groupRepository.saveAndFlush(group);
        assertThat(group.getId()).isNotNull();
        assertThat(groupRepository.findByCreatorIdAndIsPersonalTrue(user.getId())).isPresent();

        GroupMembership membership = new GroupMembership(group, user, "CREATOR", now);
        membership = groupMembershipRepository.saveAndFlush(membership);
        assertThat(membership.getId()).isNotNull();

        RecoveryCode code = new RecoveryCode(user, "{bcrypt}$2a$10$codehash", false, null, now);
        code = recoveryCodeRepository.saveAndFlush(code);
        assertThat(code.getId()).isNotNull();
        assertThat(recoveryCodeRepository.countByUserIdAndUsedFalse(user.getId())).isEqualTo(1L);
        assertThat(recoveryCodeRepository.findByUserIdAndUsedFalse(user.getId())).hasSize(1);

        recoveryCodeRepository.deleteByUserId(user.getId());
        assertThat(recoveryCodeRepository.countByUserIdAndUsedFalse(user.getId())).isZero();

        PushSubscription sub =
                new PushSubscription(
                        user,
                        "https://fcm.googleapis.com/fcm/send/123",
                        "p256dh-key",
                        "auth-key",
                        now);
        sub = pushSubscriptionRepository.saveAndFlush(sub);
        assertThat(sub.getId()).isNotNull();

        pushSubscriptionRepository.deleteByUserIdAndEndpoint(
                user.getId(), "https://fcm.googleapis.com/fcm/send/123");
        assertThat(pushSubscriptionRepository.findById(sub.getId())).isEmpty();
    }

    @Test
    @DisplayName(
            "Debe exponer el contrato OpenAPI /v3/api-docs y /swagger-ui/index.html con HTTP 200")
    void shouldExposeOpenApiDocsAndSwaggerUi() throws Exception {
        MockMvc mockMvc =
                MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();

        mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.openapi").isNotEmpty())
                .andExpect(
                        content()
                                .string(
                                        org.hamcrest.Matchers.containsString(
                                                "/api/v1/auth/login")));

        mockMvc.perform(get("/swagger-ui/index.html")).andExpect(status().isOk());
    }
}
