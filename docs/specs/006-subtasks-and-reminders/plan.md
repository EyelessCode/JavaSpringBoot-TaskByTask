# Plan Técnico de Implementación: 006-subtasks-and-reminders (Subtareas y Recordatorios Previos)

**Fase:** 006-subtasks-and-reminders  
**Estado:** completed  
**Fecha:** 2026-12-28  
**Autor:** SDD Planner Agent  
**Referencias:**
- `docs/specs/006-subtasks-and-reminders/spec.md` (`SUB-REQ-01` a `SUB-REQ-15`, `REM-REQ-01` a `REM-REQ-20`, `SRM-REQ-01` a `SRM-REQ-05`, `EC-01` a `EC-13`)
- `docs/specs/003-tasks-and-tags/spec.md` y `plan.md` (Modelo `Task`, `TaskDueSchedulePort`, bloqueo pesimista y paginación Keyset)
- `docs/specs/004-notifications/spec.md` y `plan.md` (`DueNotificationJobService`, `NotificationSchedulerConfig`, `NotificationContentFormatter`, RFC 8291/8292 y aislamiento TX1/HTTP/TX2)
- `docs/constitution.md` (Principios 1 a 6)
- `AGENTS.md` (Convenciones Pure Java 21, domain rules, política *ask-first* para migraciones Flyway)
- `src/main/resources/db/migration/V1__init_schema.sql` (Esquema base inmutable)

---

## 1. Resumen Ejecutivo y Enfoque de Diseño

El módulo **006-subtasks-and-reminders** extiende el backend del MVP (`v1.0.1`) con subtareas de un solo nivel (`RF-18`) y recordatorios previos fijos (`RF-20`) preservando la arquitectura Package-by-Feature en Java 21 puro, `spring.jpa.hibernate.ddl-auto=validate`, cero nuevas dependencias en `pom.xml`, cero cambios en `SecurityConfig` (ya contempla autenticación + CSRF para `GET`/`POST`/`PUT`/`PATCH`/`DELETE`), y retrocompatibilidad aditiva sobre los contratos REST existentes.

El diseño técnico se sustenta en seis pilares:

1. **Migración Flyway aditiva y no destructiva (`V2__add_subtasks_and_reminders.sql` — *Ask-First*):**
   Siguiendo las mejores prácticas de PostgreSQL/Supabase (`BIGINT GENERATED ALWAYS AS IDENTITY`, claves foráneas indexadas para JOINs y `ON DELETE CASCADE`, restricciones `CHECK` alineadas con el Apéndice B), se agregan las tablas `subtasks` y `task_reminders` en el esquema `public` sin modificar ninguna tabla ni migración de `V1__init_schema.sql`. La creación del archivo SQL requiere aprobación explícita del usuario conforme a `AGENTS.md`.
2. **Dependencia acíclica entre paquetes verticales (`shared <- user <- group <- tag <- task <- notification`):**
   - `task/` aloja las entidades (`Subtask`, `TaskReminder`, `ReminderOffset`), repositorios, puertos de programación (`TaskReminderSchedulePort`, `JdbcTaskReminderScheduleAdapter`), coordinación de agenda (`TaskScheduleSyncService`), servicios (`SubtaskService`, `TaskReminderService`) y controladores REST (`/api/v1/tasks/{taskId}/subtasks/**` y `/api/v1/tasks/{taskId}/reminders/**`), junto con la extensión aditiva de `TaskResponse`, `CreateTaskRequest`, `TaskMapper` y `TaskService`.
   - `notification/` depende unidireccionalmente de `task/` (`Task`, `TaskRepository`, `TaskReminder`, `TaskReminderRepository`, `ReminderOffset`, `TaskDueSchedulePort`, `TaskReminderSchedulePort`) y aloja el consumidor `db-scheduler` `"task-reminder-notification"` (`ReminderNotificationJobService`), la resolución compartida de destinatarios (`TaskNotificationRecipientResolver`, `RNF-20`), el despachador Web Push compartido (`WebPushDeliveryDispatcher`), el formateo español de recordatorios (`NotificationContentFormatter`) y `NotificationEventType.TASK_REMINDER`. Cero dependencias circulares.
3. **Serialización de concurrencia vía bloqueo pesimista de la tarea padre (`SRM-REQ-05`, `RNF-17`):**
   Todas las mutaciones sobre subtareas (`POST`, `PATCH`, `PATCH /completion`, `DELETE`), recordatorios (`POST`, `PUT`, `DELETE`), completado de tarea (`PATCH /tasks/{taskId}/completion`), copia de tarea (`POST /tasks/{taskId}/copy`) y borrado de tarea (`DELETE /tasks/{taskId}`) adquieren `LockModeType.PESSIMISTIC_WRITE` (`TaskRepository.findByIdForUpdate`) sobre la fila padre de `tasks`. Esto garantiza atomicidad en el tope de 25 subtareas (`EC-05`), consistencia del invariante padre-subtareas (`EC-01`..`EC-04`), instantánea consistente en `/copy` (`SUB-REQ-14`, `REM-REQ-12`) y cero riesgo de *deadlock* (siempre se bloquea una única fila de `tasks`).
4. **Hidratación batch sin N+1 en listados Keyset (`SUB-REQ-01`, `RNF-01`, `RNF-04`):**
   `TaskService.executeTaskListing(...)` mantiene paginación Keyset $O(1)$ (`limit + 1`) y carga `tags`, `subtasks` (`findByTaskIdInOrderByCreatedAtAscIdAsc`) y `reminders` (`findByTaskIdIn`) en 3 consultas batch `IN :taskIds` constantes independientemente del tamaño de página (`1..50`), ordenando `reminders` en memoria por `ReminderOffset::sortOrder` y computando `triggerAt` dinámicamente según el `ZoneId` del usuario.
