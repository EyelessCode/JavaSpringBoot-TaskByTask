package com.eyelesscode.task_by_task.group.dto;

import com.eyelesscode.task_by_task.group.GroupRole;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

/** Request payload for updating a group member's role (RF-09). */
@JsonIgnoreProperties(ignoreUnknown = true)
@Schema(description = "Solicitud para cambiar el rol de un miembro (MANAGER o VISITOR)")
public record UpdateMemberRoleRequest(
        @Schema(description = "Nuevo rol asignado al miembro", example = "MANAGER")
                @NotNull(message = "El rol es obligatorio") GroupRole role) {}
