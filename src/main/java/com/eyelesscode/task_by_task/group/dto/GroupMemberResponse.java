package com.eyelesscode.task_by_task.group.dto;

import com.eyelesscode.task_by_task.group.GroupRole;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;

/** Public representation of a group member (omits email per RNF-10). */
@Schema(description = "Representación de un miembro perteneciente a un grupo")
public record GroupMemberResponse(
        @Schema(description = "Identificador único del usuario miembro", example = "10")
                Long userId,
        @Schema(description = "Nombre de usuario único", example = "maria_g") String username,
        @Schema(description = "Nombre para mostrar", example = "María Gómez") String displayName,
        @Schema(description = "Rol actual dentro del grupo", example = "MANAGER") GroupRole role,
        @Schema(description = "Instante UTC en que se unió al grupo") Instant joinedAt) {}