5. **Reutilización limpia del pipeline de notificaciones (`TX1 -> HTTP best-effort -> TX2`) y frontera `RNF-20`:**
   Se extrae `TaskNotificationRecipientResolver` (compartido por `DueNotificationJobService` y `ReminderNotificationJobService`) para centralizar la resolución de destinatario (`assignedUser != null ? assignedUser : group.creator`, preparado para retornar `Optional.empty()` en tareas huérfanas de grupos compartidos en `007`) y `WebPushDeliveryDispatcher` (compartido para cifrado RFC 8291, firma VAPID RFC 8292, envío HTTP fuera de transacción y limpieza TX2 de suscripciones `404`/`410`). `NotificationSchedulerConfig` registra `"task-reminder-notification"` como `CustomTask<Void>` con soporte atómico de reprogramación `operations.reschedule(...)` (`REM-REQ-17`) y `no-op` limpio cuando `now >= dueInstant` o falta destinatario (`REM-REQ-15`).
6. **Limpieza transaccional de `scheduled_tasks` en todas las rutas de borrado (`REM-REQ-13`, `EC-12`):**
   `TaskService.deleteTask`, `GroupService.deleteGroup` y `UserService.deleteAccount` eliminan transaccionalmente tanto los jobs `task-due-notification` como todos los jobs `task-reminder-notification` asociados a las tareas eliminadas antes del borrado en cascada, sin dejar trabajos huérfanos.

---

## 2. Propuesta de Migración Flyway Aditiva (`V2__add_subtasks_and_reminders.sql`)

> **Frontera *Ask-First* (`AGENTS.md`):** El archivo `src/main/resources/db/migration/V2__add_subtasks_and_reminders.sql` **no** debe crearse hasta contar con aprobación explícita del usuario sobre el DDL propuesto a continuación.

```sql
-- ============================================================================
-- V2__add_subtasks_and_reminders.sql — Subtasks (RF-18) & Pre-Due Reminders (RF-20)
-- Target: PostgreSQL 15+ (Supabase "public" schema)
-- Policy: Strictly additive, non-destructive, FK-indexed, ddl-auto=validate compatible
-- ============================================================================

-- ----------------------------------------------------------------------------
-- 1. SUBTASKS (Single-level checklist per task, RF-18, Appendix B)
-- ----------------------------------------------------------------------------
CREATE TABLE subtasks (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    task_id BIGINT NOT NULL REFERENCES tasks(id) ON DELETE CASCADE,
    title VARCHAR(50) NOT NULL,
    completed BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT chk_subtasks_title_len CHECK (char_length(TRIM(title)) >= 1 AND char_length(TRIM(title)) <= 50)
);

-- Leading task_id indexes the FK (fast JOINs & ON DELETE CASCADE) and covers deterministic ordering
CREATE INDEX idx_subtasks_task_order ON subtasks (task_id, created_at ASC, id ASC);

-- ----------------------------------------------------------------------------
-- 2. TASK REMINDERS (Up to 5 fixed non-customizable offsets, RF-20, Appendix B)
-- ----------------------------------------------------------------------------
CREATE TABLE task_reminders (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    task_id BIGINT NOT NULL REFERENCES tasks(id) ON DELETE CASCADE,
    reminder_offset VARCHAR(20) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT chk_task_reminders_offset CHECK (
        reminder_offset IN ('MINUTES_15', 'MINUTES_30', 'HOURS_1', 'HOURS_6', 'DAYS_1')
    ),
    -- Leading task_id indexes the FK and enforces uniqueness (at most 5 rows per task)
    CONSTRAINT uq_task_reminders_task_offset UNIQUE (task_id, reminder_offset)
);
```

**Notas de cumplimiento PostgreSQL/Supabase:**
- Ninguna tabla de `V1__init_schema.sql` se modifica; cero migraciones destructivas (`RNF-20`).
- Todas las claves foráneas (`subtasks.task_id`, `task_reminders.task_id`) cuentan con índice con `task_id` como columna líder (`idx_subtasks_task_order` y el índice B-tree implícito de `uq_task_reminders_task_offset`), evitando *sequential scans* en JOINs, cargas batch `IN (...)` y `ON DELETE CASCADE`.
- `task_reminders` no persiste `trigger_at` para evitar timestamps obsoletos ante cambios de zona horaria; el instante UTC se calcula siempre de forma pura desde `(due_date, due_time, reminder_offset, userZone)`.

---

## 3. Inventario de Archivos Afectados

