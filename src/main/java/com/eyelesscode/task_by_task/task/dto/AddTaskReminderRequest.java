package com.eyelesscode.task_by_task.task.dto;

import com.eyelesscode.task_by_task.task.ReminderOffset;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

/** Request payload for adding a single pre-due reminder to a task (RF-20). */
@JsonIgnoreProperties(ignoreUnknown = true)
@Schema(description = "Solicitud para agregar un recordatorio previo a una tarea")
public record AddTaskReminderRequest(
        @Schema(
                        description = "Antelación fija del recordatorio respecto al vencimiento",
                        example = "MINUTES_30")
                @NotNull(message = "La antelación del recordatorio es obligatoria") ReminderOffset offset) {}
