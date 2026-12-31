package com.eyelesscode.task_by_task.task;

import java.util.List;

/** Custom Keyset pagination query repository for tasks. */
public interface TaskQueryRepository {

    List<Task> findTasksByKeyset(TaskListFilter filter);
}