```
JavaSpringBoot-TaskByTask/
├── src/main/resources/db/migration/
│   └── V2__add_subtasks_and_reminders.sql                             # [CREAR — ASK-FIRST] Tablas subtasks y task_reminders
├── src/main/java/com/eyelesscode/task_by_task/
│   ├── shared/
│   │   ├── time/
│   │   │   └── DateTimeProvider.java                                  # [MODIFICAR] Añadir calculateDueInstant(dueDate, dueTime, zone)
│   │   └── config/
│   │       └── OpenApiConfig.java                                     # [MODIFICAR] Versión 1.1.0 y descripción con subtareas/recordatorios
│   ├── group/
│   │   └── GroupService.java                                          # [MODIFICAR] Limpiar jobs task-reminder-notification al borrar grupo
│   ├── user/
│   │   └── UserService.java                                           # [MODIFICAR] Limpiar jobs task-reminder-notification al borrar cuenta
│   ├── task/
│   │   ├── SubtaskTitleRules.java                                     # [CREAR] Constantes 1..50, máx. 25 y mensajes en español
│   │   ├── Subtask.java                                               # [CREAR] Entidad JPA tabla `subtasks`
│   │   ├── SubtaskRepository.java                                     # [CREAR] Consultas por taskId, batch IN, count y bulk update completed
│   │   ├── SubtaskMapper.java                                         # [CREAR] Función pura Subtask -> SubtaskResponse
│   │   ├── SubtaskService.java                                        # [CREAR] CRUD subtareas + máquina de estados bidireccional RF-18
│   │   ├── SubtaskController.java                                     # [CREAR] REST /api/v1/tasks/{taskId}/subtasks/**
│   │   ├── ReminderOffset.java                                        # [CREAR] Enum 5 offsets fijos + calculateTriggerInstant(date, time, zone)
│   │   ├── TaskReminder.java                                          # [CREAR] Entidad JPA tabla `task_reminders`
│   │   ├── TaskReminderRepository.java                                # [CREAR] Consultas por taskId, batch IN, lookup (taskId, offset), delete
│   │   ├── TaskReminderMapper.java                                    # [CREAR] Función pura TaskReminder + dueDate/dueTime/zone -> ReminderResponse
│   │   ├── TaskReminderSchedulePort.java                              # [CREAR] Puerto scheduled_tasks para task-reminder-notification
│   │   ├── JdbcTaskReminderScheduleAdapter.java                       # [CREAR] UPSERT/DELETE JDBC sobre PK (task_name, task_instance)
│   │   ├── TaskScheduleSyncService.java                               # [CREAR] Coordinador único de sync task-due + task-reminder
│   │   ├── TaskReminderService.java                                   # [CREAR] GET/POST/PUT/DELETE recordatorios + validaciones RF-20
│   │   ├── TaskReminderController.java                                # [CREAR] REST /api/v1/tasks/{taskId}/reminders/**
│   │   ├── TaskMapper.java                                            # [MODIFICAR] Incluir subtasks y reminders en TaskResponse
│   │   ├── TaskService.java                                           # [MODIFICAR] Create opcional, batch hydration, PATCH/completion/copy/delete sync
│   │   └── dto/
│   │       ├── CreateTaskRequest.java                                 # [MODIFICAR] Campos opcionales subtasks y reminders + trim()
│   │       ├── TaskResponse.java                                      # [MODIFICAR] Campos aditivos subtasks y reminders (default [])
│   │       ├── SubtaskResponse.java                                   # [CREAR] record(id, taskId, title, completed, createdAt, updatedAt)
│   │       ├── CreateSubtaskRequest.java                              # [CREAR] record(title) con trim() + @NotBlank/@Size(1..50)
│   │       ├── UpdateSubtaskRequest.java                              # [CREAR] record(title) con trim() + @NotBlank/@Size(1..50)
│   │       ├── UpdateSubtaskCompletionRequest.java                    # [CREAR] record(@NotNull Boolean completed)
│   │       ├── ReminderResponse.java                                  # [CREAR] record(id, taskId, offset, triggerAt, createdAt)
│   │       ├── AddTaskReminderRequest.java                            # [CREAR] record(@NotNull ReminderOffset offset)
│   │       └── ReplaceTaskRemindersRequest.java                       # [CREAR] record(@NotNull List<@NotNull ReminderOffset> offsets)
│   └── notification/
│       ├── NotificationEventType.java                                 # [MODIFICAR] Añadir TASK_REMINDER
│       ├── NotificationContentFormatter.java                          # [MODIFICAR] Añadir REMINDER_PUSH_NOTIFICATION_TITLE y formatTaskReminderContent
│       ├── TaskNotificationRecipientResolver.java                     # [CREAR] Resolución de destinatario RNF-20 (due + reminder)
│       ├── WebPushDeliveryDispatcher.java                             # [CREAR] Despacho Web Push RFC 8291/8292 + TX2 limpieza 404/410 compartido
│       ├── DueNotificationJobService.java                             # [MODIFICAR] Reutilizar TaskNotificationRecipientResolver y WebPushDeliveryDispatcher
│       ├── ReminderNotificationJobService.java                        # [CREAR] Orquestador TX1 -> push -> TX2 para task-reminder-notification
│       └── NotificationSchedulerConfig.java                           # [MODIFICAR] Registrar CustomTask<Void> taskReminderNotificationTask
└── src/test/java/com/eyelesscode/task_by_task/
    ├── shared/
    │   ├── ApplicationIntegrationTest.java                            # [MODIFICAR] Verificar migración V2 y tablas subtasks/task_reminders
    │   └── security/
    │       └── OpenApiContractIntegrationTest.java                    # [MODIFICAR] Verificar versión 1.1.0, 5 nuevas rutas y 403 GET
    ├── group/
    │   └── GroupRenameAndDeleteIntegrationTest.java                   # [MODIFICAR] Verificar limpieza de task-reminder-notification al borrar grupo
    ├── user/
    │   └── UserAccountDeletionIntegrationTest.java                    # [MODIFICAR] Verificar limpieza de task-reminder-notification al borrar cuenta
    ├── task/
    │   ├── ReminderOffsetTest.java                                    # [CREAR] Unit: 5 offsets, DST DAYS_1, sortOrder y etiquetas en español
    │   ├── TaskMapperTest.java                                        # [MODIFICAR] Cubrir subtasks y reminders en TaskResponse
    │   ├── SubtaskAndReminderMapperTest.java                          # [CREAR] Unit: SubtaskMapper, TaskReminderMapper y DTOs
    │   ├── TaskScheduleSyncServiceTest.java                           # [CREAR] Unit: sincronización combinada due + reminders (completado/reapertura/fechas)
    │   ├── SubtaskLifecycleIntegrationTest.java                       # [CREAR] IT: RF-18 completo, EC-01..EC-05, concurrencia 25, copia/movimiento/borrado
    │   └── TaskReminderIntegrationTest.java                           # [CREAR] IT: RF-20 completo, EC-06..EC-12, PATCH/PUT/POST/DELETE, seguridad/CSRF
    └── notification/
        ├── NotificationContentFormatterTest.java                      # [MODIFICAR] Cubrir formatTaskReminderContent (5 offsets, 24H/12H, <= 500)
        ├── TaskNotificationRecipientResolverTest.java                 # [CREAR] Unit: RNF-20 recipient resolution (assignedUser vs creator)
        ├── ReminderNotificationJobServiceTest.java                    # [CREAR] Unit: REM-REQ-14..18, no-op (now >= dueInstant, vacío, borrado), reschedule
        ├── ReminderNotificationDeliveryIntegrationTest.java           # [CREAR] IT: TX1 + HttpServer Web Push RFC 8291/8292 + TX2 404/410 + VAPID off
        └── ReminderSchedulerIntegrationTest.java                      # [CREAR] IT: db-scheduler enabled=true disparando y reprogramando task-reminder-notification
```

---

## 4. Decisiones de Diseño y Alternativas Descartadas

