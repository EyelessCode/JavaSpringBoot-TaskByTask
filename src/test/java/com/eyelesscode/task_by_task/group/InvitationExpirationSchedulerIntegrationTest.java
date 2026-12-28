package com.eyelesscode.task_by_task.group;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.eyelesscode.task_by_task.notification.NotificationEventType;
import com.eyelesscode.task_by_task.notification.NotificationRepository;
import com.eyelesscode.task_by_task.shared.AbstractIntegrationTest;
import com.eyelesscode.task_by_task.user.User;
import com.eyelesscode.task_by_task.user.UserRepository;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;

@TestPropertySource(
        properties = {"db-scheduler.enabled=true", "db-scheduler.polling-interval=200ms"})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class InvitationExpirationSchedulerIntegrationTest extends AbstractIntegrationTest {

    @Autowired private GroupInvitationSchedulePort schedulePort;
    @Autowired private GroupInvitationRepository invitationRepository;
    @Autowired private GroupRepository groupRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private NotificationRepository notificationRepository;
    @Autowired private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void setUp() {
        jdbcTemplate.update(
                "DELETE FROM scheduled_tasks WHERE task_name = ?",
                GroupInvitationSchedulePort.TASK_NAME);
        userRepository.deleteAll();
    }

    @Test
    @DisplayName(
            "db-scheduler ejecuta group-invitation-expiration, marca EXPIRED, emite una sola"
                    + " INVITATION_EXPIRED y elimina el job")
    void schedulerExpiresOverdueInvitationAndNotifiesCreatorOnce() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        User creator =
                userRepository.save(
                        new User(
                                "expc@example.com",
                                "expcreator",
                                "Creator",
                                "hash",
                                "UTC",
                                "24H",
                                now,
                                now));
        User invitee =
                userRepository.save(
                        new User(
                                "expi@example.com",
                                "expinvitee",
                                "Invitee",
                                "hash",
                                "UTC",
                                "24H",
                                now,
                                now));
        Group group = groupRepository.save(new Group(creator, "Equipo", false, now, now));
        GroupInvitation invitation =
                invitationRepository.save(
                        new GroupInvitation(
                                group,
                                creator,
                                invitee,
                                GroupInvitationStatus.PENDING,
                                now.minusSeconds(10),
                                now.minusSeconds(1),
                                null));

        schedulePort.scheduleOrReschedule(invitation.getId(), now.minusSeconds(1));

        await().atMost(Duration.ofSeconds(10))
                .pollInterval(Duration.ofMillis(150))
                .untilAsserted(
                        () -> {
                            GroupInvitation reloaded =
                                    invitationRepository.findById(invitation.getId()).orElseThrow();
                            assertThat(reloaded.getStatus())
                                    .isEqualTo(GroupInvitationStatus.EXPIRED);
                            assertThat(reloaded.getRespondedAt()).isNotNull();
                            assertThat(
                                            notificationRepository.findFirstPage(
                                                    creator.getId(), false, PageRequest.of(0, 10)))
                                    .hasSize(1)
                                    .first()
                                    .satisfies(
                                            n ->
                                                    assertThat(n.getEventType())
                                                            .isEqualTo(
                                                                    NotificationEventType
                                                                            .INVITATION_EXPIRED));
                            assertThat(findScheduledExecutionTime(invitation.getId())).isNull();
                        });
    }

    private Instant findScheduledExecutionTime(Long invitationId) {
        List<Timestamp> rows =
                jdbcTemplate.query(
                        "SELECT execution_time FROM scheduled_tasks WHERE task_name = ? AND"
                                + " task_instance = ?",
                        (rs, i) -> rs.getTimestamp("execution_time"),
                        GroupInvitationSchedulePort.TASK_NAME,
                        GroupInvitationSchedulePort.instanceId(invitationId));
        return rows.isEmpty() ? null : rows.getFirst().toInstant();
    }
}
