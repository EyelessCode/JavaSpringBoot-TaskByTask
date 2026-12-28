# Lista de Tareas: 007-shared-groups-and-collaboration (Grupos Compartidos, Roles, Invitaciones, Asignación y Notificaciones Colaborativas)

**Fase:** 007-shared-groups-and-collaboration  
**Estado:** completed  
**Fecha:** 2026-12-28  
**Autor:** SDD Planner Agent  
**Referencias:**
- `docs/specs/007-shared-groups-and-collaboration/spec.md` (`SHG-REQ-01` a `SHG-REQ-07`, `ROL-REQ-01` a `ROL-REQ-06`, `INV-REQ-01` a `INV-REQ-07`, `ASN-REQ-01` a `ASN-REQ-05`, `COL-REQ-01` a `COL-REQ-08`, `EC-01` a `EC-13`)
- `docs/specs/007-shared-groups-and-collaboration/plan.md` (Diseño técnico, DDL `V3`, orden de bloqueos e inventario de archivos)
- `docs/constitution.md` (Principios 1 a 6)
- `AGENTS.md` (Comandos de verificación, domain rules y frontera *ask-first* para migraciones Flyway)

---

## Tareas de Implementación

- [x] **T1: Migración aditiva Flyway `V3__add_shared_groups_invitations.sql` (*Ask-First*), entidades/enums base y evolución de `Notification`/`WebPushPayload`**
  - **Requisitos cubiertos:** `SHG-REQ-01`, `INV-REQ-01`, `INV-REQ-06`, `COL-REQ-01`, `COL-REQ-05`, `RNF-19`, `RNF-20`.
  - **Prerrequisito *Ask-First* (`AGENTS.md`):** Confirmar aprobación explícita del usuario para crear `src/main/resources/db/migration/V3__add_shared_groups_invitations.sql` antes de escribir el archivo SQL.
  - **Archivos a crear/modificar:**
    - `src/main/resources/db/migration/V3__add_shared_groups_invitations.sql` *(crear tras aprobación)*
    - `src/main/java/com/eyelesscode/task_by_task/group/GroupRole.java`
    - `src/main/java/com/eyelesscode/task_by_task/group/GroupType.java`
    - `src/main/java/com/eyelesscode/task_by_task/group/GroupInvitationStatus.java`
    - `src/main/java/com/eyelesscode/task_by_task/group/GroupInvitation.java`
    - `src/main/java/com/eyelesscode/task_by_task/group/GroupInvitationRepository.java`
    - `src/main/java/com/eyelesscode/task_by_task/group/GroupMembershipRepository.java`
    - `src/main/java/com/eyelesscode/task_by_task/notification/NotificationEventType.java`
    - `src/main/java/com/eyelesscode/task_by_task/notification/Notification.java`
    - `src/main/java/com/eyelesscode/task_by_task/notification/NotificationMapper.java`
    - `src/main/java/com/eyelesscode/task_by_task/notification/dto/NotificationResponse.java`
    - `src/main/java/com/eyelesscode/task_by_task/notification/WebPushPayload.java`
    - `src/main/java/com/eyelesscode/task_by_task/notification/DueNotificationJobService.java`
    - `src/main/java/com/eyelesscode/task_by_task/notification/ReminderNotificationJobService.java`
    - `src/test/java/com/eyelesscode/task_by_task/shared/ApplicationIntegrationTest.java`
  - **Descripción:**
    - Crear `V3__add_shared_groups_invitations.sql` con la tabla `group_invitations` (constraints, 3 índices FK completos, índice único parcial `uq_group_invitations_pending` e índices de consulta) y `ALTER TABLE notifications ADD COLUMN reference_id BIGINT NULL` según `plan.md` §2.
    - Crear `GroupRole`, `GroupType`, `GroupInvitationStatus`, `GroupInvitation`, `GroupInvitationRepository` (incluyendo `expireIfPendingAndDue` condicional atómico) y ampliar `GroupMembershipRepository` (consultas por grupo/usuario, `countByGroupId`, conteo batch `countMembersByGroupIdIn`, listado ordenado `CREATOR` primero).
    - Ampliar `NotificationEventType` con los 14 eventos colaborativos (`RF-30`), añadir `referenceId` nullable en `Notification`, `NotificationResponse`, `NotificationMapper` y `WebPushPayload` (manteniendo sobrecargas retrocompatibles donde aplique y pasando `taskId` en `DueNotificationJobService`/`ReminderNotificationJobService`).
    - Actualizar `ApplicationIntegrationTest` para verificar Flyway V3, tabla `group_invitations` y columna `notifications.reference_id` con `ddl-auto=validate`.
  - **Criterio de finalización (Done when):** `./mvnw spotless:check compile test-compile` y `./mvnw test -Dtest=ApplicationIntegrationTest,NotificationCenterIntegrationTest,DueNotificationJobServiceTest,ReminderNotificationJobServiceTest` pasan al 100%.

