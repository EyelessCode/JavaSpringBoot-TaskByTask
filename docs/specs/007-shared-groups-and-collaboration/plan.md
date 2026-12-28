# Plan Técnico de Implementación: 007-shared-groups-and-collaboration (Grupos Compartidos, Roles, Invitaciones, Asignación y Notificaciones Colaborativas)

**Fase:** 007-shared-groups-and-collaboration  
**Estado:** completed  
**Fecha:** 2026-12-28  
**Autor:** SDD Planner Agent  
**Referencias:**
- `docs/specs/007-shared-groups-and-collaboration/spec.md` (`SHG-REQ-01` a `SHG-REQ-07`, `ROL-REQ-01` a `ROL-REQ-06`, `INV-REQ-01` a `INV-REQ-07`, `ASN-REQ-01` a `ASN-REQ-05`, `COL-REQ-01` a `COL-REQ-08`, `EC-01` a `EC-13`)
- `docs/specs/002-groups/plan.md`, `003-tasks-and-tags/plan.md`, `004-notifications/plan.md`, `006-subtasks-and-reminders/plan.md`
- `docs/constitution.md` (Principios 1 a 6)
- `AGENTS.md` (Convenciones Pure Java 21, domain rules, política *ask-first* para migraciones Flyway)
- `src/main/resources/db/migration/V1__init_schema.sql` y `V2__add_subtasks_and_reminders.sql`

---

## 1. Resumen Ejecutivo y Enfoque de Diseño

El módulo **007-shared-groups-and-collaboration** habilita los grupos compartidos (2 a 5 personas), roles cerrados (`CREATOR`, `MANAGER`, `VISITOR`), invitaciones dentro de la plataforma con caducidad de 24 h, asignación de tareas y eventos colaborativos (`RF-05`, `RF-07`, `RF-08`, `RF-09`, `RF-10`, `RF-19`, `RF-24`, `RF-27` a `RF-30`) sobre la base extensible `RNF-20` ya presente en `V1`/`V2`, manteniendo Java 21 puro, `spring.jpa.hibernate.ddl-auto=validate`, cero nuevas dependencias en `pom.xml` y cero cambios en `SecurityConfig`.

El diseño técnico se sustenta en seis pilares arquitectónicos:

1. **Migración Flyway aditiva y no destructiva (`V3__add_shared_groups_invitations.sql` — *Ask-First*):**
   Añade la tabla `group_invitations` (con PK `IDENTITY`, índices completos en las 3 columnas FK para JOINs/`ON DELETE CASCADE`, índice único parcial para garantizar una única invitación `PENDING` por `(group_id, invitee_id)`, e índices parciales de consulta) y la columna nullable `reference_id BIGINT NULL` en `notifications` (operación solo-metadatos en PostgreSQL 15+, 100% compatible con filas existentes). `groups`, `group_memberships` y `tasks` de `V1` permanecen intactas (`RNF-20`). Su creación requiere aprobación explícita del usuario (`AGENTS.md`).
2. **Grafo de paquetes estrictamente acíclico (`shared <- user <- group <- tag <- task <- notification`):**
   Para evitar cualquier dependencia circular cuando `user`, `group`, `tag` y `task` necesitan emitir notificaciones colaborativas o coordinar cascadas entre módulos, se emplean puertos (interfaces) invertidos respetando estrictamente la dirección de capas:
   - `shared.notification.CollaborationNotificationPort` (implementado por `notification.CollaborationNotificationAdapter`): `user/`, `group/`, `tag/` y `task/` emiten notificaciones colaborativas sin importar `notification/`.
   - `group.GroupTaskCollaborationPort` (implementado por `task.TaskGroupCollaborationAdapter`): `group/` coordina cancelación de jobs en conversión `1 -> 2`, desasignación en expulsión/abandono, reversión `2 -> 1` con reprogramación de alertas futuras del creador (Opción A), y conteo de tareas asignadas por miembro al borrar grupos compartidos sin importar `task/`.
   - `user.UserAccountCollaborationPort` (implementado por `group.GroupAccountDeletionAdapter`): `user/` delega el tratamiento de grupos compartidos creados/participados e invitaciones al borrar cuenta (`RF-05`) sin importar `group/`.
   - `group.GroupInvitationSchedulePort` + `group.GroupInvitationExpirationHandler`: `notification.NotificationSchedulerConfig` registra el `CustomTask<Void>` `"group-invitation-expiration"` delegando a `group/` de forma unidireccional (`group <- notification`).
3. **Orden global de bloqueos pesimistas libre de *deadlocks* (`COL-REQ-08`, `RNF-17`):**
   Toda transacción que adquiera múltiples bloqueos pesimistas respeta el orden estricto e inviolable:
   **`groups` (`id ASC`) -> `group_invitations` (`id ASC`) -> `tasks` (`id ASC`)**.
   - Aceptar invitación, rechazar invitación, asignar tarea (`PATCH /tasks/{id}/assignee`) y crear tarea con `assignedUserId != null` leen primero el `groupId` sin bloqueo y adquieren `GroupRepository.findByIdForUpdate(groupId)` **antes** de bloquear `group_invitations` o `tasks`.
   - `UserAccountDeletionAdapter` ordena los grupos afectados por `group.id ASC` antes de adquirir `findByIdForUpdate`.
   - `expireInvitationIfDue` (perezosa y `db-scheduler`) ejecuta un `UPDATE` atómico condicional sobre una única fila de `group_invitations` (`WHERE id = :id AND status = 'PENDING' AND expires_at <= :now`), sin bloquear `groups` ni `tasks`, garantizando exactamente **una** notificación `INVITATION_EXPIRED` ante carreras (`INV-REQ-06`, `EC-05`).