| Decisión de Diseño | Opción Elegida | Alternativa Descartada | Justificación Técnica |
| :--- | :--- | :--- | :--- |
| **Ubicación de Subtareas y Recordatorios** | Paquete `task/` para CRUD/estado/schedule + paquete `notification/` para ejecución del job y entrega push/in-app | Crear paquetes separados `subtask/` y `reminder/` | Evita ciclos bidireccionales (`task <-> subtask`, `task <-> reminder`) porque `TaskService` hidrata `TaskResponse`, sincroniza completado y duplica en `/copy`. Mantiene el grafo acíclico `shared <- user <- group <- tag <- task <- notification`. |
| **Persistencia de `triggerAt` en `task_reminders`** | Calcular `triggerAt` dinámicamente desde `(due_date, due_time, reminder_offset, userZone)` | Almacenar columna `trigger_at TIMESTAMPTZ` en `task_reminders` | Alineado con el Apéndice B del SRS (`Recordatorio: Tarea, antelación`) y con el cálculo dinámico de `overdue`. Evita desincronización silenciosa si el usuario cambia de zona horaria o edita `dueDate`/`dueTime`. |
| **Deduplicación de `reminders` / `offsets` (`REM-REQ-03`, `REM-REQ-08`)** | `@NotNull` en elementos sin `@Size(max = 5)` sobre la lista cruda + deduplicación en servicio mediante `LinkedHashSet` | `@Size(max = 5)` en la lista cruda antes de deduplicar | Al existir solo 5 valores de `ReminderOffset`, validar primero que no haya `null` ni valores desconocidos y deduplicar después garantiza `<= 5` valores únicos sin rechazar falsamente peticiones con duplicados repetidos (`spec.md` §2.1, `REM-REQ-03`, `REM-REQ-08`). |
| **Separación `PATCH .../subtasks/{id}` vs `PATCH .../subtasks/{id}/completion`** | Dos endpoints dedicados: título (`PATCH /{subtaskId}`) y completado (`PATCH /{subtaskId}/completion`) | Un único `PATCH /{subtaskId}` con ambos campos | Refleja la separación de `TaskController` y prepara directamente `RF-09` (`007-shared-groups-and-collaboration`), donde un Visitante asignado puede marcar subtareas pero no renombrarlas ni borrarlas (`RNF-20`). |
| **Coordinador `TaskScheduleSyncService`** | Servicio interno en `task/` que encapsula `TaskDueSchedulePort`, `TaskReminderSchedulePort` y `TaskReminderRepository` | Duplicar lógica de sincronización en `TaskService`, `SubtaskService` y `TaskReminderService` | Garantiza una única implementación de `TSK-REQ-11`, `REM-REQ-10` y `REM-REQ-11` en todas las transiciones (edición, completado/desmarcado directo o por subtareas, copia y borrado). |
| **Limpieza de `scheduled_tasks` en `GroupService` y `UserService`** | Borrar por `task_name = 'task-due-notification'` y `task_name = 'task-reminder-notification'` usando `split_part(task_instance, '-', 3) IN (SELECT t.id::text ...)` | Hacer `JOIN task_reminders` o `LIKE 'task-reminder-' || t.id || '%'` | `split_part('task-reminder-42-MINUTES_15', '-', 3)` devuelve exactamente `'42'` sin colisión `1` vs `10`, sin escapes `LIKE`, y elimina jobs incluso si existiera algún registro en vuelo. |
| **Compartir entrega Web Push y resolución `RNF-20`** | Extraer `TaskNotificationRecipientResolver` y `WebPushDeliveryDispatcher` usados por `DueNotificationJobService` y `ReminderNotificationJobService` | Copiar y pegar el bucle HTTP/cifrado/TX2 de `DueNotificationJobService` | Elimina duplicación crítica en criptografía RFC 8291/8292 y limpieza TX2 `404`/`410`, y prepara un único punto de extensión para `007-shared-groups-and-collaboration`. |
| **Bloqueo en `POST /api/v1/tasks/{taskId}/copy`** | Cambiar lectura de origen a `taskRepository.findByIdForUpdate(taskId)` (`PESSIMISTIC_WRITE`) | `findByIdWithGroupAndCreator` sin bloqueo | Evita leer una instantánea inconsistente bajo `READ COMMITTED` si otra petición muta `completed`, subtareas o recordatorios en paralelo (`SUB-REQ-14`, `REM-REQ-12`, `SRM-REQ-05`). |

---

## 5. Diseño Detallado de Componentes

### 5.1 Funciones Puras, Reglas de Dominio y Mapeadores

#### 5.1.1 `DateTimeProvider` (`shared.time`)
Añadir función pura:
```java
public Instant calculateDueInstant(LocalDate dueDate, LocalTime dueTime, ZoneId userZone) {
    Objects.requireNonNull(dueDate, "dueDate must not be null");
    Objects.requireNonNull(dueTime, "dueTime must not be null");
    Objects.requireNonNull(userZone, "userZone must not be null");
    return ZonedDateTime.of(dueDate, dueTime, userZone).toInstant().truncatedTo(ChronoUnit.MICROS);
}
```
Utilizada por `ReminderNotificationJobService` (`!now.isBefore(dueInstant)` -> `no-op` per `REM-REQ-15`) y de forma coherente con `ReminderOffset`.

#### 5.1.2 `ReminderOffset` (`task`)
Enum con los 5 valores fijos, orden determinista `sortOrder` (`1..5`), etiqueta en español (`spanishLabel`) y cálculo puro de `triggerAt` inyectando `dueDate`, `dueTime`, `userZone`:
- `MINUTES_15(1, "15 minutos antes")` -> `dueZdt.minusMinutes(15)`
- `MINUTES_30(2, "30 minutos antes")` -> `dueZdt.minusMinutes(30)`
- `HOURS_1(3, "1 hora antes")` -> `dueZdt.minusHours(1)`
- `HOURS_6(4, "6 horas antes")` -> `dueZdt.minusHours(6)`
- `DAYS_1(5, "1 día antes")` -> `dueZdt.minusDays(1)` (conserva la hora local de pared ante cambios DST, `EC-10`)
- `calculateTriggerInstant(LocalDate dueDate, LocalTime dueTime, ZoneId userZone)` retorna `Instant` truncado a `ChronoUnit.MICROS`.

