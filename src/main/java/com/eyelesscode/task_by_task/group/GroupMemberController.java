package com.eyelesscode.task_by_task.group;

import com.eyelesscode.task_by_task.group.dto.GroupMemberResponse;
import com.eyelesscode.task_by_task.group.dto.UpdateMemberRoleRequest;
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
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** REST controller exposing group member listing, role management, kick, and leave endpoints. */
@RestController
@RequestMapping("/api/v1/groups/{groupId}/members")
@Tag(
        name = "Group Members",
        description = "Gestión de miembros y roles cerrados en grupos (RF-08, RF-09)")
public class GroupMemberController {

    private final GroupMemberService groupMemberService;

    public GroupMemberController(GroupMemberService groupMemberService) {
        this.groupMemberService = groupMemberService;
    }

    @GetMapping
    @SecurityRequirements({@SecurityRequirement(name = OpenApiConfig.SECURITY_SESSION_COOKIE)})
    @Operation(
            summary = "Listar los miembros de un grupo",
            description =
                    "Retorna los miembros ordenados con CREATOR primero y luego por fecha de"
                            + " ingreso. Omite correos electrónicos (RNF-10).")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "Lista de miembros del grupo"),
        @ApiResponse(responseCode = "401", description = "Usuario no autenticado"),
        @ApiResponse(
                responseCode = "403",
                description = "Acceso denegado (el usuario no es miembro del grupo)"),
        @ApiResponse(responseCode = "404", description = "Grupo no encontrado")
    })
    public ResponseEntity<List<GroupMemberResponse>> listMembers(
            @Parameter(description = "Identificador del grupo", example = "1") @PathVariable
                    Long groupId) {
        return ResponseEntity.ok(groupMemberService.listMembers(groupId));
    }

    @PatchMapping("/{userId}/role")
    @Operation(
            summary = "Cambiar el rol de un miembro (solo CREATOR)",
            description = "Permite alternar el rol de un miembro entre MANAGER y VISITOR.")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "Rol actualizado correctamente"),
        @ApiResponse(
                responseCode = "400",
                description = "Error de validación, rol CREATOR prohibido o JSON inválido"),
        @ApiResponse(responseCode = "401", description = "Usuario no autenticado"),
        @ApiResponse(
                responseCode = "403",
                description = "Token CSRF inválido o solo el creador puede cambiar roles"),
        @ApiResponse(responseCode = "404", description = "Grupo o miembro no encontrado"),
        @ApiResponse(
                responseCode = "409",
                description = "El rol del creador del grupo no puede modificarse"),
        @ApiResponse(responseCode = "415", description = "Tipo de medio no soportado")
    })
    public ResponseEntity<GroupMemberResponse> updateMemberRole(
            @Parameter(description = "Identificador del grupo", example = "1") @PathVariable
                    Long groupId,
            @Parameter(description = "Identificador del miembro", example = "10") @PathVariable
                    Long userId,
            @Valid @RequestBody UpdateMemberRoleRequest request) {
        return ResponseEntity.ok(groupMemberService.updateMemberRole(groupId, userId, request));
    }

    @DeleteMapping("/me")
    @Operation(
            summary = "Abandonar un grupo compartido (MANAGER o VISITOR)",
            description =
                    "Desasigna tareas propias, revierte a individual si solo queda el creador y"
                            + " notifica a los miembros restantes.")
    @ApiResponses({
        @ApiResponse(responseCode = "204", description = "Salida del grupo completada"),
        @ApiResponse(responseCode = "401", description = "Usuario no autenticado"),
        @ApiResponse(
                responseCode = "403",
                description = "Token CSRF inválido o no es miembro del grupo"),
        @ApiResponse(responseCode = "404", description = "Grupo no encontrado"),
        @ApiResponse(
                responseCode = "409",
                description = "El creador no puede abandonar el grupo; solo puede eliminarlo")
    })
    public ResponseEntity<Void> leaveGroup(
            @Parameter(description = "Identificador del grupo", example = "1") @PathVariable
                    Long groupId) {
        groupMemberService.leaveGroup(groupId);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/{userId}")
    @Operation(
            summary = "Expulsar a un miembro del grupo (solo CREATOR)",
            description =
                    "Desasigna tareas del miembro expulsado, revierte a individual si solo queda"
                            + " el creador y emite notificaciones colaborativas.")
    @ApiResponses({
        @ApiResponse(responseCode = "204", description = "Miembro expulsado correctamente"),
        @ApiResponse(responseCode = "401", description = "Usuario no autenticado"),
        @ApiResponse(
                responseCode = "403",
                description = "Token CSRF inválido o solo el creador puede expulsar"),
        @ApiResponse(responseCode = "404", description = "Grupo o miembro no encontrado"),
        @ApiResponse(
                responseCode = "409",
                description = "El creador no puede expulsarse a sí mismo")
    })
    public ResponseEntity<Void> kickMember(
            @Parameter(description = "Identificador del grupo", example = "1") @PathVariable
                    Long groupId,
            @Parameter(description = "Identificador del miembro a expulsar", example = "10")
                    @PathVariable
                    Long userId) {
        groupMemberService.kickMember(groupId, userId);
        return ResponseEntity.noContent().build();
    }
}