4. **Autorización centralizada de roles cerrados (`GroupAuthorizationService`) y paginación Keyset sin N+1:**
   - `GroupAuthorizationService` en `group/` centraliza la matriz cerrada `RF-09` (`requireMember`, `requireManagerOrCreator`, `requireCreator`, `requireTaskCompletionPermission`).
   - `GET /api/v1/groups` consulta `GroupMembership m JOIN FETCH m.group g JOIN FETCH g.creator WHERE m.user.id = :userId ORDER BY g.isPersonal DESC, g.createdAt ASC, g.id ASC` (`limit + 1`) y ejecuta **1 sola consulta agregada** `countMembersByGroupIdIn(groupIds)` para hidratar `memberCount`, `type` y `currentUserRole` en **2 consultas constantes** (cero N+1).
   - `GET /api/v1/tasks` reemplaza `g.creator.id = :creatorId` por `EXISTS (SELECT 1 FROM GroupMembership m WHERE m.group = g AND m.user.id = :memberUserId)` en `TaskQueryRepositoryImpl`, manteniendo el índice `idx_tasks_keyset_order` y cero duplicados.
5. **Aislamiento transaccional TX1 -> `AFTER_COMMIT` Web Push -> TX2 (`COL-REQ-05`):**
   Para `INVITATION_RECEIVED` y `TASK_ASSIGNED`, `CollaborationNotificationAdapter` persiste la fila `Notification` dentro de TX1 y publica un evento Spring `WebPushDispatchEvent`; `WebPushAfterCommitListener` (`@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)`) ejecuta `WebPushDeliveryDispatcher.dispatchAndCleanStale(...)` fuera de TX1 (con TX2 aislada para limpieza `404`/`410`). Ningún fallo HTTP ni VAPID deshabilitado revierte la invitación o asignación, y si TX1 hace rollback nunca se envía Web Push.
6. **Sincronización de agenda por `ZoneId` del destinatario y `TaskNotificationRecipientResolver` (`ASN-REQ-03`, `ASN-REQ-05`):**
   `TaskScheduleSyncService` resuelve el destinatario según el tipo de grupo (`INDIVIDUAL` -> `creator.timezone`; `SHARED` con asignado -> `assignedUser.timezone`; `SHARED` sin asignar -> cancela todos los jobs). `TaskNotificationRecipientResolver` actualiza su regla para devolver `Optional.empty()` (`no-op`) en tareas sin asignar de grupos compartidos (`memberCount >= 2`), reutilizado sin cambios por `DueNotificationJobService` y `ReminderNotificationJobService`.

---

## 2. Propuesta de Migración Flyway Aditiva (`V3__add_shared_groups_invitations.sql`)

> **Frontera *Ask-First* (`AGENTS.md`):** El archivo `src/main/resources/db/migration/V3__add_shared_groups_invitations.sql` **no** debe crearse hasta contar con aprobación explícita del usuario sobre el DDL propuesto a continuación.

```sql
-- ============================================================================
-- V3__add_shared_groups_invitations.sql — Shared Group Invitations (RF-10) &
-- Notification Reference Metadata (RF-10, RF-30)
-- Target: PostgreSQL 15+ (Supabase "public" schema)
-- Policy: Strictly additive, non-destructive, FK-indexed, ddl-auto=validate compatible
-- ============================================================================

-- ----------------------------------------------------------------------------
-- 1. GROUP INVITATIONS (In-app 24h invitations, RF-10, Appendix B)
-- ----------------------------------------------------------------------------
CREATE TABLE group_invitations (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    group_id BIGINT NOT NULL REFERENCES groups(id) ON DELETE CASCADE,
    inviter_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    invitee_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    status VARCHAR(20) NOT NULL DEFAULT 'PENDING',
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    expires_at TIMESTAMPTZ NOT NULL,
    responded_at TIMESTAMPTZ NULL,
    CONSTRAINT chk_group_invitations_status CHECK (
        status IN ('PENDING', 'ACCEPTED', 'REJECTED', 'EXPIRED')
    ),
    CONSTRAINT chk_group_invitations_not_self CHECK (inviter_id <> invitee_id),
    CONSTRAINT chk_group_invitations_expires_after_created CHECK (expires_at > created_at)
);

-- Full FK indexes for fast JOINs and ON DELETE CASCADE on groups and users
CREATE INDEX idx_group_invitations_group_id ON group_invitations (group_id);
CREATE INDEX idx_group_invitations_inviter_id ON group_invitations (inviter_id);
CREATE INDEX idx_group_invitations_invitee_id ON group_invitations (invitee_id);

-- Enforce at most ONE active PENDING invitation per (group_id, invitee_id)
CREATE UNIQUE INDEX uq_group_invitations_pending
    ON group_invitations (group_id, invitee_id)
    WHERE status = 'PENDING';

-- Covering partial indexes for active PENDING invitation listings
CREATE INDEX idx_group_invitations_group_pending_order
    ON group_invitations (group_id, created_at DESC, id DESC)
    WHERE status = 'PENDING';

CREATE INDEX idx_group_invitations_invitee_pending_order
    ON group_invitations (invitee_id, created_at DESC, id DESC)
    WHERE status = 'PENDING';

-- ----------------------------------------------------------------------------
-- 2. NOTIFICATIONS ADDITIVE REFERENCE METADATA (INVITATION_RECEIVED, TASK_*, RF-30)
-- ----------------------------------------------------------------------------
ALTER TABLE notifications
    ADD COLUMN reference_id BIGINT NULL;
```

**Notas de cumplimiento PostgreSQL/Supabase:**
- Cero modificaciones destructivas sobre `V1` o `V2` (`groups`, `group_memberships` y `tasks.assigned_user_id` de `V1` se reutilizan íntegramente).
- Las tres columnas FK de `group_invitations` tienen índices B-tree completos para evitar *sequential scans* en `ON DELETE CASCADE` al borrar grupos o cuentas.
- `uq_group_invitations_pending` blinda en base de datos la unicidad de invitaciones `PENDING` simultáneas permitiendo reinvitación inmediata tras `REJECTED`, `EXPIRED` o `ACCEPTED` + expulsión/abandono (`INV-REQ-07`).
- `ALTER TABLE notifications ADD COLUMN reference_id BIGINT NULL` es instantánea (solo metadatos) en PostgreSQL 15+.

---

## 3. Inventario de Archivos Afectados