#### 5.1.3 `SubtaskTitleRules` (`task`)
Constantes públicas compartidas:
- `MIN_LENGTH = 1`, `MAX_LENGTH = 50`, `MAX_SUBTASKS_PER_TASK = 25`
- `REQUIRED_MESSAGE = "El título de la subtarea es obligatorio"`
- `LENGTH_MESSAGE = "El título de la subtarea debe tener entre 1 y 50 caracteres"`
- `MAX_COUNT_MESSAGE = "Una tarea no puede tener más de 25 subtareas."`

#### 5.1.4 Mapeadores Puros (`SubtaskMapper`, `TaskReminderMapper`, `TaskMapper`)
- `SubtaskMapper.toResponse(Subtask)` -> `SubtaskResponse(id, taskId, title, completed, createdAt, updatedAt)`.
- `TaskReminderMapper.toResponse(TaskReminder, LocalDate dueDate, LocalTime dueTime, ZoneId userZone)` -> `ReminderResponse(id, taskId, offset, triggerAt, createdAt)`.
- `TaskMapper.toResponse(Task, List<TagResponse>, List<SubtaskResponse>, List<ReminderResponse>, DateTimeProvider, ZoneId, Instant)` -> construye `TaskResponse` con `tags`, `subtasks` y `reminders` inmutables (default `List.of()`).

### 5.2 Persistencia y Repositorios (`task`)

#### 5.2.1 `Subtask` y `SubtaskRepository`
- Entidad `Subtask` (`@Table(name = "subtasks")`): `id`, `task` (`@ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "task_id", nullable = false)`), `title` (`VARCHAR(50)`), `completed` (`boolean`), `createdAt`, `updatedAt`.
- `SubtaskRepository`:
  - `List<Subtask> findByTaskIdOrderByCreatedAtAscIdAsc(Long taskId);`
  - `List<Subtask> findByTaskIdInOrderByCreatedAtAscIdAsc(Collection<Long> taskIds);` (batch sin N+1)
  - `@Query("SELECT s FROM Subtask s JOIN FETCH s.task t JOIN FETCH t.group g JOIN FETCH g.creator WHERE s.id = :subtaskId") Optional<Subtask> findByIdWithTaskGroupAndCreator(@Param("subtaskId") Long subtaskId);`
  - `long countByTaskId(Long taskId);`
  - `long countByTaskIdAndCompletedFalse(Long taskId);`
  - `@Modifying(clearAutomatically = true, flushAutomatically = true) @Query("UPDATE Subtask s SET s.completed = :completed, s.updatedAt = :updatedAt WHERE s.task.id = :taskId AND s.completed <> :completed") int updateCompletedByTaskId(@Param("taskId") Long taskId, @Param("completed") boolean completed, @Param("updatedAt") Instant updatedAt);`

#### 5.2.2 `TaskReminder` y `TaskReminderRepository`
- Entidad `TaskReminder` (`@Table(name = "task_reminders")`): `id`, `task` (`@ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "task_id", nullable = false)`), `offset` (`@Enumerated(EnumType.STRING) @Column(name = "reminder_offset", nullable = false, length = 20)`), `createdAt`.
- `TaskReminderRepository`:
  - `List<TaskReminder> findByTaskId(Long taskId);`
  - `List<TaskReminder> findByTaskIdIn(Collection<Long> taskIds);` (batch sin N+1)
  - `Optional<TaskReminder> findByTaskIdAndOffset(Long taskId, ReminderOffset offset);`
  - `boolean existsByTaskIdAndOffset(Long taskId, ReminderOffset offset);`
  - `void deleteByTaskId(Long taskId);`

### 5.3 Puerto de Programación y Coordinación (`TaskReminderSchedulePort`, `TaskScheduleSyncService`)

- **`TaskReminderSchedulePort`:**
  - `String TASK_NAME = "task-reminder-notification";`
  - `String INSTANCE_PREFIX = "task-reminder-";`
  - `static String instanceId(Long taskId, ReminderOffset offset)` -> `"task-reminder-" + taskId + "-" + offset.name()`.
  - `void scheduleOrReschedule(Long taskId, ReminderOffset offset, Instant executionTime);`
  - `void cancel(Long taskId, ReminderOffset offset);`
  - `void cancelAllForTask(Long taskId);`
- **`JdbcTaskReminderScheduleAdapter`:**
  - UPSERT idéntico al de `JdbcTaskDueScheduleAdapter` sobre PK `(task_name, task_instance)`.
  - `cancel(taskId, offset)`: `DELETE FROM scheduled_tasks WHERE task_name = ? AND task_instance = ?`.
  - `cancelAllForTask(taskId)`: `DELETE FROM scheduled_tasks WHERE task_name = ? AND task_instance LIKE ?` con `INSTANCE_PREFIX + taskId + "-%"` (el guion final evita colisiones de prefijo como `1` vs `10`).
- **`TaskScheduleSyncService`:**
  - `syncDueAndReminders(Task task, ZoneId userZone, Instant now)`:
    - Sincroniza `task-due-{taskId}` estrictamente según `TSK-REQ-11` (`DateTimeProvider.calculateDueTriggerInstant`).
    - Sincroniza `task-reminder-{taskId}-*`: si `task.isCompleted()` -> `cancelAllForTask(taskId)`; si `dueDate == null || dueTime == null` -> `cancelAllForTask(taskId)` + `taskReminderRepository.deleteByTaskId(taskId)` (`REM-REQ-10`); si pendiente y con fecha+hora -> para cada `TaskReminder` persistido calcula `triggerAt`, programa si `triggerAt.isAfter(now)` o cancela si `!triggerAt.isAfter(now)`.
  - `cancelAllJobsForTask(Long taskId)`: cancela `taskDueSchedulePort.cancel(taskId)` y `taskReminderSchedulePort.cancelAllForTask(taskId)`.
- **`GroupService.deleteGroup` y `UserService.deleteAccount` (`REM-REQ-13`, `EC-12`):**
  - En `GroupService.deleteGroup`:
    ```sql
    DELETE FROM scheduled_tasks
    WHERE (task_name = 'task-due-notification'
           AND task_instance IN (SELECT 'task-due-' || t.id FROM tasks t WHERE t.group_id = ?))
       OR (task_name = 'task-reminder-notification'
           AND split_part(task_instance, '-', 3) IN (SELECT t.id::text FROM tasks t WHERE t.group_id = ?))
    ```
  - En `UserService.deleteAccount`:
    ```sql
    DELETE FROM scheduled_tasks
    WHERE (task_name = 'task-due-notification'
           AND task_instance IN (
               SELECT 'task-due-' || t.id FROM tasks t JOIN groups g ON t.group_id = g.id WHERE g.creator_id = ?))
       OR (task_name = 'task-reminder-notification'
           AND split_part(task_instance, '-', 3) IN (
               SELECT t.id::text FROM tasks t JOIN groups g ON t.group_id = g.id WHERE g.creator_id = ?))
    ```

