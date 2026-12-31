package com.eyelesscode.task_by_task.task.dto;

import com.eyelesscode.task_by_task.tag.TagNameRules;
import com.eyelesscode.task_by_task.task.ReminderOffset;
import com.eyelesscode.task_by_task.task.SubtaskTitleRules;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import tools.jackson.databind.annotation.JsonDeserialize;

/** Request payload for creating a task inside a group. */
@JsonIgnoreProperties(ignoreUnknown = true)
@Schema(description = "Solicitud para crear una nueva tarea en un grupo")
public record CreateTaskRequest(
        @Schema(
                        description = "Título de la tarea (2 a 100 caracteres)",
                        example = "Entregar reporte mensual")
                @NotBlank(message = "El título de la tarea es obligatorio") @Size(
                        min = 2,
                        max = 100,
                        message = "El título de la tarea debe tener entre 2 y 100 caracteres")
                String title,
        @Schema(
                        description = "Descripción opcional de la tarea (máx. 750 caracteres)",
                        example = "Incluir métricas del último trimestre",
                        nullable = true)
                @Size(
                        max = 750,
                        message = "La descripción de la tarea no puede superar los 750 caracteres")
                String description,
        @Schema(
                        description = "Fecha límite ISO-8601 opcional (yyyy-MM-dd)",
                        format = "date",
                        example = "2026-12-01",
                        nullable = true)
                @JsonDeserialize(using = StrictLocalDateDeserializer.class)
                LocalDate dueDate,
        @Schema(
                        description =
                                "Hora límite ISO-8601 opcional (HH:mm[:ss]; requiere dueDate)",
                        format = "time",
                        example = "14:30:00",
                        nullable = true)
                @JsonDeserialize(using = StrictLocalTimeDeserializer.class)
                LocalTime dueTime,
        @ArraySchema(
                        arraySchema =
                                @Schema(
                                        description =
                                                "Lista opcional de nombres de etiquetas (1 a 30"
                                                        + " caracteres c/u, sin comas ni ';')",
                                        nullable = true),
                        schema = @Schema(example = "urgente"))
                List<
                                @NotBlank(message = TagNameRules.REQUIRED_MESSAGE) @Size(
                                        max = TagNameRules.MAX_LENGTH,
                                        message = TagNameRules.LENGTH_MESSAGE)
                                @Pattern(
                                        regexp = TagNameRules.NO_DELIMITERS_REGEX,
                                        message = TagNameRules.DELIMITERS_MESSAGE)
                                String>
                        tags,
        @ArraySchema(
                        arraySchema =
                                @Schema(
                                        description =
                                                "Lista opcional de títulos de subtareas (máx. 25,"
                                                        + " 1 a 50 caracteres c/u)",
                                        nullable = true),
                        schema = @Schema(example = "Revisar anexos del reporte"))
                @Size(
                        max = SubtaskTitleRules.MAX_SUBTASKS_PER_TASK,
                        message = SubtaskTitleRules.MAX_COUNT_MESSAGE)
                List<
                                @NotBlank(message = SubtaskTitleRules.REQUIRED_MESSAGE) @Size(
                                        max = SubtaskTitleRules.MAX_LENGTH,
                                        message = SubtaskTitleRules.LENGTH_MESSAGE)
                                String>
                        subtasks,
        @Schema(
                        description =
                                "Lista opcional de antelaciones de recordatorio previas"
                                        + " (requiere dueDate y dueTime)",
                        nullable = true)
                List<@NotNull(message = "El recordatorio no puede ser nulo") ReminderOffset>
                        reminders,
        @Schema(
                        description =
                                "Identificador opcional del miembro asignado (solo grupos"
                                        + " compartidos)",
                        example = "10",
                        nullable = true)
                Long assignedUserId) {

    public CreateTaskRequest(
            String title,
            String description,
            LocalDate dueDate,
            LocalTime dueTime,
            List<String> tags,
            List<String> subtasks,
            List<ReminderOffset> reminders) {
        this(title, description, dueDate, dueTime, tags, subtasks, reminders, null);
    }

    public CreateTaskRequest {
        if (title != null) {
            title = title.trim();
        }
        if (description != null) {
            String trimmed = description.trim();
            description = trimmed.isEmpty() ? null : trimmed;
        }
        if (tags != null) {
            tags = tags.stream().map(t -> t != null ? t.trim() : null).toList();
        }
        if (subtasks != null) {
            subtasks = subtasks.stream().map(s -> s != null ? s.trim() : null).toList();
        }
    }
}