```
JavaSpringBoot-TaskByTask/
├── src/main/resources/db/migration/
│   └── V3__add_shared_groups_invitations.sql                          # [CREAR — ASK-FIRST] group_invitations + notifications.reference_id
├── src/main/java/com/eyelesscode/task_by_task/
│   ├── shared/
│   │   ├── config/
│   │   │   └── OpenApiConfig.java                                     # [MODIFICAR] v1.2.0 + esquema plano UpdateTaskAssigneePatchRequest
│   │   └── notification/
│   │       └── CollaborationNotificationPort.java                     # [CREAR] Puerto desacoplado para eventos colaborativos RF-30 + push RF-27
│   ├── user/
│   │   ├── UserAccountCollaborationPort.java                          # [CREAR] Puerto para cascada colaborativa al eliminar cuenta (RF-05)
│   │   ├── UserRepository.java                                        # [MODIFICAR] Añadir findByEmailIgnoreCaseOrUsernameIgnoreCase si necesario
│   │   └── UserService.java                                           # [MODIFICAR] Delegar limpieza colaborativa a UserAccountCollaborationPort
│   ├── group/
│   │   ├── GroupRole.java                                             # [CREAR] Enum CREATOR, MANAGER, VISITOR + helpers
│   │   ├── GroupType.java                                             # [CREAR] Enum INDIVIDUAL, SHARED
│   │   ├── GroupAccessContext.java                                    # [CREAR] record(Group, GroupRole, int memberCount)
│   │   ├── GroupAuthorizationService.java                             # [CREAR] Matriz cerrada RF-09 (404 -> 403)
│   │   ├── GroupTaskCollaborationPort.java                            # [CREAR] Puerto para acciones sobre tareas en transiciones de grupo
│   │   ├── GroupAccountDeletionAdapter.java                           # [CREAR] Implementa UserAccountCollaborationPort (RF-05, COL-REQ-04)
│   │   ├── GroupMembershipRepository.java                             # [MODIFICAR] Consultas por miembro, count batch, findByGroupIdOrderByRoleAndJoinedAt
│   │   ├── GroupRepository.java                                       # [MODIFICAR] Keyset sobre GroupMembership + findByIdForUpdateWithCreator
│   │   ├── GroupMapper.java                                           # [MODIFICAR] Mapear type, memberCount y currentUserRole en GroupResponse
│   │   ├── GroupService.java                                          # [MODIFICAR] GET/list por membresía, batch count, DELETE compartido + GROUP_DELETED
│   │   ├── GroupMemberService.java                                    # [CREAR] GET members, PATCH role, DELETE kick, DELETE me (leave) + 2->1
│   │   ├── GroupMemberController.java                                 # [CREAR] REST /api/v1/groups/{groupId}/members/**
│   │   ├── GroupInvitationStatus.java                                 # [CREAR] Enum PENDING, ACCEPTED, REJECTED, EXPIRED
│   │   ├── GroupInvitation.java                                       # [CREAR] Entidad JPA tabla `group_invitations`
│   │   ├── GroupInvitationRepository.java                             # [CREAR] Consultas pendientes, lookup, atomic UPDATE expireInvitationIfDue
│   │   ├── GroupInvitationSchedulePort.java                           # [CREAR] Puerto scheduled_tasks `group-invitation-expiration`
│   │   ├── JdbcGroupInvitationScheduleAdapter.java                    # [CREAR] UPSERT/DELETE JDBC sobre PK (task_name, task_instance)
│   │   ├── GroupInvitationExpirationHandler.java                      # [CREAR] Lógica atómica expireInvitationIfDue + handler job db-scheduler
│   │   ├── GroupInvitationMapper.java                                 # [CREAR] Función pura GroupInvitation -> GroupInvitationResponse
│   │   ├── GroupInvitationService.java                                # [CREAR] Invite, list group/incoming, accept (1->2 + cap 5), reject
│   │   ├── GroupInvitationController.java                             # [CREAR] REST /groups/{id}/invitations y /invitations/**
│   │   └── dto/
│   │       ├── GroupResponse.java                                     # [MODIFICAR] Añadir type, memberCount, currentUserRole
│   │       ├── GroupMemberResponse.java                               # [CREAR] record(userId, username, displayName, role, joinedAt)
│   │       ├── UpdateMemberRoleRequest.java                           # [CREAR] record(@NotNull GroupRole role)
│   │       ├── CreateGroupInvitationRequest.java                      # [CREAR] record(identifier) trim() 1..255
│   │       └── GroupInvitationResponse.java                           # [CREAR] record completo de invitación
│   ├── tag/
│   │   └── TagService.java                                            # [MODIFICAR] Usar GroupAuthorizationService (read member / write manager+) + TASK_UPDATED en delete
│   ├── task/
│   │   ├── TaskRepository.java                                        # [MODIFICAR] Consultas por grupo/asignado, bulk unassign, conteo por miembro
│   │   ├── TaskQueryRepositoryImpl.java                               # [MODIFICAR] Filtrar por EXISTS GroupMembership (RF-24)
│   │   ├── TaskScheduleSyncService.java                               # [MODIFICAR] Resolver destinatario/ZoneId según tipo de grupo (ASN-REQ-03)
│   │   ├── TaskGroupCollaborationAdapter.java                         # [CREAR] Implementa GroupTaskCollaborationPort (1->2, 2->1 Opción A, kick/leave, delete)
│   │   ├── TaskService.java                                           # [MODIFICAR] Roles RF-09, assignedUserId en create, 409 move/copy compartido, COL-REQ-02
│   │   ├── TaskAssigneeService.java                                   # [CREAR] PATCH /api/v1/tasks/{taskId}/assignee + sync + TASK_ASSIGNED/UNASSIGNED
│   │   ├── TaskController.java                                        # [MODIFICAR] Exponer PATCH /api/v1/tasks/{taskId}/assignee
│   │   ├── SubtaskService.java                                        # [MODIFICAR] Roles RF-09 (/completion visitante asignado), COL-REQ-02
│   │   ├── TaskReminderService.java                                   # [MODIFICAR] Roles RF-09, ZoneId creador/usuario/asignado, COL-REQ-02
│   │   └── dto/
│   │       ├── CreateTaskRequest.java                                 # [MODIFICAR] Añadir campo opcional nullable assignedUserId
│   │       ├── UpdateTaskAssigneeRequest.java                         # [CREAR] record(PatchField<Long> assignedUserId) con deserializer Jackson 3
│   │       └── UpdateTaskAssigneeRequestDeserializer.java             # [CREAR] Distingue {} (omitted -> 400) vs {"assignedUserId": null}
│   └── notification/
│       ├── NotificationEventType.java                                 # [MODIFICAR] Añadir 14 eventos colaborativos RF-30
│       ├── Notification.java                                          # [MODIFICAR] Añadir referenceId nullable
│       ├── NotificationMapper.java                                    # [MODIFICAR] Mapear referenceId en NotificationResponse
│       ├── WebPushPayload.java                                        # [MODIFICAR] Añadir referenceId nullable (taskId nullable en invitaciones)
│       ├── WebPushDispatchEvent.java                                  # [CREAR] Evento Spring para despacho AFTER_COMMIT (COL-REQ-05)
│       ├── WebPushAfterCommitListener.java                            # [CREAR] @TransactionalEventListener(AFTER_COMMIT) -> WebPushDeliveryDispatcher
│       ├── NotificationContentFormatter.java                          # [MODIFICAR] Formateadores en español <= 500 para los 14 eventos RF-30
│       ├── CollaborationNotificationAdapter.java                      # [CREAR] Implementa CollaborationNotificationPort (TX1 + AFTER_COMMIT push)
│       ├── TaskNotificationRecipientResolver.java                     # [MODIFICAR] Compartido -> solo assignedUser (empty si null); individual -> creator
│       ├── DueNotificationJobService.java                             # [MODIFICAR] Pasar referenceId = taskId a Notification y WebPushPayload
│       ├── ReminderNotificationJobService.java                        # [MODIFICAR] Pasar referenceId = taskId a Notification y WebPushPayload
│       ├── NotificationSchedulerConfig.java                           # [MODIFICAR] Registrar CustomTask<Void> groupInvitationExpirationTask
│       └── dto/
│           └── NotificationResponse.java                              # [MODIFICAR] Añadir Long referenceId nullable
└── src/test/java/com/eyelesscode/task_by_task/
    ├── shared/
    │   ├── ApplicationIntegrationTest.java                            # [MODIFICAR] Verificar Flyway V3, group_invitations y notifications.reference_id
    │   └── security/
    │       └── OpenApiContractIntegrationTest.java                    # [MODIFICAR] v1.2.0, 9 nuevas rutas, UpdateTaskAssigneePatchRequest, 403 GET
    ├── group/
    │   ├── GroupMapperTest.java                                       # [MODIFICAR] Cubrir type, memberCount, currentUserRole
    │   ├── GroupMemberAndLifecycleIntegrationTest.java                # [CREAR] IT: RF-08 (1->2, 2->1 Opción A), RF-09 miembros/roles/kick/leave, RF-07 GROUP_DELETED
    │   ├── GroupInvitationIntegrationTest.java                        # [CREAR] IT: RF-10 completo, concurrencia 5to cupo EC-03, EC-04, EC-05, EC-09
    │   └── InvitationExpirationSchedulerIntegrationTest.java          # [CREAR] IT: db-scheduler enabled=true disparando group-invitation-expiration + sin duplicados
    ├── task/
    │   ├── UpdateTaskAssigneeRequestDeserializerTest.java             # [CREAR] Unit: {} omitted vs null vs Long vs tipo inválido + unknown fields
    │   ├── SharedGroupPermissionsIntegrationTest.java                 # [CREAR] IT: Matriz RF-09 completa (tareas, subtareas, recordatorios, tags, move/copy 409, COL-REQ-02)
    │   └── TaskAssignmentIntegrationTest.java                         # [CREAR] IT: RF-19 asignación/reasignación/desasignación, ZoneId EC-07/EC-08, unassign/no-op
    ├── user/
    │   └── UserAccountDeletionIntegrationTest.java                    # [MODIFICAR] Cubrir RF-05 grupos compartidos creados (GROUP_DELETED selectivo) y participados (MEMBER_LEFT + 2->1)
    └── notification/
        ├── NotificationContentFormatterTest.java                      # [MODIFICAR] Cubrir los 14 formateadores colaborativos y truncamiento <= 500
        ├── TaskNotificationRecipientResolverTest.java                 # [MODIFICAR] Individual vs compartido (asignado vs sin asignar -> empty)
        └── CollaborativeWebPushDeliveryIntegrationTest.java           # [CREAR] IT: TX1 -> AFTER_COMMIT HttpServer Web Push para INVITATION_RECEIVED y TASK_ASSIGNED + 410/5xx/VAPID off
```

