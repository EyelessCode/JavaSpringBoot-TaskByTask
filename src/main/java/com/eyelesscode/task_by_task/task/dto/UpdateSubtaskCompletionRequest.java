package com.eyelesscode.task_by_task.task.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

/** Request payload for toggling a subtask's completion state (RF-18). */
@JsonIgnoreProperties(ignoreUnknown = true)
@Schema(description = "Solicitud para marcar o desmarcar una subtarea como completada")
public record UpdateSubtaskCompletionRequest(
        @Schema(description = "Nuevo estado de completitud (true = completada, false = pendiente)")
                @NotNull(message = "El estado de completado es obligatorio") Boolean completed) {}
