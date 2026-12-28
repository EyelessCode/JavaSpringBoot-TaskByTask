package com.eyelesscode.task_by_task.task.dto;

import com.eyelesscode.task_by_task.task.SubtaskTitleRules;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Request payload for creating a subtask under a task (RF-18). */
@JsonIgnoreProperties(ignoreUnknown = true)
@Schema(description = "Solicitud para crear una nueva subtarea en una tarea")
public record CreateSubtaskRequest(
        @Schema(
                        description = "Título de la subtarea (1 a 50 caracteres)",
                        example = "Revisar anexos del reporte")
                @NotBlank(message = SubtaskTitleRules.REQUIRED_MESSAGE) @Size(
                        min = SubtaskTitleRules.MIN_LENGTH,
                        max = SubtaskTitleRules.MAX_LENGTH,
                        message = SubtaskTitleRules.LENGTH_MESSAGE)
                String title) {

    public CreateSubtaskRequest {
        if (title != null) {
            title = title.trim();
        }
    }
}