---

## 4. Decisiones de Diseño y Alternativas Descartadas

| Decisión de Diseño | Opción Elegida | Alternativa Descartada | Justificación Técnica |
| :--- | :--- | :--- | :--- |
| **Desacoplamiento de notificaciones colaborativas y Web Push** | Puerto `CollaborationNotificationPort` (`shared/`) + `CollaborationNotificationAdapter` + `@TransactionalEventListener(AFTER_COMMIT)` en `notification/` | Inyectar `NotificationRepository` y `WebPushDeliveryDispatcher` directo en `group/`, `task/`, `tag/`, `user/` | Elimina ciclos de paquetes (`group <-> notification`, `task <-> notification`), garantiza commit TX1 antes de HTTP push (`COL-REQ-05`), evita enviar push si TX1 revierte, y mantiene la limpieza TX2 de `404`/`410`. |
| **Comunicación `group -> task` y `user -> group`** | Puertos `GroupTaskCollaborationPort` (en `group/`, implementado en `task/`) y `UserAccountCollaborationPort` (en `user/`, implementado en `group/`) | Inyectar `TaskRepository` en `GroupService` o `GroupRepository` en `UserService` | Preserva la dirección estricta `shared <- user <- group <- tag <- task <- notification` sin acoplamiento cíclico. |
| **Prevención de *deadlocks* multi-tabla** | Orden global fijo: `groups (id ASC) -> group_invitations (id ASC) -> tasks (id ASC)` | Bloquear primero `tasks` en `PATCH /assignee` y luego consultar/bloquear `groups` | Elimina completamente ciclos de espera cuando `PATCH /assignee` compite con `kick`/`leave`/`deleteGroup` o cuando `deleteAccount` procesa múltiples grupos compartidos. |
| **Expiración atómica sin duplicados (`INV-REQ-06`, `EC-05`)** | `UPDATE group_invitations SET status = 'EXPIRED', responded_at = :now WHERE id = :id AND status = 'PENDING' AND expires_at <= :now` (notifica solo si `rows == 1`) | Leer `status == PENDING` en JPA y luego guardar | Una actualización condicional a nivel PostgreSQL garantiza que exactamente un hilo (ya sea lazy `GET`/`accept`/`reject` o el job `db-scheduler`) gane la transición y emita `INVITATION_EXPIRED`. |
| **Distinción `{}` vs `{"assignedUserId": null}` (`ASN-REQ-01`)** | `UpdateTaskAssigneeRequest(PatchField<Long>)` + `UpdateTaskAssigneeRequestDeserializer` (Jackson 3) + esquema plano OpenAPI | `record UpdateTaskAssigneeRequest(Long assignedUserId)` sin deserializer | Con un `record` simple, `{}` y `{"assignedUserId": null}` deserializan ambos a `null`, haciendo imposible rechazar `{}` con `400 Error de validación`. `PatchField<Long>` reutiliza el patrón probado de `003`. |
| **Notificación `TASK_UPDATED` al borrar etiqueta de grupo (`COL-REQ-02`)** | Consulta nativa `JdbcTemplate` en `TagService.deleteGroupTag` antes de `tagRepository.delete(tag)` para obtener `(taskId, title, assignedUserId)` | Inyectar `TaskRepository` en `TagService` | Mantiene `tag <- task` 100% acíclico y obtiene en una sola consulta las tareas asignadas afectadas antes de que `ON DELETE CASCADE` elimine `task_tags`. |
| **Hydratación de `GET /api/v1/groups` sin N+1 (`SHG-REQ-01`, `02`)** | `SELECT m FROM GroupMembership m JOIN FETCH m.group g JOIN FETCH g.creator WHERE m.user.id = :userId` + 1 consulta batch `COUNT(m) GROUP BY m.group.id` | Contar miembros por cada grupo en un bucle (`N+1`) | 2 consultas constantes para cualquier página `1..50`, preservando orden Keyset `(is_personal DESC, created_at ASC, id ASC)`. |

