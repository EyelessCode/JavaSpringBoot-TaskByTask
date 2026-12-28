package com.eyelesscode.task_by_task.task.dto;

import com.eyelesscode.task_by_task.task.ReminderOffset;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;

/** API response representation of a pre-due task reminder (RF-20). */
@Schema(description = "Representación de un recordatorio previo asociado a una tarea")
public record ReminderResponse(
        @Schema(description = "Identificador único del recordatorio", example = "201") Long id,
        @Schema(description = "Identificador de la tarea padre", example = "42") Long taskId,
        @Schema(
                        description =
                                "Antelación fija del recordatorio respecto al vencimiento de la"
                                        + " tarea",
                        example = "MINUTES_30")
                ReminderOffset offset,
        @Schema(
                        description =
                                "Instante UTC de disparo calculado según la zona horaria del"
                                        + " usuario")
                Instant triggerAt,
        @Schema(description = "Instante UTC de creación del recordatorio") Instant createdAt) {}
