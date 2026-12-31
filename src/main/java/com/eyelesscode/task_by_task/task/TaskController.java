package com.eyelesscode.task_by_task.task;

import com.eyelesscode.task_by_task.shared.config.OpenApiConfig;
import com.eyelesscode.task_by_task.shared.pagination.KeysetPage;
import com.eyelesscode.task_by_task.task.dto.CreateTaskRequest;
import com.eyelesscode.task_by_task.task.dto.TaskResponse;
import com.eyelesscode.task_by_task.task.dto.TaskTargetGroupRequest;
import com.eyelesscode.task_by_task.task.dto.UpdateTaskAssigneeRequest;
import com.eyelesscode.task_by_task.task.dto.UpdateTaskCompletionRequest;
import com.eyelesscode.task_by_task.task.dto.UpdateTaskRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.time.LocalDate;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** REST controller exposing task creation, update, lifecycle, and query endpoints. */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Tasks", description = "Gestión de tareas del usuario, filtros y paginación Keyset")
public class TaskController {

    private final TaskService taskService;
    private final TaskAssigneeService taskAssigneeService;

    public TaskController(TaskService taskService, TaskAssigneeService taskAssigneeService) {
        this.taskService = taskService;
        this.taskAssigneeService = taskAssigneeService;
    }

    @PostMapping("/groups/{groupId}/tasks")
    @Operation(
            summary = "Crear una tarea en un grupo",
            description =
                    "Permite crear una tarea sin fecha, solo con fecha (aviso 09:00 AM / vencida al"
                            + " fin del día 23:59:59.999 hora local) o con fecha y hora. Fechas"
                            + " pasadas son válidas (nace vencida).")
    @ApiResponses({
        @ApiResponse(responseCode = "201", description = "Tarea creada correctamente"),
        @ApiResponse(
                responseCode = "400",
                description = "Error de validación o fecha/hora inválida"),
        @ApiResponse(responseCode = "401", description = "Usuario no autenticado"),
        @ApiResponse(responseCode = "403", description = "Token CSRF ausente o inválido"),
        @ApiResponse(responseCode = "404", description = "Grupo no encontrado"),
        @ApiResponse(responseCode = "415", description = "Tipo de medio no soportado")
    })
    public ResponseEntity<TaskResponse> createTask(
            @Parameter(description = "Identificador del grupo destino", example = "1") @PathVariable
                    Long groupId,
            @Valid @RequestBody CreateTaskRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(taskService.createTask(groupId, request));
    }