---

## 5. Diseño Detallado de Componentes

### 5.1 Puertos Compartidos y Dominio de Grupos (`shared.notification`, `group`)

#### 5.1.1 `GroupRole`, `GroupType`, `GroupAccessContext` y `GroupAuthorizationService`
- **`GroupRole`:** `CREATOR`, `MANAGER`, `VISITOR`, con `isCreator()`, `isManagerOrCreator()`, `fromDbValue(String)`.
- **`GroupType`:** `INDIVIDUAL`, `SHARED`, con `fromMemberCount(int count)` (`count >= 2 ? SHARED : INDIVIDUAL`).
- **`GroupAuthorizationService`:**
  - `requireMember(Long groupId, Long userId)`: verifica existencia del grupo (`404` `"Grupo no encontrado"`), obtiene membresía (`403` si no es miembro) y `memberCount`, retorna `GroupAccessContext`.
  - `requireManagerOrCreator(Long groupId, Long userId)`: exige `role.isManagerOrCreator()` (`403` si `VISITOR` o no miembro).
  - `requireCreator(Long groupId, Long userId)`: exige `role.isCreator()` (`403` si `MANAGER`, `VISITOR` o no miembro).
  - `requireTaskCompletionPermission(Group group, Long assignedUserId, Long userId)`: obtiene membresía (`403` si no miembro); permite `CREATOR`/`MANAGER` siempre; si `VISITOR`, exige `assignedUserId != null && assignedUserId.equals(userId)` (`403` en caso contrario).

#### 5.1.2 `GroupResponse` y `GroupService` (`SHG-REQ-01`, `SHG-REQ-02`, `COL-REQ-03`)
- `GroupResponse(Long id, String name, boolean isPersonal, Long creatorId, GroupType type, int memberCount, GroupRole currentUserRole, Instant createdAt, Instant updatedAt)`.
- `listGroups(cursor, limit)`: consulta `GroupMembership` (`JOIN FETCH m.group g JOIN FETCH g.creator`) paginado por Keyset `limit + 1` con predicado `(g.isPersonal, g.createdAt, g.id)` y 1 consulta batch `countMembersByGroupIdIn(groupIds)`.
- `getGroup(groupId)`: usa `requireMember(groupId, userId)` (todos los miembros pueden leer).
- `renameGroup(groupId, request)`: usa `requireCreator(groupId, userId)` (`CREATOR` únicamente).
- `deleteGroup(groupId)`: bloquea `groups(groupId)` (`findByIdForUpdate`), valida `CREATOR` (`403`), valida `!isPersonal` (`409`), si `memberCount >= 2` obtiene miembros no-creadores y conteo `countAssignedTasksByMemberInGroup(groupId)` y emite `GROUP_DELETED` selectivo vía `CollaborationNotificationPort`; cancela jobs `task-due`, `task-reminder` y `group-invitation-expiration` para `groupId`; borra el grupo en cascada.

