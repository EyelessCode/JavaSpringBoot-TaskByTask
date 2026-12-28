package com.eyelesscode.task_by_task.task.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;

/** API response representation of a single-level subtask (RF-18). */
@Schema(description = "Representación de una subtarea perteneciente a una tarea")
public record SubtaskResponse(
        @Schema(description = "Identificador único de la subtarea", example = "101") Long id,
        @Schema(description = "Identificador de la tarea padre", example = "42") Long taskId,
        @Schema(description = "Título de la subtarea", example = "Revisar cifras del trimestre")
                String title,
        @Schema(description = "Indica si la subtarea está completada") boolean completed,
        @Schema(description = "Instante UTC de creación de la subtarea") Instant createdAt,
        @Schema(description = "Instante UTC de última actualización de la subtarea")
                Instant updatedAt) {}
