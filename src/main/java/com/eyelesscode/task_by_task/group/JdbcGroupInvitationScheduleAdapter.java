package com.eyelesscode.task_by_task.group;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Objects;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * JDBC adapter writing directly to {@code scheduled_tasks} for {@code db-scheduler} group
 * invitation expiration jobs.
 */
@Component
public class JdbcGroupInvitationScheduleAdapter implements GroupInvitationSchedulePort {

    private static final String UPSERT_SQL =
            """
            INSERT INTO scheduled_tasks (task_name, task_instance, execution_time, picked, version)
            VALUES (?, ?, ?, false, 1)
            ON CONFLICT (task_name, task_instance) DO UPDATE SET
                execution_time = EXCLUDED.execution_time,
                picked = false,
                picked_by = NULL,
                last_failure = NULL,
                consecutive_failures = NULL,
                version = scheduled_tasks.version + 1
            """;

    private static final String DELETE_SQL =
            "DELETE FROM scheduled_tasks WHERE task_name = ? AND task_instance = ?";

    private static final String DELETE_ALL_FOR_GROUP_SQL =
            """
            DELETE FROM scheduled_tasks
            WHERE task_name = ?
              AND task_instance IN (
                  SELECT ? || i.id FROM group_invitations i WHERE i.group_id = ?
              )
            """;

    private static final String DELETE_ALL_FOR_USER_SQL =
            """
            DELETE FROM scheduled_tasks
            WHERE task_name = ?
              AND task_instance IN (
                  SELECT ? || i.id FROM group_invitations i
                  WHERE i.inviter_id = ? OR i.invitee_id = ?
              )
            """;

    private final JdbcTemplate jdbcTemplate;

    public JdbcGroupInvitationScheduleAdapter(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public void scheduleOrReschedule(Long invitationId, Instant executionTime) {
        Objects.requireNonNull(invitationId, "invitationId must not be null");
        Objects.requireNonNull(executionTime, "executionTime must not be null");
        jdbcTemplate.update(
                UPSERT_SQL,
                TASK_NAME,
                GroupInvitationSchedulePort.instanceId(invitationId),
                Timestamp.from(executionTime));
    }

    @Override
    public void cancel(Long invitationId) {
        Objects.requireNonNull(invitationId, "invitationId must not be null");
        jdbcTemplate.update(
                DELETE_SQL, TASK_NAME, GroupInvitationSchedulePort.instanceId(invitationId));
    }

    @Override
    public void cancelAllForGroup(Long groupId) {
        Objects.requireNonNull(groupId, "groupId must not be null");
        jdbcTemplate.update(DELETE_ALL_FOR_GROUP_SQL, TASK_NAME, INSTANCE_PREFIX, groupId);
    }

    @Override
    public void cancelAllForUser(Long userId) {
        Objects.requireNonNull(userId, "userId must not be null");
        jdbcTemplate.update(DELETE_ALL_FOR_USER_SQL, TASK_NAME, INSTANCE_PREFIX, userId, userId);
    }
}