#### 5.1.3 `GroupMemberService` y `GroupMemberController` (`ROL-REQ-02`..`05`, `SHG-REQ-06`)
- `GET /api/v1/groups/{groupId}/members`: `requireMember(groupId, userId)` -> retorna `List<GroupMemberResponse>` ordenado `CASE WHEN m.role = 'CREATOR' THEN 0 ELSE 1 END, m.joinedAt ASC, m.user.id ASC` (para grupos individuales devuelve `[creator]`).
- `PATCH /api/v1/groups/{groupId}/members/{userId}/role`:
  1. Validación antes de BD (`COL-REQ-07`): `@Valid UpdateMemberRoleRequest` (rechaza `null` con `400 Error de validación`; JSON/enum inválido con `400 Solicitud inválida`) y si `request.role() == GroupRole.CREATOR` lanza `FieldValidationException` (`role`: `"El rol debe ser MANAGER o VISITOR"`).
  2. Bloquea `groups(groupId)` (`404` -> `403` `CREATOR` únicamente).
  3. Busca membresía de `userId` en `groupId` (`404` `"Miembro no encontrado en el grupo"`).
  4. Si `userId.equals(group.getCreator().getId())` -> `ResourceConflictException("El rol del creador del grupo no puede modificarse")` (`409`).
  5. Si el rol cambió: actualiza `membership.setRole(request.role().name())` y emite `ROLE_CHANGED` a `userId`. Si es igual: idempotente sin notificación.
- `DELETE /api/v1/groups/{groupId}/members/{userId}` (kick):
  1. Bloquea `groups(groupId)` (`404` -> `403` `CREATOR` únicamente).
  2. Si `userId.equals(creatorId)` -> `409` `"El creador no puede expulsarse ni abandonar el grupo; solo puede eliminarlo"`.
  3. Busca membresía de `userId` (`404` `"Miembro no encontrado en el grupo"`).
  4. `unassignMemberTasksAndCancelJobs(groupId, userId)` -> obtiene lista de tareas desasignadas.
  5. Elimina membresía (`delete` + `flush`).
  6. Si `countByGroupId(groupId) == 1`: llama `revertGroupToIndividualAndResyncCreatorJobs(groupId, group.getCreator(), now)` (Opción A: limpia asignados y reprograma alertas futuras del creador sin enviar `TASK_UNASSIGNED` al creador).
  7. Emite `MEMBER_KICKED` a `userId` y, por cada tarea desasignada en paso 4, `TASK_UNASSIGNED` a `userId`.
- `DELETE /api/v1/groups/{groupId}/members/me` (leave):
  1. Bloquea `groups(groupId)` (`404` -> `403` si no es miembro).
  2. Si `CREATOR` -> `409` `"El creador no puede abandonar el grupo; solo puede eliminarlo"`.
  3. `unassignMemberTasksAndCancelJobs(groupId, userId)`.
  4. Elimina membresía (`delete` + `flush`).
  5. Si `countByGroupId(groupId) == 1`: `revertGroupToIndividualAndResyncCreatorJobs(groupId, group.getCreator(), now)`.
  6. Emite `MEMBER_LEFT` a todos los miembros restantes del grupo (`member.userId != userId`).

#### 5.1.4 `GroupInvitationService`, `GroupInvitationExpirationHandler` y `GroupInvitationController` (`INV-REQ-01`..`07`)
- `expireInvitationIfDue(Long invitationId, Instant now)` (en `GroupInvitationExpirationHandler`):
  - Ejecuta `int updated = groupInvitationRepository.expireIfPendingAndDue(invitationId, now)` (`UPDATE group_invitations SET status = 'EXPIRED', responded_at = :now WHERE id = :id AND status = 'PENDING' AND expires_at <= :now`).
  - Solo si `updated == 1`: cancela `group-invitation-expire-{invitationId}` en `scheduled_tasks`, carga datos de la invitación (`group.name`, `group.creator.id`, `invitee.displayName`) y emite exactamente una notificación `INVITATION_EXPIRED` para `group.creator.id`.
  - Si `updated == 0`: `no-op`.
- `POST /api/v1/groups/{groupId}/invitations`: valida `CreateGroupInvitationRequest` (`identifier` trim `1..255`), bloquea `groups(groupId)` (`404` -> `403` `CREATOR`), valida `!isPersonal` (`409`), valida `memberCount < 5` (`409` `"El grupo está lleno"`), busca usuario exacto por `email` o `username` case-insensitive (`404` `"Usuario no encontrado"`), rechaza auto-invitación (`400` `"No puedes invitarte a ti mismo a un grupo"`), rechaza miembro existente (`409` `"El usuario ya es miembro de este grupo"`), aplica `expireInvitationIfDue` a cualquier `PENDING` vencida de `(groupId, inviteeId)`, rechaza si existe `PENDING` activa (`409` `"Ya existe una invitación pendiente para este usuario en este grupo"`), crea invitación `PENDING` (`expiresAt = now + 24h`), programa `group-invitation-expire-{id}`, emite `INVITATION_RECEIVED` (`referenceId = id`, + Web Push `AFTER_COMMIT`), retorna `201 Created`.
- `GET /api/v1/groups/{groupId}/invitations` (`CREATOR`) y `GET /api/v1/invitations` (invitado): aplican `expireInvitationIfDue` sobre invitaciones `PENDING` vencidas encontradas y retornan las `PENDING` vigentes ordenadas `createdAt DESC, id DESC`.
- `POST /api/v1/invitations/{invitationId}/accept`: lee invitación sin lock (`404` `"Invitación no encontrada"` -> `403` si `inviteeId != currentUserId`), bloquea `groups(invitation.group.id)` FIRST (`PESSIMISTIC_WRITE`), recarga invitación: si `PENDING` y `expiresAt <= now` -> `expireInvitationIfDue` + `409` `"La invitación ha caducado"`; si `status != PENDING` -> `409` `"La invitación ya no está pendiente"`; verifica `memberCount < 5` (`409` `"El grupo está lleno"`, sin alterar `PENDING`); si `memberCount == 1` ejecuta conversión `1 -> 2` (`cancelAllScheduledJobsForGroup` + tareas permanecen sin asignar); inserta membresía `VISITOR`, marca invitación `ACCEPTED` + `respondedAt = now`, cancela job de expiración, emite `INVITATION_ACCEPTED` al `CREATOR` y `MEMBER_JOINED` a todos los demás miembros (`userId != inviteeId`), retorna `200 OK`.
- `POST /api/v1/invitations/{invitationId}/reject`: valida `404` -> `403`, bloquea `groups(groupId)` FIRST, gestiona expirada (`409` `"La invitación ha caducado"`) / no pendiente (`409` `"La invitación ya no está pendiente"`), marca `REJECTED` + `respondedAt = now`, cancela job de expiración, emite `INVITATION_REJECTED` al `CREATOR`, retorna `200 OK`.

