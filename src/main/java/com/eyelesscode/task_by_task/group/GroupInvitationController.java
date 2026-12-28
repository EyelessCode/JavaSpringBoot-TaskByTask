package com.eyelesscode.task_by_task.group;

import com.eyelesscode.task_by_task.group.dto.CreateGroupInvitationRequest;
import com.eyelesscode.task_by_task.group.dto.GroupInvitationResponse;
import com.eyelesscode.task_by_task.shared.config.OpenApiConfig;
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
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** REST controller exposing in-app group invitation endpoints (RF-10). */
@RestController
@RequestMapping("/api/v1")
@Tag(
        name = "Group Invitations",
        description = "Invitaciones dentro de la plataforma con caducidad de 24 horas (RF-10)")
public class GroupInvitationController {

    private final GroupInvitationService groupInvitationService;

    public GroupInvitationController(GroupInvitationService groupInvitationService) {
        this.groupInvitationService = groupInvitationService;
    }

    @PostMapping("/groups/{groupId}/invitations")
    @Operation(
            summary = "Invitar a un usuario registrado a un grupo (solo CREATOR)",
            description =
                    "Busca por email o username exacto (sin distinción de mayúsculas). Las"
                            + " invitaciones expiran en 24 horas y no reservan cupo.")
    @ApiResponses({
        @ApiResponse(responseCode = "201", description = "Invitación creada y notificada"),
        @ApiResponse(
                responseCode = "400",
                description = "Error de validación o autoinvitación prohibida"),
        @ApiResponse(responseCode = "401", description = "Usuario no autenticado"),
        @ApiResponse(
                responseCode = "403",
                description = "Token CSRF inválido o solo el creador puede invitar"),
        @ApiResponse(responseCode = "404", description = "Grupo o usuario destino no encontrado"),
        @ApiResponse(
                responseCode = "409",
                description = "Grupo Personal, lleno, ya miembro o invitación pendiente duplicada"),
        @ApiResponse(responseCode = "415", description = "Tipo de medio no soportado")
    })
    public ResponseEntity<GroupInvitationResponse> createInvitation(
            @Parameter(description = "Identificador del grupo", example = "3") @PathVariable
                    Long groupId,
            @Valid @RequestBody CreateGroupInvitationRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(groupInvitationService.createInvitation(groupId, request));
    }

    @GetMapping("/groups/{groupId}/invitations")
    @SecurityRequirements({@SecurityRequirement(name = OpenApiConfig.SECURITY_SESSION_COOKIE)})
    @Operation(
            summary = "Listar invitaciones pendientes de un grupo (solo CREATOR)",
            description = "Expira perezosamente cualquier invitación vencida antes de responder.")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "Invitaciones pendientes del grupo"),
        @ApiResponse(responseCode = "401", description = "Usuario no autenticado"),
        @ApiResponse(
                responseCode = "403",
                description = "Solo el creador puede consultar invitaciones del grupo"),
        @ApiResponse(responseCode = "404", description = "Grupo no encontrado")
    })
    public ResponseEntity<List<GroupInvitationResponse>> listGroupInvitations(
            @Parameter(description = "Identificador del grupo", example = "3") @PathVariable
                    Long groupId) {
        return ResponseEntity.ok(groupInvitationService.listGroupPendingInvitations(groupId));
    }

    @GetMapping("/invitations")
    @SecurityRequirements({@SecurityRequirement(name = OpenApiConfig.SECURITY_SESSION_COOKIE)})
    @Operation(
            summary = "Listar mis invitaciones pendientes recibidas",
            description = "Expira perezosamente cualquier invitación vencida antes de responder.")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "Invitaciones pendientes recibidas"),
        @ApiResponse(responseCode = "401", description = "Usuario no autenticado")
    })
    public ResponseEntity<List<GroupInvitationResponse>> listIncomingInvitations() {
        return ResponseEntity.ok(groupInvitationService.listIncomingPendingInvitations());
    }

    @PostMapping("/invitations/{invitationId}/accept")
    @Operation(
            summary = "Aceptar una invitación pendiente",
            description =
                    "Une al usuario con rol VISITOR, convierte el grupo de individual a compartido"
                            + " en la primera aceptación y verifica el tope de 5 miembros.")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "Invitación aceptada"),
        @ApiResponse(responseCode = "401", description = "Usuario no autenticado"),
        @ApiResponse(
                responseCode = "403",
                description = "Token CSRF inválido o la invitación no pertenece al usuario"),
        @ApiResponse(responseCode = "404", description = "Invitación no encontrada"),
        @ApiResponse(
                responseCode = "409",
                description = "Invitación caducada, ya respondida o grupo lleno")
    })
    public ResponseEntity<GroupInvitationResponse> acceptInvitation(
            @Parameter(description = "Identificador de la invitación", example = "15") @PathVariable
                    Long invitationId) {
        return ResponseEntity.ok(groupInvitationService.acceptInvitation(invitationId));
    }

    @PostMapping("/invitations/{invitationId}/reject")
    @Operation(
            summary = "Rechazar una invitación pendiente",
            description = "Marca la invitación como REJECTED y permite reinvitación inmediata.")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "Invitación rechazada"),
        @ApiResponse(responseCode = "401", description = "Usuario no autenticado"),
        @ApiResponse(
                responseCode = "403",
                description = "Token CSRF inválido o la invitación no pertenece al usuario"),
        @ApiResponse(responseCode = "404", description = "Invitación no encontrada"),
        @ApiResponse(responseCode = "409", description = "Invitación caducada o ya respondida")
    })
    public ResponseEntity<GroupInvitationResponse> rejectInvitation(
            @Parameter(description = "Identificador de la invitación", example = "15") @PathVariable
                    Long invitationId) {
        return ResponseEntity.ok(groupInvitationService.rejectInvitation(invitationId));
    }
}
