package com.eyelesscode.task_by_task.task.dto;

import com.eyelesscode.task_by_task.task.ReminderOffset;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import java.util.List;

/** Request payload for replacing the full set of pre-due reminders on a task (RF-20). */
@JsonIgnoreProperties(ignoreUnknown = true)
@Schema(description = "Solicitud para reemplazar la lista completa de recordatorios de una tarea")
public record ReplaceTaskRemindersRequest(
        @Schema(
                        description =
                                "Lista completa de antelaciones (una lista vacía elimina todos los"
                                        + " recordatorios; los duplicados se deduplican)")
                @NotNull(message = "La lista de recordatorios es obligatoria") List<
                                @NotNull(
                                        message =
                                                "La antelación del recordatorio no puede ser nula")
                                ReminderOffset>
                        offsets) {}