### 5.2 Asignación de Tareas, Permisos y Adaptaciones (`task`, `tag`, `notification`)

#### 5.2.1 `TaskAssigneeService` y `UpdateTaskAssigneeRequest` (`ASN-REQ-01`..`04`)
- `PATCH /api/v1/tasks/{taskId}/assignee` con `UpdateTaskAssigneeRequest(PatchField<Long> assignedUserId)`:
  1. Si `!request.assignedUserId().present()` (`{}`): lanza `FieldValidationException` (`assignedUserId`: `"El campo assignedUserId es obligatorio"` -> `400 Error de validación` + `invalidParams`).
  2. Lectura sin lock para obtener `groupId` (`404` `"Tarea no encontrada"`), luego bloquea `groups(groupId)` FIRST y `tasks(taskId)` SECOND (orden libre de *deadlocks*).
  3. Valida `CREATOR` o `MANAGER` en `groupId` (`403`), valida grupo compartido (`memberCount >= 2`, else `409` `"La asignación de tareas solo está disponible en grupos compartidos"`).
  4. Si `newAssigneeId != null`, valida membresía activa en `groupId` (`400` `"El usuario asignado debe ser miembro actual del grupo"`).
  5. Si `Objects.equals(previousAssigneeId, newAssigneeId)`: retorna `TaskResponse` idempotente sin notificaciones ni cambios.
  6. Actualiza `task.setAssignedUser(newAssignee)`, `task.setUpdatedAt(now)`, guarda, sincroniza `TaskScheduleSyncService.syncDueAndReminders(task, true, now)` (cancela todo si `null`, reprograma contra `newAssignee.timezone` si pendiente), emite `TASK_UNASSIGNED` a `previousAssignee` (si `!= null && != actorId`) y `TASK_ASSIGNED` (+ Web Push `AFTER_COMMIT`) a `newAssignee` (si `!= null && != actorId`).

#### 5.2.2 `TaskNotificationRecipientResolver` y `NotificationContentFormatter` (`ASN-REQ-05`, `COL-REQ-01`)
- **`TaskNotificationRecipientResolver`:** inyecta `GroupMembershipRepository` (con constructor alternativo para tests unitarios):
  - `boolean isShared = groupMembershipRepository.countByGroupId(task.getGroup().getId()) >= 2;`
  - Si `isShared`: `return Optional.ofNullable(task.getAssignedUser());` (`empty` si huérfana -> `no-op` en `DueNotificationJobService` y `ReminderNotificationJobService`!).
  - Si `!isShared`: `return Optional.ofNullable(task.getGroup().getCreator());`.
- **`NotificationContentFormatter`:** funciones puras en español (`<= 500` caracteres, normalización de saltos/tabs, truncamiento `"..."`) para los 14 nuevos `NotificationEventType`:
  - `INVITATION_RECEIVED`: `<inviterName> te ha invitado al grupo "<groupName>".` (Push title: `"Invitación a grupo"`).
  - `INVITATION_ACCEPTED`: `<inviteeName> aceptó tu invitación al grupo "<groupName>".`
  - `INVITATION_REJECTED`: `<inviteeName> rechazó tu invitación al grupo "<groupName>".`
  - `INVITATION_EXPIRED`: `La invitación enviada a <inviteeName> para el grupo "<groupName>" ha caducado.`
  - `MEMBER_JOINED`: `<memberName> se ha unido al grupo "<groupName>".`
  - `MEMBER_LEFT`: `<memberName> ha abandonado el grupo "<groupName>".`
  - `MEMBER_KICKED`: `Has sido expulsado del grupo "<groupName>".`
  - `ROLE_CHANGED`: `Tu rol en el grupo "<groupName>" cambió a <Gestor|Visitante>.`
  - `TASK_ASSIGNED`: `<actorName> te asignó la tarea "<taskTitle>" en el grupo "<groupName>".` (Push title: `"Nueva tarea asignada"`).
  - `TASK_UNASSIGNED`: `La tarea "<taskTitle>" del grupo "<groupName>" ya no está asignada a ti.`
  - `TASK_COMPLETION_CHANGED`: `<actorName> marcó como <completada|pendiente> tu tarea "<taskTitle>" en el grupo "<groupName>".`
  - `TASK_UPDATED`: `<actorName> modificó tu tarea "<taskTitle>" en el grupo "<groupName>".`
  - `TASK_DELETED`: `<actorName> eliminó tu tarea "<taskTitle>" del grupo "<groupName>".`
  - `GROUP_DELETED`:
    - `assignedCount == 0`: `El grupo "<groupName>" fue eliminado por su creador.`
    - `assignedCount == 1`: `El grupo "<groupName>" fue eliminado por su creador. Se eliminó 1 tarea que tenías asignada.`
    - `assignedCount > 1`: `El grupo "<groupName>" fue eliminado por su creador. Se eliminaron <N> tareas que tenías asignadas.`

---

## 6. Estrategia de Pruebas y Verificación

Todas las pruebas siguen el estándar del proyecto (JUnit 5 + AssertJ + Mockito para unitarias puras; `@SpringBootTest` + `Testcontainers` `postgres:alpine` + `MockMvc` + `HttpServer` local + `Awaitility` para integración; nunca H2 ni Supabase remoto):

1. **Pruebas Unitarias Puras:**
   - `GroupMapperTest`, `NotificationContentFormatterTest` (14 eventos colaborativos + truncamiento `<= 500`), `TaskNotificationRecipientResolverTest` (individual vs compartido asignado vs compartido sin asignar -> `empty`), `UpdateTaskAssigneeRequestDeserializerTest` (`{}` omitted vs `null` vs `Long` vs tipos inválidos).
