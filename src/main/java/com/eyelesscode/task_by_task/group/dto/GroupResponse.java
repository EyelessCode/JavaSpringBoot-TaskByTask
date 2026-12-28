package com.eyelesscode.task_by_task.group.dto;

import com.eyelesscode.task_by_task.group.GroupRole;
import com.eyelesscode.task_by_task.group.GroupType;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;

@Schema(description = "Representación de un grupo de tareas con tipo, miembros y rol del usuario")
public record GroupResponse(
        @Schema(description = "Identificador único del grupo", example = "1") Long id,
        @Schema(description = "Nombre del grupo", example = "Personal") String name,
        @Schema(description = "Indica si es el grupo predeterminado Personal (no eliminable)")
                boolean isPersonal,
        @Schema(description = "Identificador del usuario creador del grupo", example = "1")
                Long creatorId,
        @Schema(description = "Tipo derivado del grupo según el número de miembros") GroupType type,
        @Schema(description = "Cantidad actual de miembros del grupo (1 a 5)", example = "1")
                int memberCount,
        @Schema(description = "Rol del usuario autenticado dentro del grupo", example = "CREATOR")
                GroupRole currentUserRole,
        @Schema(description = "Instante UTC de creación del grupo") Instant createdAt,
        @Schema(description = "Instante UTC de última actualización del grupo")
                Instant updatedAt) {}
