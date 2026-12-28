package com.eyelesscode.task_by_task.task;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface SubtaskRepository extends JpaRepository<Subtask, Long> {

    List<Subtask> findByTaskIdOrderByCreatedAtAscIdAsc(Long taskId);

    List<Subtask> findByTaskIdInOrderByCreatedAtAscIdAsc(Collection<Long> taskIds);

    @Query(
            """
            SELECT s FROM Subtask s
            JOIN FETCH s.task t
            JOIN FETCH t.group g
            JOIN FETCH g.creator
            WHERE s.id = :subtaskId
            """)
    Optional<Subtask> findByIdWithTaskGroupAndCreator(@Param("subtaskId") Long subtaskId);

    long countByTaskId(Long taskId);

    long countByTaskIdAndCompletedFalse(Long taskId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(
            """
            UPDATE Subtask s SET s.completed = :completed, s.updatedAt = :updatedAt
            WHERE s.task.id = :taskId AND s.completed <> :completed
            """)
    int updateCompletedByTaskId(
            @Param("taskId") Long taskId,
            @Param("completed") boolean completed,
            @Param("updatedAt") Instant updatedAt);
}
