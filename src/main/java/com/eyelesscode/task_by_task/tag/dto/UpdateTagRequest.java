package com.eyelesscode.task_by_task.tag.dto;

import com.eyelesscode.task_by_task.tag.TagNameRules;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** Request payload for renaming an existing group tag ({@code RF-23}). */
@JsonIgnoreProperties(ignoreUnknown = true)
@Schema(description = "Solicitud para renombrar una etiqueta del grupo")
public record UpdateTagRequest(
        @Schema(
                        description =
                                "Nuevo nombre de la etiqueta (1 a 30 caracteres, sin comas ni ';')",
                        example = "Urgente")
                @NotBlank(message = TagNameRules.REQUIRED_MESSAGE) @Size(
                        min = TagNameRules.MIN_LENGTH,
                        max = TagNameRules.MAX_LENGTH,
                        message = TagNameRules.LENGTH_MESSAGE)
                @Pattern(
                        regexp = TagNameRules.NO_DELIMITERS_REGEX,
                        message = TagNameRules.DELIMITERS_MESSAGE)
                String name) {

    public UpdateTagRequest {
        if (name != null) {
            name = name.trim();
        }
    }
}
