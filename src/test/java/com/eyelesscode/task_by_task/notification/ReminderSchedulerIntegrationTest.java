package com.eyelesscode.task_by_task.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.eyelesscode.task_by_task.group.Group;
import com.eyelesscode.task_by_task.group.GroupRepository;
import com.eyelesscode.task_by_task.shared.AbstractIntegrationTest;
import com.eyelesscode.task_by_task.task.ReminderOffset;
import com.eyelesscode.task_by_task.task.Task;
import com.eyelesscode.task_by_task.task.TaskReminder;
import com.eyelesscode.task_by_task.task.TaskReminderRepository;
import com.eyelesscode.task_by_task.task.TaskReminderSchedulePort;
import com.eyelesscode.task_by_task.task.TaskRepository;
import com.eyelesscode.task_by_task.user.User;
import com.eyelesscode.task_by_task.user.UserRepository;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;

@TestPropertySource(
        properties = {"db-scheduler.enabled=true", "db-scheduler.polling-interval=200ms"})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ReminderSchedulerIntegrationTest extends AbstractIntegrationTest {

    @Autowired private TaskReminderSchedulePort taskReminderSchedulePort;
    @Autowired private UserRepository userRepository;
    @Autowired private GroupRepository groupRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private TaskReminderRepository taskReminderRepository;
    @Autowired private NotificationRepository notificationRepository;
    @Autowired private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void setUp() {
        jdbcTemplate.update(
                "DELETE FROM scheduled_tasks WHERE task_name = ?",
                TaskReminderSchedulePort.TASK_NAME);
        userRepository.deleteAll();
    }

    @Test
    @DisplayName(
            "db-scheduler ejecuta task-reminder-notification, persiste TASK_REMINDER y elimina el"
                    + " job completado")
    void schedulerAutomaticallyExecutesReminderNotificationAndRemovesJob() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        LocalDateTime dueSoon = LocalDateTime.ofInstant(now.plusSeconds(600), ZoneOffset.UTC);

        User user =
                userRepository.save(
                        new User(
                                "remsched1@example.com",
                                "remsched1",
                                "Rem Sched",
                                "hash",
                                "UTC",
                                "24H",
                                now,
                                now));
        Group group = groupRepository.save(new Group(user, "Personal", true, now, now));
        Task task =
                taskRepository.save(
                        new Task(
                                group,
                                null,
                                "Recordatorio ya",
                                null,
                                false,
                                null,
                                dueSoon.toLocalDate(),
                                dueSoon.toLocalTime(),
                                now,
                                now));
        taskReminderRepository.save(new TaskReminder(task, ReminderOffset.MINUTES_15, now));

        taskReminderSchedulePort.scheduleOrReschedule(
                task.getId(), ReminderOffset.MINUTES_15, now.minusSeconds(1));

        await().atMost(Duration.ofSeconds(10))
                .pollInterval(Duration.ofMillis(150))
                .untilAsserted(
                        () -> {
                            assertThat(
                                            notificationRepository.countByUserIdAndReadFalse(
                                                    user.getId()))
                                    .isEqualTo(1L);
                            assertThat(
                                            findScheduledExecutionTime(
                                                    task.getId(), ReminderOffset.MINUTES_15))
                                    .isNull();
                        });
    }

    @Test
    @DisplayName(
            "REM-REQ-17: db-scheduler reprograma task-reminder-notification cuando triggerAt > now"
                    + " + 1s")
    void schedulerReschedulesPostponedReminderWithoutNotifying() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        LocalDateTime dueLater =
                LocalDateTime.ofInstant(now.plusSeconds(7200), ZoneOffset.UTC)
                        .truncatedTo(ChronoUnit.SECONDS);

        User user =
                userRepository.save(
                        new User(
                                "remsched2@example.com",
                                "remsched2",
                                "Rem Sched 2",
                                "hash",
                                "UTC",
                                "24H",
                                now,
                                now));
        Group group = groupRepository.save(new Group(user, "Personal", true, now, now));
        Task task =
                taskRepository.save(
                        new Task(
                                group,
                                null,
                                "Pospuesta",
                                null,
                                false,
                                null,
                                dueLater.toLocalDate(),
                                dueLater.toLocalTime(),
                                now,
                                now));
        taskReminderRepository.save(new TaskReminder(task, ReminderOffset.MINUTES_15, now));

        Instant expectedTrigger =
                ReminderOffset.MINUTES_15.calculateTriggerInstant(
                        dueLater.toLocalDate(), dueLater.toLocalTime(), ZoneOffset.UTC);

        taskReminderSchedulePort.scheduleOrReschedule(
                task.getId(), ReminderOffset.MINUTES_15, now.minusSeconds(1));

        await().atMost(Duration.ofSeconds(10))
                .pollInterval(Duration.ofMillis(150))
                .untilAsserted(
                        () -> {
                            Instant execTime =
                                    findScheduledExecutionTime(
                                            task.getId(), ReminderOffset.MINUTES_15);
                            assertThat(execTime).isEqualTo(expectedTrigger);
                            assertThat(
                                            notificationRepository.countByUserIdAndReadFalse(
                                                    user.getId()))
                                    .isZero();
                        });
    }

    private Instant findScheduledExecutionTime(Long taskId, ReminderOffset offset) {
        List<Timestamp> rows =
                jdbcTemplate.query(
                        "SELECT execution_time FROM scheduled_tasks WHERE task_name = ? AND"
                                + " task_instance = ?",
                        (rs, i) -> rs.getTimestamp("execution_time"),
                        TaskReminderSchedulePort.TASK_NAME,
                        TaskReminderSchedulePort.instanceId(taskId, offset));
        return rows.isEmpty() ? null : rows.getFirst().toInstant();
    }
}