- [x] **T2: Puertos desacoplados (`CollaborationNotificationPort`, `GroupInvitationSchedulePort`), formateo español de eventos `RF-30` y Web Push `AFTER_COMMIT`**
  - **Requisitos cubiertos:** `COL-REQ-01`, `COL-REQ-05`, `INV-REQ-06`, `RNF-14`, `EC-13`.
  - **Archivos a crear/modificar:**
    - `src/main/java/com/eyelesscode/task_by_task/shared/notification/CollaborationNotificationPort.java`
    - `src/main/java/com/eyelesscode/task_by_task/group/GroupInvitationSchedulePort.java`
    - `src/main/java/com/eyelesscode/task_by_task/group/JdbcGroupInvitationScheduleAdapter.java`
    - `src/main/java/com/eyelesscode/task_by_task/notification/NotificationContentFormatter.java`
    - `src/main/java/com/eyelesscode/task_by_task/notification/WebPushDispatchEvent.java`
    - `src/main/java/com/eyelesscode/task_by_task/notification/WebPushAfterCommitListener.java`
    - `src/main/java/com/eyelesscode/task_by_task/notification/CollaborationNotificationAdapter.java`
    - `src/test/java/com/eyelesscode/task_by_task/notification/NotificationContentFormatterTest.java`
  - **Descripción:**
    - Definir `CollaborationNotificationPort` en `shared.notification` (cero dependencias hacia `notification/` desde `user`/`group`/`tag`/`task`).
    - Implementar `GroupInvitationSchedulePort` y `JdbcGroupInvitationScheduleAdapter` para `("group-invitation-expiration", "group-invitation-expire-{invitationId}")` incluyendo `cancelAllForGroup(groupId)` y `cancelAllForUser(userId)`.
    - Añadir los formateadores en español (`<= 500` caracteres, sanitización de saltos de línea y truncamiento `"..."`) para los 14 eventos colaborativos (incluido `GROUP_DELETED` con 0 / 1 / N tareas asignadas) en `NotificationContentFormatter`.
    - Implementar `CollaborationNotificationAdapter` (persistiendo `Notification` dentro de TX1 y publicando `WebPushDispatchEvent` para `INVITATION_RECEIVED` y `TASK_ASSIGNED`) y `WebPushAfterCommitListener` (`@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)` delegando a `WebPushDeliveryDispatcher`).
    - Ampliar `NotificationContentFormatterTest` cubriendo los 14 eventos y el truncamiento `<= 500`.
  - **Criterio de finalización (Done when):** `./mvnw spotless:check compile test-compile` y `./mvnw test -Dtest=NotificationContentFormatterTest` pasan al 100%.

