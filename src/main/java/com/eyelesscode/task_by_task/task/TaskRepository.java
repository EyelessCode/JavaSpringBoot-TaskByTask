package com.eyelesscode.task_by_task.task;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface TaskRepository extends JpaRepository<Task, Long>, TaskQueryRepository {

    @Query(
            "SELECT t FROM Task t JOIN FETCH t.group g JOIN FETCH g.creator"
                    + " LEFT JOIN FETCH t.assignedUser WHERE t.id = :taskId")
    Optional<Task> findByIdWithGroupAndCreator(@Param("taskId") Long taskId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query(
            "SELECT t FROM Task t JOIN FETCH t.group g JOIN FETCH g.creator"
                    + " LEFT JOIN FETCH t.assignedUser WHERE t.id = :taskId")
    Optional<Task> findByIdForUpdate(@Param("taskId") Long taskId);

    @Query(
            "SELECT t FROM Task t JOIN FETCH t.group g JOIN FETCH g.creator"
                    + " LEFT JOIN FETCH t.assignedUser WHERE t.id = :taskId")
    Optional<Task> findByIdForDueNotification(@Param("taskId") Long taskId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT t FROM Task t WHERE t.group.id = :groupId ORDER BY t.id ASC")
    List<Task> findByGroupIdForUpdateOrderByIdAsc(@Param("groupId") Long groupId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query(
            "SELECT t FROM Task t WHERE t.group.id = :groupId AND t.assignedUser.id = :userId"
                    + " ORDER BY t.id ASC")
    List<Task> findByGroupIdAndAssignedUserIdForUpdateOrderByIdAsc(
            @Param("groupId") Long groupId, @Param("userId") Long userId);

    interface AssignedTaskTitleProjection {
        Long getAssignedUserId();

        String getTitle();
    }

    @Query(
            """
            SELECT t.assignedUser.id AS assignedUserId, t.title AS title
            FROM Task t
            WHERE t.group.id = :groupId AND t.assignedUser IS NOT NULL
            ORDER BY t.id ASC
            """)
    List<AssignedTaskTitleProjection> findAssignedTaskTitlesByGroupIdOrderByIdAsc(
            @Param("groupId") Long groupId);
}