### 5.4 Servicios y Controladores REST (`task`)

#### 5.4.1 `TaskService` (extensiones)
- **`createTask` (`SUB-REQ-03`/`04`, `REM-REQ-03`/`04`/`05`):**
  1. Valida `TSK-REQ-03` (`dateTimeProvider.validateDueDateAndTime`) **antes** de `REM-REQ-04`.
  2. Deduplica `request.reminders()` en `LinkedHashSet<ReminderOffset>` (respetando orden de `ReminderOffset::sortOrder`). Si no está vacío: valida `dueDate != null && dueTime != null` (`REM-REQ-04`) y que todos los `triggerAt.isAfter(now)` (`REM-REQ-05`) **antes** de guardar la tarea.
  3. Persiste `Task`, `TaskTag`, `Subtask` (en orden de entrada con `title` ya recortado y `completed = false`, `createdAt = updatedAt = now`) y `TaskReminder` (`createdAt = now`).
  4. Llama a `taskScheduleSyncService.syncDueAndReminders(savedTask, userZone, now)`.
  5. Devuelve `TaskResponse` con `tags`, `subtasks` y `reminders` ordenados.
- **`updateTask` (`REM-REQ-10`, `EC-07`, `EC-08`):**
  - Si cambia `dueDate` o `dueTime`: si el resultado tiene `dueDate == null || dueTime == null`, borra todos los `task_reminders` de la tarea y cancela sus jobs; de lo contrario, delega a `taskScheduleSyncService.syncDueAndReminders(...)`.
- **`updateCompletion` (`SUB-REQ-13`, `REM-REQ-11`, `EC-04`):**
  - Bajo `findByIdForUpdate`, cuando `targetCompleted != task.isCompleted()`:
    - Actualiza `task.completed`, `completedAt`, `updatedAt`.
    - Ejecuta `subtaskRepository.updateCompletedByTaskId(task.getId(), targetCompleted, now)` (todas las subtareas a `true` si se completa, todas a `false` si se desmarca).
    - Delega a `taskScheduleSyncService.syncDueAndReminders(task, userZone, now)` (o `cancelAllJobsForTask` si `targetCompleted == true`).
- **`copyTask` (`SUB-REQ-14`, `REM-REQ-12`, `EC-11`, `SRM-REQ-05`):**
  - Adquiere `taskRepository.findByIdForUpdate(taskId)` sobre la tarea origen.
  - Duplica `tags`, `subtasks` (conservando orden `createdAt ASC, id ASC` y cada `completed` original, con nuevos IDs y `createdAt = updatedAt = now`) y `reminders` (si `dueDate != null && dueTime != null`, con `createdAt = now`).
  - Delega a `taskScheduleSyncService.syncDueAndReminders(savedCopy, userZone, now)` (solo programa vencimiento y recordatorios futuros si la copia es pendiente).
- **`deleteTask` (`SUB-REQ-15`, `REM-REQ-13`):**
  - Llama a `taskScheduleSyncService.cancelAllJobsForTask(task.getId())` antes de `taskRepository.delete(task)` (cascada DB elimina `task_tags`, `subtasks` y `task_reminders`).
- **`getTask`, `moveTask`, `executeTaskListing`:**
  - Hidratan `subtasks` y `reminders` (vía batch `IN :taskIds` en listados) y los incluyen en `TaskResponse`.

#### 5.4.2 `SubtaskService` y `SubtaskController` (`/api/v1/tasks/{taskId}/subtasks`)
- `GET /api/v1/tasks/{taskId}/subtasks`: valida existencia/propiedad de `taskId` (`404` -> `403`), retorna `List<SubtaskResponse>` ordenada `createdAt ASC, id ASC`.
- `POST /api/v1/tasks/{taskId}/subtasks`: bloquea `taskId` (`findByIdForUpdate`), valida `404` -> `403`, verifica `subtaskRepository.countByTaskId(taskId) < 25` (si `>= 25` -> `ResourceConflictException("Una tarea no puede tener más de 25 subtareas.")` -> `409 Conflicto de estado`), persiste `Subtask(task, request.title(), false, now, now)`; si `task.isCompleted()`, reabre padre (`completed = false`, `completedAt = null`, `updatedAt = now`) y llama a `taskScheduleSyncService.syncDueAndReminders(task, userZone, now)`. Retorna `201 Created`.
- `PATCH /api/v1/tasks/{taskId}/subtasks/{subtaskId}`: bloquea `taskId` (`404` -> `403`), carga `subtaskId` (`findByIdWithTaskGroupAndCreator`, aplicando precedencia `404` -> `403` -> `404` si pertenece a otra tarea del mismo usuario), actualiza `title` y `updatedAt = now` sin tocar `completed` ni padre. Retorna `200 OK`.
- `PATCH /api/v1/tasks/{taskId}/subtasks/{subtaskId}/completion`: bloquea `taskId` (`404` -> `403`), valida `subtaskId` (`404` -> `403` -> `404`), si `request.completed() == subtask.isCompleted()` retorna `200 OK` idempotente; si `false -> true`, guarda y verifica `countByTaskIdAndCompletedFalse(taskId) == 0` -> si es `0` y padre pendiente, completa padre (`completed = true`, `completedAt = now`, `updatedAt = now`) y `cancelAllJobsForTask(taskId)`; si `true -> false`, guarda y si padre estaba completado, reabre padre y llama a `taskScheduleSyncService.syncDueAndReminders(task, userZone, now)`. Retorna `200 OK`.
- `DELETE /api/v1/tasks/{taskId}/subtasks/{subtaskId}`: bloquea `taskId` (`404` -> `403`), valida `subtaskId` (`404` -> `403` -> `404`), elimina y hace `flush()`, evalúa `remaining = countByTaskId(taskId)`: si `remaining > 0 && countByTaskIdAndCompletedFalse(taskId) == 0 && !task.isCompleted()` -> completa padre y `cancelAllJobsForTask(taskId)`; si `remaining == 0` -> conserva estado del padre intacto. Retorna `204 No Content`.

