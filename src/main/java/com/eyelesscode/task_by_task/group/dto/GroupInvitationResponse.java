package com.eyelesscode.task_by_task.group.dto;

import com.eyelesscode.task_by_task.group.GroupInvitationStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;

/** API representation of an in-app group invitation (RF-10). */
@Schema(description = "Representación de una invitación a un grupo compartido")
public record GroupInvitationResponse(
        @Schema(description = "Identificador único de la invitación", example = "15") Long id,
        @Schema(description = "Identificador del grupo destino", example = "3") Long groupId,
        @Schema(description = "Nombre del grupo destino", example = "Proyecto Alpha")
                String groupName,
        @Schema(description = "Identificador del creador que envió la invitación", example = "1")
                Long inviterId,
        @Schema(description = "Nombre de usuario del creador", example = "juan_p")
                String inviterUsername,
        @Schema(description = "Nombre para mostrar del creador", example = "Juan Pérez")
                String inviterDisplayName,
        @Schema(description = "Identificador del usuario invitado", example = "10") Long inviteeId,
        @Schema(description = "Nombre de usuario del invitado", example = "maria_g")
                String inviteeUsername,
        @Schema(description = "Nombre para mostrar del invitado", example = "María Gómez")
                String inviteeDisplayName,
        @Schema(description = "Estado actual de la invitación", example = "PENDING")
                GroupInvitationStatus status,
        @Schema(description = "Instante UTC de creación") Instant createdAt,
        @Schema(description = "Instante UTC de caducidad (24 horas tras creación)")
                Instant expiresAt,
        @Schema(description = "Instante UTC de respuesta o expiración", nullable = true)
                Instant respondedAt) {}
