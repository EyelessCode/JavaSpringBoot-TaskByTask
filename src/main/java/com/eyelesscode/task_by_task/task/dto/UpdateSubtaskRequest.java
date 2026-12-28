package com.eyelesscode.task_by_task.task.dto;

import com.eyelesscode.task_by_task.task.SubtaskTitleRules;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Request payload for updating a subtask's title (RF-18). */
@JsonIgnoreProperties(ignoreUnknown = true)
@Schema(description = "Solicitud para actualizar el título de una subtarea")
public record UpdateSubtaskRequest(
        @Schema(
                        description = "Nuevo título de la subtarea (1 a 50 caracteres)",
                        example = "Validar anexos finales")
                @NotBlank(message = SubtaskTitleRules.REQUIRED_MESSAGE) @Size(
                        min = SubtaskTitleRules.MIN_LENGTH,
                        max = SubtaskTitleRules.MAX_LENGTH,
                        message = SubtaskTitleRules.LENGTH_MESSAGE)
                String title) {

    public UpdateSubtaskRequest {
        if (title != null) {
            title = title.trim();
        }
    }
}
