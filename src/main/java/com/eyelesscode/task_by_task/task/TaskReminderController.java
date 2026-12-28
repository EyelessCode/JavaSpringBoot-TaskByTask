package com.eyelesscode.task_by_task.task;

import com.eyelesscode.task_by_task.shared.config.OpenApiConfig;
import com.eyelesscode.task_by_task.task.dto.AddTaskReminderRequest;
import com.eyelesscode.task_by_task.task.dto.ReminderResponse;
import com.eyelesscode.task_by_task.task.dto.ReplaceTaskRemindersRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** REST controller exposing pre-due task reminder management endpoints (RF-20). */
@RestController
@RequestMapping("/api/v1/tasks/{taskId}/reminders")
@Tag(name = "Reminders", description = "Gestión de recordatorios previos fijos por tarea (RF-20)")
public class TaskReminderController {

    private final TaskReminderService taskReminderService;

    public TaskReminderController(TaskReminderService taskReminderService) {
        this.taskReminderService = taskReminderService;
    }

    @GetMapping
    @SecurityRequirements({@SecurityRequirement(name = OpenApiConfig.SECURITY_SESSION_COOKIE)})
    @Operation(
            summary = "Listar los recordatorios previos de una tarea",
            description =
                    "Retorna los recordatorios ordenados de menor a mayor antelación con su"
                            + " instante UTC calculado.")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "Lista de recordatorios de la tarea"),
        @ApiResponse(responseCode = "401", description = "Usuario no autenticado"),
        @ApiResponse(
                responseCode = "403",
                description = "Acceso denegado (la tarea no pertenece al usuario)"),
        @ApiResponse(responseCode = "404", description = "Tarea no encontrada")
    })
    public ResponseEntity<List<ReminderResponse>> listReminders(
            @Parameter(description = "Identificador de la tarea", example = "42") @PathVariable
                    Long taskId) {
        return ResponseEntity.ok(taskReminderService.listReminders(taskId));
    }

    @PostMapping
    @Operation(
            summary = "Agregar un recordatorio previo a una tarea",
            description =
                    "Operación idempotente: responde 201 Created cuando se crea y 200 OK si la"
                            + " antelación ya estaba configurada.")
    @ApiResponses({
        @ApiResponse(responseCode = "201", description = "Recordatorio creado correctamente"),
        @ApiResponse(
                responseCode = "200",
                description = "El recordatorio ya estaba configurado (idempotente)"),
        @ApiResponse(
                responseCode = "400",
                description = "Error de validación, tarea sin fecha/hora o disparo ya pasado"),
        @ApiResponse(responseCode = "401", description = "Usuario no autenticado"),
        @ApiResponse(
                responseCode = "403",
                description = "Token CSRF ausente o inválido, o acceso denegado"),
        @ApiResponse(responseCode = "404", description = "Tarea no encontrada"),
        @ApiResponse(responseCode = "415", description = "Tipo de medio no soportado")
    })
    public ResponseEntity<ReminderResponse> addReminder(
            @Parameter(description = "Identificador de la tarea", example = "42") @PathVariable
                    Long taskId,
            @Valid @RequestBody AddTaskReminderRequest request) {
        TaskReminderService.AddReminderResult result =
                taskReminderService.addReminder(taskId, request);
        HttpStatus status = result.created() ? HttpStatus.CREATED : HttpStatus.OK;
        return ResponseEntity.status(status).body(result.response());
    }

    @PutMapping
    @Operation(
            summary = "Reemplazar la lista completa de recordatorios de una tarea",
            description =
                    "Deduplica antelaciones repetidas, preserva recordatorios ya existentes (aunque"
                            + " su disparo ya haya pasado) y elimina todos si se envía `[]`.")
    @ApiResponses({
        @ApiResponse(
                responseCode = "200",
                description = "Recordatorios actualizados correctamente"),
        @ApiResponse(
                responseCode = "400",
                description =
                        "Error de validación, tarea sin fecha/hora o nuevo recordatorio en el"
                                + " pasado"),
        @ApiResponse(responseCode = "401", description = "Usuario no autenticado"),
        @ApiResponse(
                responseCode = "403",
                description = "Token CSRF ausente o inválido, o acceso denegado"),
        @ApiResponse(responseCode = "404", description = "Tarea no encontrada"),
        @ApiResponse(responseCode = "415", description = "Tipo de medio no soportado")
    })
    public ResponseEntity<List<ReminderResponse>> replaceReminders(
            @Parameter(description = "Identificador de la tarea", example = "42") @PathVariable
                    Long taskId,
            @Valid @RequestBody ReplaceTaskRemindersRequest request) {
        return ResponseEntity.ok(taskReminderService.replaceReminders(taskId, request));
    }

    @DeleteMapping("/{offset}")
    @Operation(
            summary = "Eliminar un recordatorio previo de una tarea",
            description =
                    "Cancela el trabajo programado asociado y elimina la configuración de"
                            + " antelación indicada.")
    @ApiResponses({
        @ApiResponse(responseCode = "204", description = "Recordatorio eliminado correctamente"),
        @ApiResponse(responseCode = "400", description = "Antelación inválida"),
        @ApiResponse(responseCode = "401", description = "Usuario no autenticado"),
        @ApiResponse(
                responseCode = "403",
                description = "Token CSRF ausente o inválido, o acceso denegado"),
        @ApiResponse(responseCode = "404", description = "Tarea o recordatorio no encontrado")
    })
    public ResponseEntity<Void> deleteReminder(
            @Parameter(description = "Identificador de la tarea", example = "42") @PathVariable
                    Long taskId,
            @Parameter(description = "Antelación fija del recordatorio", example = "MINUTES_30")
                    @PathVariable
                    ReminderOffset offset) {
        taskReminderService.deleteReminder(taskId, offset);
        return ResponseEntity.noContent().build();
    }
}
