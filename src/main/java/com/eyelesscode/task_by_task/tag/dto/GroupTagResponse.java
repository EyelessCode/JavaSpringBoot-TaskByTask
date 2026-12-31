package com.eyelesscode.task_by_task.tag.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;

/**
 * Group-level tag response including total associated task count (pending and completed, regardless
 * of assignee or caller role) for {@code RF-23}.
 */
@Schema(description = "Etiqueta de un grupo con el conteo total de tareas asociadas")
public record GroupTagResponse(
        @Schema(description = "Identificador único de la etiqueta", example = "10") Long id,
        @Schema(description = "Identificador del grupo al que pertenece la etiqueta", example = "1")
                Long groupId,
        @Schema(description = "Nombre visible de la etiqueta", example = "urgente") String name,
        @Schema(
                        description =
                                "Cantidad total de tareas (pendientes y completadas) que usan esta"
                                        + " etiqueta en el grupo",
                        example = "4")
                long taskCount,
        @Schema(description = "Instante UTC de creación de la etiqueta") Instant createdAt) {}