2. **Pruebas de Integración (`Testcontainers` PostgreSQL + Flyway V1/V2/V3 + `ddl-auto=validate`):**
   - `ApplicationIntegrationTest`: Flyway V3 aplicada, `group_invitations` y `notifications.reference_id` presentes.
   - `GroupMemberAndLifecycleIntegrationTest`: `GroupResponse` (`type`, `memberCount`, `currentUserRole`), `GET /groups` Keyset por membresía (`Personal` primero), `GET /members` (`[creator]` en individual y ordenado en compartido), `PATCH /role` (validación `400`/`409`, `ROLE_CHANGED` solo si cambia), `DELETE /members/{id}` (kick + `MEMBER_KICKED` + `TASK_UNASSIGNED` + `2->1` Opción A), `DELETE /members/me` (leave + `409` creador + `MEMBER_LEFT` + `2->1` Opción A), y `DELETE /groups/{id}` compartido (`GROUP_DELETED` con detalle selectivo de tareas asignadas `EC-10`).
   - `GroupInvitationIntegrationTest`: `POST`/`GET /groups/{id}/invitations`, `GET /invitations`, `POST /accept` (`1->2` cancelando jobs `EC-01`, carrera concurrente por el 5to cupo `EC-03`), `POST /reject`, reinvitación inmediata tras rechazo/expulsión/caducidad (`EC-04`), expiración perezosa atómica sin duplicados (`EC-05`), `Personal` `409` (`EC-09`), auto-invitación `400`, usuario inexistente `404`, `identifier > 255` `400`.
   - `InvitationExpirationSchedulerIntegrationTest` (`db-scheduler.enabled=true`, `@DirtiesContext(AFTER_CLASS)`): disparo real del job `group-invitation-expiration` con `Awaitility` y garantía de cero duplicados frente a consulta perezosa.
   - `SharedGroupPermissionsIntegrationTest`: matriz cerrada `RF-09` completa para `CREATOR`, `MANAGER`, `VISITOR` y no-miembro sobre tareas, subtareas (`/completion` visitante asignado vs no asignado `EC-06`), recordatorios, etiquetas (incl. `DELETE /groups/{id}/tags/{tagId}` emitiendo `TASK_UPDATED`), `move`/`copy` `409` en compartidos (`EC-12`), y no-op `PATCH` sin notificaciones (`EC-11`).
   - `TaskAssignmentIntegrationTest`: `PATCH /tasks/{id}/assignee` (`{}` `400` vs `null` vs miembro vs no miembro `400` vs grupo individual `409`), `POST /groups/{id}/tasks` con `assignedUserId`, recálculo de jobs por `ZoneId` del asignado (`EC-07`), tarea sin asignar con recordatorios (`EC-08`), y `no-op` en `DueNotificationJobService`/`ReminderNotificationJobService` para tareas huérfanas.
   - `UserAccountDeletionIntegrationTest`: `DELETE /users/me` como creador de grupos compartidos (`GROUP_DELETED` selectivo) y miembro de grupos compartidos (`MEMBER_LEFT` + desasignación + `2->1` Opción A + limpieza de jobs `group-invitation-expiration`, `EC-10`).
   - `CollaborativeWebPushDeliveryIntegrationTest`: `HttpServer` local + claves VAPID reales verificando Web Push `AFTER_COMMIT` para `INVITATION_RECEIVED` (`taskId = null`, `referenceId = invitationId`) y `TASK_ASSIGNED`, limpieza TX2 `410`, tolerancia `500`/VAPID off (`EC-13`).
   - `OpenApiContractIntegrationTest`: versión `1.2.0`, 9 nuevas rutas, `UpdateTaskAssigneePatchRequest`, `403` en `GET`, y prohibición vigente de conceptos fuera de alcance.
3. **Verificación Final:**
   - `./mvnw spotless:apply` -> `./mvnw spotless:check compile test-compile` -> `./mvnw test` (100% verde).

---

## 7. Mapa de Cobertura de Requisitos

| Componente / Bloque | Requisitos Cubiertos |
| :--- | :--- |
| `V3__add_shared_groups_invitations.sql` + `GroupInvitation` + `Notification.referenceId` | `INV-REQ-01`..`07`, `COL-REQ-01`, `RNF-19`, `RNF-20` |
| `GroupAuthorizationService` + `GroupResponse` + `GroupService` + `GroupRepository` | `SHG-REQ-01`..`04`, `SHG-REQ-07`, `ROL-REQ-01`, `COL-REQ-03`, `RNF-04` |
| `GroupMemberService` + `GroupMemberController` + `TaskGroupCollaborationAdapter` | `SHG-REQ-05`, `SHG-REQ-06`, `ROL-REQ-02`..`05`, `EC-01`, `EC-02`, `EC-09`, `COL-REQ-08` |
| `GroupInvitationService` + `GroupInvitationExpirationHandler` + `GroupInvitationController` + `NotificationSchedulerConfig` | `INV-REQ-01`..`07`, `SHG-REQ-05`, `SHG-REQ-07`, `EC-01`, `EC-03`..`05`, `EC-09`, `COL-REQ-05`..`08` |
| `TaskService` + `TaskQueryRepositoryImpl` + `SubtaskService` + `TaskReminderService` + `TagService` | `SHG-REQ-03`, `SHG-REQ-04`, `ROL-REQ-01`, `ROL-REQ-06`, `COL-REQ-02`, `EC-06`, `EC-11`, `EC-12` |
| `TaskAssigneeService` + `TaskScheduleSyncService` + `TaskNotificationRecipientResolver` | `ASN-REQ-01`..`05`, `EC-07`, `EC-08`, `EC-09`, `RNF-20` |
| `GroupAccountDeletionAdapter` + `UserService` | `COL-REQ-04`, `SHG-REQ-06`, `EC-10` |
| `CollaborationNotificationAdapter` + `WebPushAfterCommitListener` + `NotificationContentFormatter` | `COL-REQ-01`..`05`, `EC-13`, `RNF-14` |
| `OpenApiConfig` + `OpenApiContractIntegrationTest` | Contrato OpenAPI 3 `v1.2.0` + `ProblemDetailResponse` |
