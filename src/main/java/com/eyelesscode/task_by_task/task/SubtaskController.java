package com.eyelesscode.task_by_task.task;

import com.eyelesscode.task_by_task.shared.config.OpenApiConfig;
import com.eyelesscode.task_by_task.task.dto.CreateSubtaskRequest;
import com.eyelesscode.task_by_task.task.dto.SubtaskResponse;
import com.eyelesscode.task_by_task.task.dto.UpdateSubtaskCompletionRequest;
import com.eyelesscode.task_by_task.task.dto.UpdateSubtaskRequest;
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
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** REST controller exposing single-level subtask management endpoints (RF-18). */
@RestController
@RequestMapping("/api/v1/tasks/{taskId}/subtasks")
@Tag(name = "Subtasks", description = "Gestión de subtareas de un solo nivel por tarea (RF-18)")
public class SubtaskController {

    private final SubtaskService subtaskService;

    public SubtaskController(SubtaskService subtaskService) {
        this.subtaskService = subtaskService;
    }

    @GetMapping
    @SecurityRequirements({@SecurityRequirement(name = OpenApiConfig.SECURITY_SESSION_COOKIE)})
    @Operation(
            summary = "Listar las subtareas de una tarea",
            description = "Retorna todas las subtareas ordenadas por fecha de creación e id.")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "Lista de subtareas de la tarea"),
        @ApiResponse(responseCode = "401", description = "Usuario no autenticado"),
        @ApiResponse(
                responseCode = "403",
                description = "Acceso denegado (la tarea no pertenece al usuario)"),
        @ApiResponse(responseCode = "404", description = "Tarea no encontrada")
    })
    public ResponseEntity<List<SubtaskResponse>> listSubtasks(
            @Parameter(description = "Identificador de la tarea padre", example = "42")
                    @PathVariable
                    Long taskId) {
        return ResponseEntity.ok(subtaskService.listSubtasks(taskId));
    }

    @PostMapping
    @Operation(
            summary = "Agregar una subtarea a una tarea",
            description =
                    "Máximo 25 subtareas por tarea. Si la tarea padre estaba completada, se reabre"
                            + " automáticamente y se reprograman sus avisos futuros.")
    @ApiResponses({
        @ApiResponse(responseCode = "201", description = "Subtarea creada correctamente"),
        @ApiResponse(responseCode = "400", description = "Error de validación o JSON inválido"),
        @ApiResponse(responseCode = "401", description = "Usuario no autenticado"),
        @ApiResponse(
                responseCode = "403",
                description = "Token CSRF ausente o inválido, o acceso denegado"),
        @ApiResponse(responseCode = "404", description = "Tarea no encontrada"),
        @ApiResponse(
                responseCode = "409",
                description = "Conflicto de estado (límite de 25 subtareas alcanzado)"),
        @ApiResponse(responseCode = "415", description = "Tipo de medio no soportado")
    })
    public ResponseEntity<SubtaskResponse> createSubtask(
            @Parameter(description = "Identificador de la tarea padre", example = "42")
                    @PathVariable
                    Long taskId,
            @Valid @RequestBody CreateSubtaskRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(subtaskService.createSubtask(taskId, request));
    }

    @PatchMapping("/{subtaskId}")
    @Operation(
            summary = "Actualizar el título de una subtarea",
            description =
                    "Actualiza únicamente el título de la subtarea sin alterar su estado ni el de"
                            + " la tarea padre.")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "Subtarea actualizada correctamente"),
        @ApiResponse(responseCode = "400", description = "Error de validación o JSON inválido"),
        @ApiResponse(responseCode = "401", description = "Usuario no autenticado"),
        @ApiResponse(
                responseCode = "403",
                description = "Token CSRF ausente o inválido, o acceso denegado"),
        @ApiResponse(responseCode = "404", description = "Tarea o subtarea no encontrada"),
        @ApiResponse(responseCode = "415", description = "Tipo de medio no soportado")
    })
    public ResponseEntity<SubtaskResponse> updateSubtaskTitle(
            @Parameter(description = "Identificador de la tarea padre", example = "42")
                    @PathVariable
                    Long taskId,
            @Parameter(description = "Identificador de la subtarea", example = "101") @PathVariable
                    Long subtaskId,
            @Valid @RequestBody UpdateSubtaskRequest request) {
        return ResponseEntity.ok(subtaskService.updateSubtaskTitle(taskId, subtaskId, request));
    }

    @PatchMapping("/{subtaskId}/completion")
    @Operation(
            summary = "Marcar o desmarcar una subtarea como completada",
            description =
                    "Sincroniza bidireccionalmente el estado de la tarea padre y sus trabajos de"
                            + " notificación pendientes.")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "Estado de completitud actualizado"),
        @ApiResponse(responseCode = "400", description = "Error de validación o JSON inválido"),
        @ApiResponse(responseCode = "401", description = "Usuario no autenticado"),
        @ApiResponse(
                responseCode = "403",
                description = "Token CSRF ausente o inválido, o acceso denegado"),
        @ApiResponse(responseCode = "404", description = "Tarea o subtarea no encontrada"),
        @ApiResponse(responseCode = "415", description = "Tipo de medio no soportado")
    })
    public ResponseEntity<SubtaskResponse> updateSubtaskCompletion(
            @Parameter(description = "Identificador de la tarea padre", example = "42")
                    @PathVariable
                    Long taskId,
            @Parameter(description = "Identificador de la subtarea", example = "101") @PathVariable
                    Long subtaskId,
            @Valid @RequestBody UpdateSubtaskCompletionRequest request) {
        return ResponseEntity.ok(
                subtaskService.updateSubtaskCompletion(taskId, subtaskId, request));
    }

    @DeleteMapping("/{subtaskId}")
    @Operation(
            summary = "Eliminar una subtarea",
            description =
                    "Si tras eliminarla todas las subtareas restantes están completadas, la tarea"
                            + " padre se completa automáticamente. Si era la única subtarea, la"
                            + " tarea padre conserva su estado actual.")
    @ApiResponses({
        @ApiResponse(responseCode = "204", description = "Subtarea eliminada correctamente"),
        @ApiResponse(responseCode = "401", description = "Usuario no autenticado"),
        @ApiResponse(
                responseCode = "403",
                description = "Token CSRF ausente o inválido, o acceso denegado"),
        @ApiResponse(responseCode = "404", description = "Tarea o subtarea no encontrada")
    })
    public ResponseEntity<Void> deleteSubtask(
            @Parameter(description = "Identificador de la tarea padre", example = "42")
                    @PathVariable
                    Long taskId,
            @Parameter(description = "Identificador de la subtarea", example = "101") @PathVariable
                    Long subtaskId) {
        subtaskService.deleteSubtask(taskId, subtaskId);
        return ResponseEntity.noContent().build();
    }
}
