package com.eyelesscode.task_by_task.group.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Request payload for inviting a registered user to a non-Personal group (RF-10). */
@JsonIgnoreProperties(ignoreUnknown = true)
@Schema(description = "Solicitud para invitar a un usuario registrado por email o username")
public record CreateGroupInvitationRequest(
        @Schema(
                        description =
                                "Correo electrónico o nombre de usuario exacto (sin distinción de"
                                        + " mayúsculas)",
                        example = "maria_g")
                @NotBlank(message = "El identificador del usuario es obligatorio") @Size(
                        max = 255,
                        message =
                                "El identificador del usuario no puede superar los 255 caracteres")
                String identifier) {

    public CreateGroupInvitationRequest {
        if (identifier != null) {
            identifier = identifier.trim();
        }
    }
}