- [x] **T3: `GroupAuthorizationService`, evolución aditiva de `GroupResponse` y visibilidad por membresía en `GET /api/v1/groups` (cero N+1)**
  - **Requisitos cubiertos:** `SHG-REQ-01`, `SHG-REQ-02`, `SHG-REQ-03`, `ROL-REQ-01`, `RNF-04`.
  - **Archivos a crear/modificar:**
    - `src/main/java/com/eyelesscode/task_by_task/group/GroupAccessContext.java`
    - `src/main/java/com/eyelesscode/task_by_task/group/GroupAuthorizationService.java`
    - `src/main/java/com/eyelesscode/task_by_task/group/dto/GroupResponse.java`
    - `src/main/java/com/eyelesscode/task_by_task/group/GroupMapper.java`
    - `src/main/java/com/eyelesscode/task_by_task/group/GroupRepository.java`
    - `src/main/java/com/eyelesscode/task_by_task/group/GroupService.java`
    - `src/test/java/com/eyelesscode/task_by_task/group/GroupMapperTest.java`
  - **Descripción:**
    - Implementar `GroupAuthorizationService` (`requireMember`, `requireManagerOrCreator`, `requireCreator`, `requireTaskCompletionPermission`).
    - Extender `GroupResponse` con `type`, `memberCount` y `currentUserRole` y actualizar `GroupMapper`.
    - Adaptar `GroupRepository` / `GroupMembershipRepository` y `GroupService.listGroups` para paginar por Keyset `(isPersonal DESC, createdAt ASC, id ASC)` sobre `GroupMembership` (`m.user.id = :userId`) con hidratación batch de `memberCount` en 1 consulta agregada (2 consultas constantes, cero N+1).
    - Adaptar `GroupService.getGroup` (`requireMember`) y `GroupService.renameGroup` (`requireCreator`).
    - Actualizar `GroupMapperTest` y verificar regresión de las suites existentes de `group/`.
  - **Criterio de finalización (Done when):** `./mvnw spotless:check compile test-compile` y `./mvnw test -Dtest=GroupMapperTest,Group*IntegrationTest` pasan al 100%.

