package com.eyelesscode.task_by_task.task;

import com.eyelesscode.task_by_task.shared.pagination.KeysetCursor;
import java.util.List;

/** Immutable filter specification passed to {@link TaskQueryRepository}. */
public record TaskListFilter(
        Long memberUserId,
        List<Long> groupIds,
        List<Long> tagIds,
        TaskStatusFilter status,
        String searchPattern,
        TaskDateFilter dateFilter,
        boolean resultView,
        KeysetCursor.TaskCursor cursor,
        int limit) {

    public TaskListFilter {
        groupIds = groupIds != null ? List.copyOf(groupIds) : List.of();
        tagIds = tagIds != null ? List.copyOf(tagIds) : List.of();
    }
}
