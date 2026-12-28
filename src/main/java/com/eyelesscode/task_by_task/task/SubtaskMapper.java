package com.eyelesscode.task_by_task.task;

import com.eyelesscode.task_by_task.task.dto.SubtaskResponse;
import java.util.Objects;

/** Explicit manual mapper from {@link Subtask} to {@link SubtaskResponse}. */
public final class SubtaskMapper {

    private SubtaskMapper() {}

    public static SubtaskResponse toResponse(Subtask subtask) {
        Objects.requireNonNull(subtask, "subtask must not be null");
        return new SubtaskResponse(
                subtask.getId(),
                subtask.getTask().getId(),
                subtask.getTitle(),
                subtask.isCompleted(),
                subtask.getCreatedAt(),
                subtask.getUpdatedAt());
    }
}