- [x] **T4: Gestión de miembros (`GET /members`, `PATCH /role`, `DELETE /members/{id}`, `DELETE /members/me`), `GroupTaskCollaborationPort` y eliminación de grupos compartidos**
  - **Requisitos cubiertos:** `SHG-REQ-05`, `SHG-REQ-06`, `SHG-REQ-07`, `ROL-REQ-02`, `ROL-REQ-03`, `ROL-REQ-04`, `ROL-REQ-05`, `COL-REQ-03`, `COL-REQ-06`, `COL-REQ-07`, `COL-REQ-08`, `EC-02`, `EC-09`, `EC-10`.
  - **Archivos a crear/modificar:**
    - `src/main/java/com/eyelesscode/task_by_task/group/GroupTaskCollaborationPort.java`
    - `src/main/java/com/eyelesscode/task_by_task/task/TaskRepository.java`
    - `src/main/java/com/eyelesscode/task_by_task/task/TaskGroupCollaborationAdapter.java`
    - `src/main/java/com/eyelesscode/task_by_task/group/dto/GroupMemberResponse.java`
    - `src/main/java/com/eyelesscode/task_by_task/group/dto/UpdateMemberRoleRequest.java`
    - `src/main/java/com/eyelesscode/task_by_task/group/GroupMemberService.java`
    - `src/main/java/com/eyelesscode/task_by_task/group/GroupMemberController.java`
    - `src/main/java/com/eyelesscode/task_by_task/group/GroupService.java`
    - `src/test/java/com/eyelesscode/task_by_task/group/GroupMemberAndLifecycleIntegrationTest.java`
  - **Descripción:**
    - Implementar `GroupTaskCollaborationPort` (en `group/`) y `TaskGroupCollaborationAdapter` (en `task/`): cancelación de jobs en `1 -> 2`, desasignación + cancelación de jobs en expulsión/abandono, reversión `2 -> 1` con Opción A (limpiar `assigned_user_id` + reprogramar alertas futuras contra `creator`'s `ZoneId` sin emitir `TASK_UNASSIGNED` al creador), y conteo de tareas asignadas por miembro para `GROUP_DELETED`.
    - Implementar `GroupMemberService` y `GroupMemberController`: `GET /members` (`[creator]` en individual; `CREATOR` primero en compartido), `PATCH /members/{userId}/role` (contrato `400` unificado: `null`/`"CREATOR"` -> `Error de validación` + `invalidParams`, enum desconocido -> `Solicitud inválida`; creador propio -> `409`; `ROLE_CHANGED` solo si cambia), `DELETE /members/{userId}` (kick + `MEMBER_KICKED` + `TASK_UNASSIGNED` + `2->1`), `DELETE /members/me` (leave + `409` creador + `MEMBER_LEFT` + `2->1`), todo bajo bloqueo pesimista `groups -> tasks`.
    - Actualizar `GroupService.deleteGroup` para emitir `GROUP_DELETED` con detalle selectivo de tareas asignadas (solo a miembros con `>= 1` tarea asignada) y cancelar también jobs `group-invitation-expiration`.
    - Crear `GroupMemberAndLifecycleIntegrationTest` cubriendo todos los flujos, `EC-02`, `EC-09`, `EC-10`, `401`/CSRF `403`/`404`/`409`/`400`.
  - **Criterio de finalización (Done when):** `./mvnw spotless:check compile test-compile` y `./mvnw test -Dtest=GroupMemberAndLifecycleIntegrationTest,GroupRenameAndDeleteIntegrationTest` pasan al 100%.

- [x] **T5: Invitaciones dentro de la plataforma (`RF-10`), expiración atómica `expireInvitationIfDue` y handler `db-scheduler`**
  - **Requisitos cubiertos:** `INV-REQ-01` a `INV-REQ-07`, `SHG-REQ-05`, `SHG-REQ-07`, `COL-REQ-05`, `COL-REQ-06`, `COL-REQ-07`, `COL-REQ-08`, `EC-01`, `EC-03`, `EC-04`, `EC-05`, `EC-09`.
  - **Archivos a crear/modificar:**
    - `src/main/java/com/eyelesscode/task_by_task/group/dto/CreateGroupInvitationRequest.java`
    - `src/main/java/com/eyelesscode/task_by_task/group/dto/GroupInvitationResponse.java`
    - `src/main/java/com/eyelesscode/task_by_task/group/GroupInvitationMapper.java`
    - `src/main/java/com/eyelesscode/task_by_task/group/GroupInvitationExpirationHandler.java`
    - `src/main/java/com/eyelesscode/task_by_task/group/GroupInvitationService.java`
    - `src/main/java/com/eyelesscode/task_by_task/group/GroupInvitationController.java`
    - `src/main/java/com/eyelesscode/task_by_task/notification/NotificationSchedulerConfig.java`
    - `src/test/java/com/eyelesscode/task_by_task/group/GroupInvitationIntegrationTest.java`
    - `src/test/java/com/eyelesscode/task_by_task/group/InvitationExpirationSchedulerIntegrationTest.java`
  - **Descripción:**
    - Implementar `GroupInvitationExpirationHandler` con transición atómica condicional `expireInvitationIfDue` (`status = 'EXPIRED', responded_at = now` + cancelación de job + exactamente una notificación `INVITATION_EXPIRED`) y procesamiento `processExpirationJob(taskInstanceId)` (`no-op` / `reschedule` / `expire`).
    - Registrar `CustomTask<Void> groupInvitationExpirationTask` en `NotificationSchedulerConfig`.
    - Implementar `GroupInvitationService` y `GroupInvitationController` (`POST`/`GET /api/v1/groups/{groupId}/invitations`, `GET /api/v1/invitations`, `POST /api/v1/invitations/{invitationId}/accept`, `POST /api/v1/invitations/{invitationId}/reject`) respetando el orden de bloqueo `groups -> group_invitations -> tasks`, conversión `1 -> 2` cancelando jobs (`EC-01`), tope 5 sin reserva de cupo (`EC-03`), reinvitación inmediata tras rechazo/expulsión/caducidad (`EC-04`), y todas las validaciones de `INV-REQ-01..05`.
    - Escribir `GroupInvitationIntegrationTest` (incluyendo carrera concurrente real por el 5to cupo con `ExecutorService`/`CountDownLatch` `EC-03`, `EC-01`, `EC-04`, `EC-05`, `EC-09`) e `InvitationExpirationSchedulerIntegrationTest` (`db-scheduler.enabled=true`, `@DirtiesContext(AFTER_CLASS)` + `Awaitility`).
  - **Criterio de finalización (Done when):** `./mvnw spotless:check compile test-compile` y `./mvnw test -Dtest=GroupInvitationIntegrationTest,InvitationExpirationSchedulerIntegrationTest` pasan al 100%.

- [x] **T6: Matriz cerrada de permisos `RF-09` en tareas, subtareas, recordatorios y etiquetas + eventos `COL-REQ-02` + guarda `409` en `move`/`copy`**
  - **Requisitos cubiertos:** `SHG-REQ-03`, `SHG-REQ-04`, `ROL-REQ-01`, `ROL-REQ-06`, `ASN-REQ-03`, `COL-REQ-02`, `EC-06`, `EC-11`, `EC-12`.
  - **Archivos a modificar/crear:**
    - `src/main/java/com/eyelesscode/task_by_task/task/TaskQueryRepositoryImpl.java`
    - `src/main/java/com/eyelesscode/task_by_task/task/TaskScheduleSyncService.java`
    - `src/main/java/com/eyelesscode/task_by_task/task/TaskService.java`
    - `src/main/java/com/eyelesscode/task_by_task/task/SubtaskService.java`
    - `src/main/java/com/eyelesscode/task_by_task/task/TaskReminderService.java`
    - `src/main/java/com/eyelesscode/task_by_task/tag/TagService.java`
    - `src/test/java/com/eyelesscode/task_by_task/task/SharedGroupPermissionsIntegrationTest.java`
  - **Descripción:**
    - Actualizar `TaskQueryRepositoryImpl` para consultar tareas de todos los grupos donde el usuario es miembro (`EXISTS GroupMembership`).
    - Actualizar `TaskScheduleSyncService` para usar `assignedUser.timezone` en grupos compartidos (cancelando todo si `assignedUser == null`) y `creator.timezone` en grupos individuales, mientras `overdue`, `triggerAt` en respuestas y la validación `triggerAt > now` al configurar recordatorios usan el `ZoneId` del usuario autenticado (`ASN-REQ-03`).
    - Sustituir validaciones `creator.id == userId` por `GroupAuthorizationService` en `TaskService`, `SubtaskService`, `TaskReminderService` y `TagService` aplicando exactamente `ROL-REQ-01` (incluyendo `VISITOR` solo completando su propia tarea asignada y sus subtareas `EC-06`) y `ROL-REQ-06` (`409` en `move`/`copy` cuando origen o destino es compartido `EC-12`).
    - Emitir eventos `COL-REQ-02` (`TASK_COMPLETION_CHANGED`, `TASK_UPDATED`, `TASK_DELETED`) hacia `task.assignedUser` cuando `actorId != assignedUserId` (incluyendo toggle de subtarea sin flip del padre, borrado de etiqueta de grupo en `TagService.deleteGroupTag`, y guardia no-op cuando `PATCH` envía valores idénticos `EC-11`).
    - Crear `SharedGroupPermissionsIntegrationTest` verificando toda la matriz `CREATOR`/`MANAGER`/`VISITOR`/no-miembro, `EC-06`, `EC-11`, `EC-12` y `COL-REQ-02`.
  - **Criterio de finalización (Done when):** `./mvnw spotless:check compile test-compile` y `./mvnw test -Dtest=SharedGroupPermissionsIntegrationTest,Task*IntegrationTest,SubtaskLifecycleIntegrationTest,TagEndpointsIntegrationTest` pasan al 100%.

- [x] **T7: Asignación de tareas (`PATCH /api/v1/tasks/{taskId}/assignee`, `POST /groups/{id}/tasks`) y `TaskNotificationRecipientResolver` (`RF-19`, `RNF-20`)**
  - **Requisitos cubiertos:** `ASN-REQ-01`, `ASN-REQ-02`, `ASN-REQ-03`, `ASN-REQ-04`, `ASN-REQ-05`, `COL-REQ-05`, `COL-REQ-06`, `COL-REQ-07`, `COL-REQ-08`, `EC-07`, `EC-08`, `EC-09`.
  - **Archivos a crear/modificar:**
    - `src/main/java/com/eyelesscode/task_by_task/task/dto/CreateTaskRequest.java`
    - `src/main/java/com/eyelesscode/task_by_task/task/dto/UpdateTaskAssigneeRequest.java`
    - `src/main/java/com/eyelesscode/task_by_task/task/dto/UpdateTaskAssigneeRequestDeserializer.java`
    - `src/main/java/com/eyelesscode/task_by_task/task/TaskAssigneeService.java`
    - `src/main/java/com/eyelesscode/task_by_task/task/TaskService.java`
    - `src/main/java/com/eyelesscode/task_by_task/task/TaskController.java`
    - `src/main/java/com/eyelesscode/task_by_task/notification/TaskNotificationRecipientResolver.java`
    - `src/test/java/com/eyelesscode/task_by_task/task/UpdateTaskAssigneeRequestDeserializerTest.java`
    - `src/test/java/com/eyelesscode/task_by_task/notification/TaskNotificationRecipientResolverTest.java`
    - `src/test/java/com/eyelesscode/task_by_task/task/TaskAssignmentIntegrationTest.java`
  - **Descripción:**
    - Implementar `UpdateTaskAssigneeRequest` (`PatchField<Long>`) y `UpdateTaskAssigneeRequestDeserializer` distinguiendo `{}` (`400 Error de validación` + `invalidParams`) vs `{"assignedUserId": null}` vs `{"assignedUserId": id}` vs tipo inválido (`400 Solicitud inválida`).
    - Implementar `TaskAssigneeService` (bloqueo `groups -> tasks`, `CREATOR`/`MANAGER` únicamente, `409` en grupo individual, `400` si no es miembro actual, idempotencia, sincronización `ZoneId` del asignado, `TASK_UNASSIGNED` y `TASK_ASSIGNED` + Web Push `AFTER_COMMIT`) y exponer `PATCH /api/v1/tasks/{taskId}/assignee` en `TaskController`.
    - Soportar `assignedUserId` opcional en `CreateTaskRequest` / `TaskService.createTask` (bloqueando `groups` cuando `assignedUserId != null`, `409` en individual, `400` no miembro, `TASK_ASSIGNED` si distinto del actor).
    - Actualizar `TaskNotificationRecipientResolver` para devolver `Optional.empty()` en tareas sin asignar de grupos compartidos (`memberCount >= 2`), verificando `no-op` en `DueNotificationJobService` y `ReminderNotificationJobService`.
    - Escribir `UpdateTaskAssigneeRequestDeserializerTest`, actualizar `TaskNotificationRecipientResolverTest` y crear `TaskAssignmentIntegrationTest` (`EC-07`, `EC-08`, `EC-09`).
  - **Criterio de finalización (Done when):** `./mvnw spotless:check compile test-compile` y `./mvnw test -Dtest=UpdateTaskAssigneeRequestDeserializerTest,TaskNotificationRecipientResolverTest,TaskAssignmentIntegrationTest,DueNotificationJobServiceTest,ReminderNotificationJobServiceTest` pasan al 100%.

- [x] **T8: Eliminación de cuenta colaborativa (`RF-05`) y pruebas end-to-end de entrega Web Push colaborativa (`RF-27`)**
  - **Requisitos cubiertos:** `COL-REQ-04`, `COL-REQ-05`, `SHG-REQ-06`, `EC-10`, `EC-13`.
  - **Archivos a crear/modificar:**
    - `src/main/java/com/eyelesscode/task_by_task/user/UserAccountCollaborationPort.java`
    - `src/main/java/com/eyelesscode/task_by_task/group/GroupAccountDeletionAdapter.java`
    - `src/main/java/com/eyelesscode/task_by_task/user/UserService.java`
    - `src/test/java/com/eyelesscode/task_by_task/user/UserAccountDeletionIntegrationTest.java`
    - `src/test/java/com/eyelesscode/task_by_task/notification/CollaborativeWebPushDeliveryIntegrationTest.java`
  - **Descripción:**
    - Implementar `UserAccountCollaborationPort` y `GroupAccountDeletionAdapter` (bloqueando grupos en orden `group.id ASC` libre de *deadlocks*): grupos compartidos creados -> `GROUP_DELETED` con detalle selectivo de tareas asignadas + limpieza de jobs; grupos compartidos donde es `MANAGER`/`VISITOR` -> desasignar tareas + cancelar jobs + borrar membresía + reversión `2 -> 1` (Opción A) + `MEMBER_LEFT` a los demás miembros; limpieza de jobs `group-invitation-expiration` donde es `inviter` o `invitee` y jobs de grupos individuales propios.
    - Integrar `UserAccountCollaborationPort` en `UserService.deleteAccount`.
    - Ampliar `UserAccountDeletionIntegrationTest` cubriendo `EC-10` (creador + participante + 0 vs N tareas asignadas + limpieza `scheduled_tasks`).
    - Crear `CollaborativeWebPushDeliveryIntegrationTest` (Testcontainers + `HttpServer` local + VAPID P-256 reales) verificando descifrado RFC 8291/VAPID RFC 8292 `AFTER_COMMIT` para `INVITATION_RECEIVED` (`taskId = null`, `referenceId = invitationId`) y `TASK_ASSIGNED`, auto-limpieza TX2 `404`/`410`, tolerancia a `500`/VAPID off (`EC-13`).
  - **Criterio de finalización (Done when):** `./mvnw spotless:check compile test-compile` y `./mvnw test -Dtest=UserAccountDeletionIntegrationTest,CollaborativeWebPushDeliveryIntegrationTest` pasan al 100%.

- [x] **T9: Contrato OpenAPI 3 `v1.2.0` (`OpenApiConfig` y `OpenApiContractIntegrationTest`)**
  - **Requisitos cubiertos:** `COL-REQ-06`, `COL-REQ-07`, contrato OpenAPI 3 en español (`HRD-REQ-17`..`19`).
  - **Archivos a modificar:**
    - `src/main/java/com/eyelesscode/task_by_task/shared/config/OpenApiConfig.java`
    - `src/test/java/com/eyelesscode/task_by_task/shared/security/OpenApiContractIntegrationTest.java`
  - **Descripción:**
    - Actualizar `OpenApiConfig` a versión `"1.2.0"`, actualizar descripción en español (grupos compartidos, roles, invitaciones, asignación), y registrar el esquema plano `UpdateTaskAssigneePatchRequest` para `PATCH /api/v1/tasks/{taskId}/assignee` eliminando `UpdateTaskAssigneeRequest` y `PatchField*` de `components.schemas`.
    - Actualizar `OpenApiContractIntegrationTest` verificando versión `"1.2.0"`, las 9 nuevas rutas (`/members`, `/members/{userId}/role`, `/members/{userId}`, `/members/me`, `/groups/{groupId}/invitations`, `/invitations`, `/accept`, `/reject`, `/tasks/{taskId}/assignee`), `UpdateTaskAssigneePatchRequest`, `403` en los nuevos `GET`, `ProblemDetailResponse` en todos los `4xx`/`5xx`, y prohibición vigente de conceptos aún fuera de alcance (`recurring`, `priority`, `comment`, `oauth`, etc.).
  - **Criterio de finalización (Done when):** `./mvnw spotless:check compile test-compile` y `./mvnw test -Dtest=OpenApiContractIntegrationTest,ProdProfileIntegrationTest` pasan al 100%.

- [x] **T10: Verificación integral, formato Spotless, regresión completa del proyecto y cierre documental**
  - **Requisitos cubiertos:** Todos (`SHG-REQ-01`..`07`, `ROL-REQ-01`..`06`, `INV-REQ-01`..`07`, `ASN-REQ-01`..`05`, `COL-REQ-01`..`08`, `EC-01`..`13`), Constitución Principios 1 a 6.
  - **Archivos a modificar/verificar:**
    - `docs/specs/007-shared-groups-and-collaboration/plan.md` (`**Estado:** completed`)
    - `docs/specs/007-shared-groups-and-collaboration/tasks.md` (`**Estado:** completed`, todas las casillas `[x]`)
    - `MEMORY.md`
  - **Descripción:**
    - Ejecutar `./mvnw spotless:apply` seguido de `./mvnw spotless:check compile test-compile`.
    - Ejecutar `./mvnw test` verificando 0 fallos, 0 errores y 0 pruebas omitidas en toda la suite (`000` a `007`, con Testcontainers y `ddl-auto=validate`).
    - Actualizar `MEMORY.md` documentando la finalización de `007-shared-groups-and-collaboration`, Flyway `V3`, los puertos acíclicos (`CollaborationNotificationPort`, `GroupTaskCollaborationPort`, `UserAccountCollaborationPort`), el orden global de bloqueos (`groups -> group_invitations -> tasks`), Web Push `AFTER_COMMIT`, OpenAPI `v1.2.0` y el nuevo conteo total de pruebas.
  - **Criterio de finalización (Done when):** `./mvnw spotless:check compile test-compile` y `./mvnw test` terminan en `BUILD SUCCESS` y `plan.md`, `tasks.md` y `MEMORY.md` reflejan el cierre completo.