#### 5.4.3 `TaskReminderService` y `TaskReminderController` (`/api/v1/tasks/{taskId}/reminders`)
- `GET /api/v1/tasks/{taskId}/reminders`: valida `taskId` (`404` -> `403`), retorna `List<ReminderResponse>` ordenada por `ReminderOffset::sortOrder`.
- `POST /api/v1/tasks/{taskId}/reminders`: bloquea `taskId` (`404` -> `403`), valida `dueDate != null && dueTime != null` (`BadRequestException` `REM-REQ-04`); si ya existe `(taskId, offset)` retorna `200 OK` idempotente sin reprogramar pasados; si es nuevo valida `triggerAt.isAfter(now)` (`BadRequestException` `REM-REQ-05`), persiste `TaskReminder`, programa en `scheduled_tasks` solo si `!task.isCompleted()`, retorna `201 Created`.
- `PUT /api/v1/tasks/{taskId}/reminders`: bloquea `taskId` (`404` -> `403`), deduplica `request.offsets()` en `LinkedHashSet`:
  - Si vacío: elimina todos los recordatorios y cancela todos los jobs (`cancelAllForTask`), retorna `200 OK []`.
  - Si no vacío: valida `dueDate != null && dueTime != null` (`REM-REQ-04`), determina conjunto `existingOffsets`, valida `triggerAt.isAfter(now)` para cada `offset` en `requested - existingOffsets` (`REM-REQ-05`) antes de mutar nada, borra `existing - requested` (cancelando sus jobs), persiste `requested - existing` (programando sus jobs si `!task.isCompleted()`), retorna `200 OK` con lista ordenada.
- `DELETE /api/v1/tasks/{taskId}/reminders/{offset}`: bloquea `taskId` (`404` -> `403`), busca `(taskId, offset)` (si ausente -> `ResourceNotFoundException("Recordatorio no encontrado")` `404`), cancela job en `scheduled_tasks`, elimina fila y retorna `204 No Content`.

### 5.5 Pipeline de Entrega y `db-scheduler` (`notification`)

- **`NotificationEventType`:** añadir `TASK_REMINDER`.
- **`NotificationContentFormatter`:**
  - `public static final String REMINDER_PUSH_NOTIFICATION_TITLE = "Recordatorio de tarea";`
  - `formatTaskReminderContent(String taskTitle, String groupName, LocalDate dueDate, LocalTime dueTime, ReminderOffset offset, String recipientTimeFormat)`:
    - Formato: `Recordatorio (<offset.spanishLabel()>): la tarea "<cleanTitle>" del grupo "<cleanGroup>" vence el <dd/MM/yyyy> a las <horaFormateada>.`
    - Respeta `24H` (`HH:mm`) / `12H` (`h:mm a` `AM`/`PM`), normaliza saltos de línea/tabuladores y trunca de forma segura a `<= 500` caracteres (`...`).
- **`TaskNotificationRecipientResolver`:**
  - `public Optional<User> resolveRecipient(Task task)`: devuelve `Optional.of(task.getAssignedUser())` si `assignedUser != null`; si `assignedUser == null`, devuelve `Optional.of(task.getGroup().getCreator())` en la fase actual de grupos individuales (punto único documentado para `007-shared-groups-and-collaboration`).
- **`WebPushDeliveryDispatcher`:**
  - Encapsula `dispatchAndCleanStale(WebPushPayload payload, List<SubscriptionSnapshot> subscriptions, Instant now)` (reutilizado por `DueNotificationJobService` y `ReminderNotificationJobService`, conservando el patrón no-TX HTTP + TX2 limpieza `404`/`410`).
- **`ReminderNotificationJobService`:**
  - `processReminderJob(String taskInstanceId)` -> `Optional<Instant>`:
    1. Parsea `taskInstanceId` con formato estricto `"task-reminder-{positiveLong}-{ReminderOffset}"`; si es inválido -> `Optional.empty()` (`no-op`).
    2. En **TX1** (`TransactionOperations`):
       - Carga `Task` con `taskRepository.findByIdForDueNotification(taskId)` (carga `group`, `creator`, `assignedUser` en 1 query).
       - Si ausente, `task.isCompleted()`, `dueDate == null`, `dueTime == null`, `!taskReminderRepository.existsByTaskIdAndOffset(taskId, offset)` -> `NoOp`.
       - Resuelve destinatario con `recipientResolver.resolveRecipient(task)`; si vacío -> `NoOp` (`REM-REQ-15`, `REM-REQ-16`).
       - Calcula `dueInstant = dateTimeProvider.calculateDueInstant(dueDate, dueTime, recipientZone)`. Si `!now.isBefore(dueInstant)` (`now >= dueInstant`) -> `NoOp` (`REM-REQ-15`, `EC-13`).
       - Calcula `triggerInstant = offset.calculateTriggerInstant(dueDate, dueTime, recipientZone)`. Si `triggerInstant.isAfter(now.plusSeconds(1))` -> `Reschedule(triggerInstant)` (`REM-REQ-17`).
       - Persiste `Notification(recipient, NotificationEventType.TASK_REMINDER, content, false, now)` con `saveAndFlush`, construye `WebPushPayload` (`title = "Recordatorio de tarea"`, `eventType = "TASK_REMINDER"`, `body = content`), lee `SubscriptionSnapshot`s y retorna `Dispatched`.
    3. Fuera de TX: si `Dispatched`, invoca `webPushDeliveryDispatcher.dispatchAndCleanStale(...)`.
    4. Retorna `Optional.of(nextExecutionTime)` en `Reschedule`, u `Optional.empty()` en `NoOp`/`Dispatched`.
