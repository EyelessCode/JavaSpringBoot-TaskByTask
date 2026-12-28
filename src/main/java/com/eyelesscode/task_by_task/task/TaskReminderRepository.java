package com.eyelesscode.task_by_task.task;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface TaskReminderRepository extends JpaRepository<TaskReminder, Long> {

    List<TaskReminder> findByTaskId(Long taskId);

    List<TaskReminder> findByTaskIdIn(Collection<Long> taskIds);

    Optional<TaskReminder> findByTaskIdAndOffset(Long taskId, ReminderOffset offset);

    boolean existsByTaskIdAndOffset(Long taskId, ReminderOffset offset);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("DELETE FROM TaskReminder r WHERE r.task.id = :taskId")
    void deleteByTaskId(@Param("taskId") Long taskId);
}