    @GetMapping("/tasks/{taskId}")
    @SecurityRequirements({@SecurityRequirement(name = OpenApiConfig.SECURITY_SESSION_COOKIE)})
    @Operation(summary = "Consultar el detalle de una tarea")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "Detalle de la tarea"),
        @ApiResponse(responseCode = "401", description = "Usuario no autenticado"),
        @ApiResponse(
                responseCode = "403",
                description = "Acceso denegado (la tarea no pertenece al usuario)"),
        @ApiResponse(responseCode = "404", description = "Tarea no encontrada")
    })
    public ResponseEntity<TaskResponse> getTask(
            @Parameter(description = "Identificador de la tarea", example = "42") @PathVariable
                    Long taskId) {
        return ResponseEntity.ok(taskService.getTask(taskId));
    }

    @PatchMapping("/tasks/{taskId}")
    @Operation(
            summary = "Actualizar parcialmente una tarea",
            description =
                    "Actualiza únicamente los campos enviados en el JSON. `description`, `dueDate`,"
                            + " `dueTime` y `tags` aceptan `null` para limpiarse; `title` no puede"
                            + " ser nulo. Reprograma o cancela el aviso de vencimiento si cambia"
                            + " la fecha.")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "Tarea actualizada correctamente"),
        @ApiResponse(responseCode = "400", description = "Error de validación o JSON inválido"),
        @ApiResponse(responseCode = "401", description = "Usuario no autenticado"),
        @ApiResponse(responseCode = "403", description = "Token CSRF ausente o inválido"),
        @ApiResponse(responseCode = "404", description = "Tarea no encontrada"),
        @ApiResponse(responseCode = "415", description = "Tipo de medio no soportado")
    })
    public ResponseEntity<TaskResponse> updateTask(
            @Parameter(description = "Identificador de la tarea", example = "42") @PathVariable
                    Long taskId,
            @RequestBody UpdateTaskRequest request) {
        return ResponseEntity.ok(taskService.updateTask(taskId, request));
    }

    @PatchMapping("/tasks/{taskId}/assignee")
    @Operation(
            summary = "Asignar, reasignar o desasignar una tarea en un grupo compartido",
            description =
                    "Solo CREATOR o MANAGER en grupos compartidos. Omitir `assignedUserId` (`{}`)"
                            + " responde 400; enviar `{\"assignedUserId\": null}` desasigna la"
                            + " tarea y cancela sus avisos.")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "Asignación actualizada correctamente"),
        @ApiResponse(
                responseCode = "400",
                description = "Campo faltante, JSON inválido o usuario no miembro del grupo"),
        @ApiResponse(responseCode = "401", description = "Usuario no autenticado"),
        @ApiResponse(
                responseCode = "403",
                description = "Token CSRF inválido o rol insuficiente (solo CREATOR/MANAGER)"),
        @ApiResponse(responseCode = "404", description = "Tarea no encontrada"),
        @ApiResponse(
                responseCode = "409",
                description = "No se pueden asignar tareas en un grupo individual"),
        @ApiResponse(responseCode = "415", description = "Tipo de medio no soportado")
    })
    public ResponseEntity<TaskResponse> updateTaskAssignee(
            @Parameter(description = "Identificador de la tarea", example = "42") @PathVariable
                    Long taskId,
            @RequestBody UpdateTaskAssigneeRequest request) {
        return ResponseEntity.ok(taskAssigneeService.updateAssignee(taskId, request));
    }

    @PatchMapping("/tasks/{taskId}/completion")
    @Operation(
            summary = "Marcar o desmarcar una tarea como completada",
            description =
                    "Al completar cancela recordatorios pendientes; al reabrir reprograma el aviso"
                            + " si la fecha límite aún está en el futuro.")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "Estado de completitud actualizado"),
        @ApiResponse(responseCode = "400", description = "Error de validación"),
        @ApiResponse(responseCode = "401", description = "Usuario no autenticado"),
        @ApiResponse(responseCode = "403", description = "Token CSRF ausente o inválido"),
        @ApiResponse(responseCode = "404", description = "Tarea no encontrada"),
        @ApiResponse(responseCode = "415", description = "Tipo de medio no soportado")
    })
    public ResponseEntity<TaskResponse> updateCompletion(
            @Parameter(description = "Identificador de la tarea", example = "42") @PathVariable
                    Long taskId,
            @Valid @RequestBody UpdateTaskCompletionRequest request) {
        return ResponseEntity.ok(taskService.updateCompletion(taskId, request));
    }

    @DeleteMapping("/tasks/{taskId}")
    @Operation(summary = "Eliminar permanentemente una tarea y su recordatorio programado")
    @ApiResponses({
        @ApiResponse(responseCode = "204", description = "Tarea eliminada correctamente"),
        @ApiResponse(responseCode = "401", description = "Usuario no autenticado"),
        @ApiResponse(responseCode = "403", description = "Token CSRF ausente o inválido"),
        @ApiResponse(responseCode = "404", description = "Tarea no encontrada")
    })
    public ResponseEntity<Void> deleteTask(
            @Parameter(description = "Identificador de la tarea", example = "42") @PathVariable
                    Long taskId) {
        taskService.deleteTask(taskId);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/tasks/{taskId}/tags/{tagId}")
    @Operation(
            summary = "Desasociar una etiqueta de una tarea sin eliminarla del grupo",
            description = "Quita el vínculo entre la tarea y la etiqueta conservando esta última.")
    @ApiResponses({
        @ApiResponse(responseCode = "204", description = "Etiqueta desasociada de la tarea"),
        @ApiResponse(responseCode = "401", description = "Usuario no autenticado"),
        @ApiResponse(responseCode = "403", description = "Token CSRF ausente o inválido"),
        @ApiResponse(responseCode = "404", description = "Tarea o etiqueta no encontrada")
    })
    public ResponseEntity<Void> detachTagFromTask(
            @Parameter(description = "Identificador de la tarea", example = "42") @PathVariable
                    Long taskId,
            @Parameter(description = "Identificador de la etiqueta", example = "10") @PathVariable
                    Long tagId) {
        taskService.detachTagFromTask(taskId, tagId);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/tasks/{taskId}/move")
    @Operation(
            summary = "Mover una tarea a otro grupo del usuario",
            description =
                    "Traslada la tarea al grupo destino y resuelve/crea sus etiquetas equivalentes"
                            + " en el grupo destino.")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "Tarea movida correctamente"),
        @ApiResponse(responseCode = "400", description = "Error de validación"),
        @ApiResponse(responseCode = "401", description = "Usuario no autenticado"),
        @ApiResponse(responseCode = "403", description = "Token CSRF ausente o inválido"),
        @ApiResponse(responseCode = "404", description = "Tarea o grupo destino no encontrado"),
        @ApiResponse(responseCode = "415", description = "Tipo de medio no soportado")
    })
    public ResponseEntity<TaskResponse> moveTask(
            @Parameter(description = "Identificador de la tarea", example = "42") @PathVariable
                    Long taskId,
            @Valid @RequestBody TaskTargetGroupRequest request) {
        return ResponseEntity.ok(taskService.moveTask(taskId, request));
    }

    @PostMapping("/tasks/{taskId}/copy")
    @Operation(
            summary = "Copiar una tarea a un grupo del usuario",
            description =
                    "Duplica la tarea (incluido en el mismo grupo) como pendiente y replica sus"
                            + " etiquetas en el grupo destino.")
    @ApiResponses({
        @ApiResponse(responseCode = "201", description = "Tarea copiada correctamente"),
        @ApiResponse(responseCode = "400", description = "Error de validación"),
        @ApiResponse(responseCode = "401", description = "Usuario no autenticado"),
        @ApiResponse(responseCode = "403", description = "Token CSRF ausente o inválido"),
        @ApiResponse(responseCode = "404", description = "Tarea o grupo destino no encontrado"),
        @ApiResponse(responseCode = "415", description = "Tipo de medio no soportado")
    })
    public ResponseEntity<TaskResponse> copyTask(
            @Parameter(description = "Identificador de la tarea", example = "42") @PathVariable
                    Long taskId,
            @Valid @RequestBody TaskTargetGroupRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(taskService.copyTask(taskId, request));
    }

    @GetMapping("/tasks")
    @SecurityRequirements({@SecurityRequirement(name = OpenApiConfig.SECURITY_SESSION_COOKIE)})
    @Operation(
            summary = "Listar tareas del usuario con paginación Keyset y filtros combinados",
            description =
                    "Orden fijo: `completed ASC` (en `ALL`), `dueDate ASC NULLS LAST`, `dueTime"
                            + " ASC NULLS LAST`, `createdAt ASC`, `id ASC`. Permite filtrar por"
                            + " múltiples `groupIds`, estado (`PENDING`, `COMPLETED`, `ALL`),"
                            + " búsqueda parcial insensible a mayúsculas sobre el título, rangos"
                            + " de fecha (`dateField`, `dateFrom`, `dateTo`) y etiquetas (`tagIds`"
                            + " con semántica OR, solo cuando se selecciona exactamente 1 grupo)."
                            + " Sin `groupIds` y con búsqueda o filtro de fecha activo aplica"
                            + " Vista de resultados (grupos individuales completos + solo tareas"
                            + " asignadas al usuario en grupos compartidos).")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "Listado paginado de tareas"),
        @ApiResponse(responseCode = "400", description = "Cursor, límite o filtro inválido"),
        @ApiResponse(responseCode = "401", description = "Usuario no autenticado"),
        @ApiResponse(
                responseCode = "403",
                description = "Acceso denegado a alguno de los grupos o etiquetas"),
        @ApiResponse(responseCode = "404", description = "Grupo o etiqueta no encontrada")
    })
    public ResponseEntity<KeysetPage<TaskResponse>> listTasks(
            @Parameter(description = "Lista opcional de IDs de grupos a incluir")
                    @RequestParam(required = false)
                    List<Long> groupIds,
            @Parameter(
                            description =
                                    "Lista opcional de IDs de etiquetas (OR; requiere exactamente 1"
                                            + " grupo)")
                    @RequestParam(required = false)
                    List<Long> tagIds,
            @Parameter(
                            description = "Filtro de estado de tareas (PENDING, COMPLETED, ALL)",
                            example = "PENDING")
                    @RequestParam(defaultValue = "PENDING")
                    TaskStatusFilter status,
            @Parameter(
                            description =
                                    "Búsqueda parcial insensible a mayúsculas sobre el título de la"
                                            + " tarea")
                    @RequestParam(required = false)
                    String search,
            @Parameter(description = "Campo de fecha para filtrar (CREATED o DUE)")
                    @RequestParam(required = false)
                    TaskDateField dateField,
            @Parameter(description = "Fecha inicial ISO-8601 inclusive (yyyy-MM-dd)")
                    @RequestParam(required = false)
                    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
                    LocalDate dateFrom,
            @Parameter(description = "Fecha final ISO-8601 inclusive (yyyy-MM-dd)")
                    @RequestParam(required = false)
                    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
                    LocalDate dateTo,
            @Parameter(description = "Cursor opaco Base64URL de la página anterior")
                    @RequestParam(required = false)
                    String cursor,
            @Parameter(description = "Cantidad máxima de elementos por página (1 a 50)")
                    @RequestParam(defaultValue = "20")
                    int limit) {
        return ResponseEntity.ok(
                taskService.listTasks(
                        groupIds, tagIds, status, search, dateField, dateFrom, dateTo, cursor,
                        limit));
    }

    @GetMapping("/groups/{groupId}/tasks")
    @SecurityRequirements({@SecurityRequirement(name = OpenApiConfig.SECURITY_SESSION_COOKIE)})
    @Operation(
            summary = "Listar tareas de un grupo específico con paginación Keyset y filtros",
            description =
                    "Permite combinar estado, búsqueda parcial por título, rango de fechas"
                            + " (`dateField`, `dateFrom`, `dateTo`) y etiquetas del grupo"
                            + " (`tagIds` con semántica OR).")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "Listado paginado de tareas del grupo"),
        @ApiResponse(responseCode = "400", description = "Cursor, límite o filtro inválido"),
        @ApiResponse(responseCode = "401", description = "Usuario no autenticado"),
        @ApiResponse(
                responseCode = "403",
                description = "Acceso denegado (el grupo no pertenece al usuario)"),
        @ApiResponse(responseCode = "404", description = "Grupo o etiqueta no encontrada")
    })
    public ResponseEntity<KeysetPage<TaskResponse>> listGroupTasks(
            @Parameter(description = "Identificador del grupo", example = "1") @PathVariable
                    Long groupId,
            @Parameter(description = "Lista opcional de IDs de etiquetas del grupo (OR)")
                    @RequestParam(required = false)
                    List<Long> tagIds,
            @Parameter(
                            description = "Filtro de estado de tareas (PENDING, COMPLETED, ALL)",
                            example = "PENDING")
                    @RequestParam(defaultValue = "PENDING")
                    TaskStatusFilter status,
            @Parameter(
                            description =
                                    "Búsqueda parcial insensible a mayúsculas sobre el título de la"
                                            + " tarea")
                    @RequestParam(required = false)
                    String search,
            @Parameter(description = "Campo de fecha para filtrar (CREATED o DUE)")
                    @RequestParam(required = false)
                    TaskDateField dateField,
            @Parameter(description = "Fecha inicial ISO-8601 inclusive (yyyy-MM-dd)")
                    @RequestParam(required = false)
                    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
                    LocalDate dateFrom,
            @Parameter(description = "Fecha final ISO-8601 inclusive (yyyy-MM-dd)")
                    @RequestParam(required = false)
                    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
                    LocalDate dateTo,
            @Parameter(description = "Cursor opaco Base64URL de la página anterior")
                    @RequestParam(required = false)
                    String cursor,
            @Parameter(description = "Cantidad máxima de elementos por página (1 a 50)")
                    @RequestParam(defaultValue = "20")
                    int limit) {
        return ResponseEntity.ok(
                taskService.listGroupTasks(
                        groupId, tagIds, status, search, dateField, dateFrom, dateTo, cursor,
                        limit));
    }
}