- **`NotificationSchedulerConfig`:**
  - Añadir `@Bean public CustomTask<Void> taskReminderNotificationTask(ReminderNotificationJobService jobService)` registrado para `TaskReminderSchedulePort.TASK_NAME` (`"task-reminder-notification"`), usando `.onDeadExecutionRevive()` y devolviendo `operations.reschedule(...)` o `OnCompleteRemove`.

---

## 6. Estrategia de Pruebas y Verificación

Todas las pruebas siguen el estándar del proyecto: JUnit 5 + AssertJ + Mockito para pruebas unitarias puras (inyectando `Clock`/`ZoneId`/`Instant`), y `@SpringBootTest` + `Testcontainers` (`postgres:alpine`) + `MockMvc` + `HttpServer` local + `Awaitility` para pruebas de integración (nunca H2 ni Supabase remoto).

1. **Pruebas Unitarias Puras:**
   - `ReminderOffsetTest`: cálculo de los 5 offsets, ordenamiento, etiquetas en español, y transición DST (`America/New_York` / `Europe/Madrid`) para `DAYS_1` (`EC-10`).
   - `TaskMapperTest` y `SubtaskAndReminderMapperTest`: mapeo de `TaskResponse` con `subtasks`/`reminders`, normalización `trim()`, ignorado de propiedades desconocidas.
   - `TaskScheduleSyncServiceTest`: sincronización `TSK-REQ-11` + `REM-REQ-10`/`11` (solo-fecha hoy post-09:00, completado, reapertura, eliminación de `dueTime`).
   - `NotificationContentFormatterTest`: `formatTaskReminderContent` en 5 offsets, `24H` vs `12H`, saltos de línea y truncamiento `<= 500`.
   - `TaskNotificationRecipientResolverTest`: `assignedUser` vs `group.creator` (`RNF-20`).
   - `ReminderNotificationJobServiceTest`: parsing inválido, tarea/recordatorio ausente, completada, sin hora, destinatario vacío, ejecución tardía `now >= dueInstant` (`no-op`), reprogramación `> now + 1s` y TX1 antes de push.
2. **Pruebas de Integración (`Testcontainers` PostgreSQL + Flyway V1/V2 + `ddl-auto=validate`):**
   - `ApplicationIntegrationTest`: migración V2 exitosa y presencia de `subtasks` y `task_reminders`.
   - `SubtaskLifecycleIntegrationTest`: `POST /groups/{id}/tasks` con `subtasks`, CRUD completo, todas las reglas bidireccionales (`EC-01`..`EC-04`), concurrencia real en el límite de 25 subtareas (`EC-05`), duplicación de subtareas al copiar (`EC-11`), movimiento, cascada al borrar, títulos duplicados permitidos, `401`/CSRF `403`/`404->403`/`400`.
   - `TaskReminderIntegrationTest`: `POST /groups/{id}/tasks` con `reminders` (incl. `null` elements, deduplicación >5 crudos, precedencia `TSK-REQ-03` -> `REM-REQ-04`), `GET`/`POST`/`PUT`/`DELETE`, rechazo de pasados y sin fecha/hora (`EC-06`, `EC-08`), preservación de recordatorios pasados en `PUT` (`EC-09`), `PATCH` fecha/hora recalculando o eliminando todos al quitar `dueTime` (`EC-07`), copia/movimiento (`EC-11`), seguridad/CSRF/`404->403`.
   - `GroupRenameAndDeleteIntegrationTest` y `UserAccountDeletionIntegrationTest`: verificación de limpieza de `task-reminder-notification` en `scheduled_tasks` (`EC-12`).
   - `ReminderNotificationDeliveryIntegrationTest`: TX1 + `HttpServer` local + cifrado RFC 8291/VAPID RFC 8292 + auto-limpieza `404`/`410` + tolerancia `5xx`/VAPID off (`REM-REQ-18`..`20`).
   - `ReminderSchedulerIntegrationTest` (`db-scheduler.enabled=true`, `@DirtiesContext(AFTER_CLASS)`): disparo real end-to-end y reprogramación `REM-REQ-17` vía `db-scheduler` + `Awaitility`.
   - `OpenApiContractIntegrationTest`: verificación de versión `1.1.0`, nuevas rutas y `ProblemDetailResponse`.
3. **Verificación Final:**
   - `./mvnw spotless:apply`
   - `./mvnw spotless:check compile test-compile`
   - `./mvnw test` (0 fallos, 0 errores, 0 omitidos).

---

## 7. Mapa de Cobertura de Requisitos

| Componente / Bloque | Requisitos Cubiertos |
| :--- | :--- |
| `V2__add_subtasks_and_reminders.sql` + `Subtask` + `TaskReminder` + `ReminderOffset` | `SUB-REQ-02`, `REM-REQ-01`, `REM-REQ-02`, `EC-10`, `RNF-19`, `RNF-20` |
| `TaskResponse` + `CreateTaskRequest` + `TaskMapper` + `TaskService` (batch & lifecycle) | `SUB-REQ-01`, `SUB-REQ-03`, `SUB-REQ-04`, `SUB-REQ-13`, `SUB-REQ-14`, `SUB-REQ-15`, `REM-REQ-03`..`05`, `REM-REQ-10`..`13`, `EC-04`, `EC-06`, `EC-07`, `EC-11`, `RNF-04` |
| `SubtaskService` + `SubtaskController` + DTOs | `SUB-REQ-02`, `SUB-REQ-05`..`12`, `SRM-REQ-01`..`05`, `EC-01`, `EC-02`, `EC-03`, `EC-05` |
| `TaskReminderService` + `TaskReminderController` + `TaskScheduleSyncService` + `JdbcTaskReminderScheduleAdapter` | `REM-REQ-01`..`13`, `SRM-REQ-01`..`05`, `EC-06`..`12` |
| `GroupService.deleteGroup` + `UserService.deleteAccount` | `SUB-REQ-15`, `REM-REQ-13`, `EC-12` |
| `TaskNotificationRecipientResolver` + `WebPushDeliveryDispatcher` + `ReminderNotificationJobService` + `NotificationContentFormatter` + `NotificationSchedulerConfig` | `REM-REQ-14`..`20`, `EC-13`, `RNF-14`, `RNF-20` |
| `OpenApiConfig` + `OpenApiContractIntegrationTest` | Contrato OpenAPI 3 en español + RFC 7807 |
