package com.eyelesscode.task_by_task.task.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import tools.jackson.databind.annotation.JsonDeserialize;

/**
 * Request payload for {@code PATCH /api/v1/tasks/{taskId}/assignee} distinguishing omitted {@code
 * {}} (rejected with {@code 400}) from explicit {@code {"assignedUserId": null}} (unassign).
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonDeserialize(using = UpdateTaskAssigneeRequestDeserializer.class)
public record UpdateTaskAssigneeRequest(PatchField<Long> assignedUserId) {

    public UpdateTaskAssigneeRequest {
        assignedUserId = assignedUserId != null ? assignedUserId : PatchField.omitted();
    }
}
