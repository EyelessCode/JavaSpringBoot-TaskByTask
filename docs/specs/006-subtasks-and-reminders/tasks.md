# Lista de Tareas: 006-subtasks-and-reminders (Subtareas y Recordatorios Previos)

**Fase:** 006-subtasks-and-reminders  
**Estado:** completed  
**Fecha:** 2026-12-28  
**Autor:** SDD Planner Agent  
**Referencias:**
- `docs/specs/006-subtasks-and-reminders/spec.md` (`SUB-REQ-01` a `SUB-REQ-15`, `REM-REQ-01` a `REM-REQ-20`, `SRM-REQ-01` a `SRM-REQ-05`, `EC-01` a `EC-13`)
- `docs/specs/006-subtasks-and-reminders/plan.md` (Diseño técnico, DDL `V2` e inventario de archivos)
- `docs/constitution.md` (Principios 1 a 6)
- `AGENTS.md` (Comandos de verificación, domain rules y frontera *ask-first* para migraciones Flyway)

---

## Tareas de Implementación

- [x] **T1: Migración aditiva Flyway `V2__add_subtasks_and_reminders.sql` (*Ask-First*), entidades JPA (`Subtask`, `TaskReminder`, `ReminderOffset`), repositorios y `DateTimeProvider.calculateDueInstant`**
  - **Requisitos cubiertos:** `SUB-REQ-02`, `REM-REQ-01`, `REM-REQ-02`, `EC-10`, `RNF-19`, `RNF-20`.
  - **Prerrequisito *Ask-First* (`AGENTS.md`):** Confirmar aprobación explícita del usuario para crear `src/main/resources/db/migration/V2__add_subtasks_and_reminders.sql` antes de escribir el archivo SQL.
  - **Archivos a crear/modificar:**
    - `src/main/resources/db/migration/V2__add_subtasks_and_reminders.sql` *(crear tras aprobación)*
    - `src/main/java/com/eyelesscode/task_by_task/shared/time/DateTimeProvider.java`
    - `src/main/java/com/eyelesscode/task_by_task/task/SubtaskTitleRules.java`
    - `src/main/java/com/eyelesscode/task_by_task/task/Subtask.java`
    - `src/main/java/com/eyelesscode/task_by_task/task/SubtaskRepository.java`
    - `src/main/java/com/eyelesscode/task_by_task/task/ReminderOffset.java`
    - `src/main/java/com/eyelesscode/task_by_task/task/TaskReminder.java`
    - `src/main/java/com/eyelesscode/task_by_task/task/TaskReminderRepository.java`
    - `src/test/java/com/eyelesscode/task_by_task/task/ReminderOffsetTest.java`
    - `src/test/java/com/eyelesscode/task_by_task/shared/ApplicationIntegrationTest.java`
  - **Descripción:**
    - Crear la migración aditiva `V2__add_subtasks_and_reminders.sql` con las tablas `subtasks` (`idx_subtasks_task_order`, `chk_subtasks_title_len`) y `task_reminders` (`chk_task_reminders_offset`, `uq_task_reminders_task_offset`) según el DDL de `plan.md` §2.
    - Añadir `calculateDueInstant(LocalDate, LocalTime, ZoneId)` (truncado a `ChronoUnit.MICROS`) en `DateTimeProvider`.
    - Crear `SubtaskTitleRules`, `Subtask`, `SubtaskRepository` (consultas por `taskId`, batch `findByTaskIdInOrderByCreatedAtAscIdAsc`, `findByIdWithTaskGroupAndCreator`, `countByTaskId`, `countByTaskIdAndCompletedFalse`, `updateCompletedByTaskId`), `ReminderOffset` (5 valores fijos, `sortOrder`, `spanishLabel`, `calculateTriggerInstant` con `ZonedDateTime.minusDays(1)` para DST), `TaskReminder` y `TaskReminderRepository`.
    - Escribir pruebas unitarias en `ReminderOffsetTest` (incluyendo cambio de horario DST `EC-10`) y actualizar `ApplicationIntegrationTest` para verificar Flyway V2, presencia de tablas `subtasks`/`task_reminders` y `ddl-auto=validate`.
  - **Criterio de finalización (Done when):** `./mvnw spotless:check compile test-compile` y `./mvnw test -Dtest=ReminderOffsetTest,ApplicationIntegrationTest` pasan al 100%.

- [x] **T2: Puerto de programación de recordatorios (`TaskReminderSchedulePort`), coordinador `TaskScheduleSyncService` y limpieza en borrado de grupos y cuentas**
  - **Requisitos cubiertos:** `REM-REQ-10`, `REM-REQ-11`, `REM-REQ-13`, `EC-12`, `TSK-REQ-11`.
  - **Archivos a crear/modificar:**
    - `src/main/java/com/eyelesscode/task_by_task/task/TaskReminderSchedulePort.java`
    - `src/main/java/com/eyelesscode/task_by_task/task/JdbcTaskReminderScheduleAdapter.java`
    - `src/main/java/com/eyelesscode/task_by_task/task/TaskScheduleSyncService.java`
    - `src/main/java/com/eyelesscode/task_by_task/group/GroupService.java`
    - `src/main/java/com/eyelesscode/task_by_task/user/UserService.java`
    - `src/test/java/com/eyelesscode/task_by_task/task/TaskScheduleSyncServiceTest.java`
    - `src/test/java/com/eyelesscode/task_by_task/group/GroupRenameAndDeleteIntegrationTest.java`
    - `src/test/java/com/eyelesscode/task_by_task/user/UserAccountDeletionIntegrationTest.java`
  - **Descripción:**
    - Implementar `TaskReminderSchedulePort` (`task-reminder-notification` / `task-reminder-{taskId}-{offset}`) y `JdbcTaskReminderScheduleAdapter` (UPSERT/DELETE individual y `cancelAllForTask` con patrón `task-reminder-{taskId}-%`).
    - Implementar `TaskScheduleSyncService` centralizando `syncDueAndReminders(Task, ZoneId, Instant)` (cumpliendo `TSK-REQ-11`, `REM-REQ-10`, `REM-REQ-11`, incluida la depuración de `task_reminders` si falta `dueDate` o `dueTime`) y `cancelAllJobsForTask(Long)`.
    - Actualizar `GroupService.deleteGroup` y `UserService.deleteAccount` para borrar también todos los registros `task-reminder-notification` asociados en `scheduled_tasks` mediante `split_part(task_instance, '-', 3)`.
    - Escribir pruebas unitarias en `TaskScheduleSyncServiceTest` y ampliar `GroupRenameAndDeleteIntegrationTest` y `UserAccountDeletionIntegrationTest` para verificar `EC-12`.
  - **Criterio de finalización (Done when):** `./mvnw spotless:check compile test-compile` y `./mvnw test -Dtest=TaskScheduleSyncServiceTest,GroupRenameAndDeleteIntegrationTest,UserAccountDeletionIntegrationTest` pasan al 100%.

- [x] **T3: Evolución aditiva de `TaskResponse`/`CreateTaskRequest`, hidratación batch sin N+1 y hooks de ciclo de vida en `TaskService`**
  - **Requisitos cubiertos:** `SUB-REQ-01`, `SUB-REQ-03`, `SUB-REQ-04`, `SUB-REQ-13`, `SUB-REQ-14`, `SUB-REQ-15`, `REM-REQ-03`, `REM-REQ-04`, `REM-REQ-05`, `REM-REQ-10`, `REM-REQ-11`, `REM-REQ-12`, `REM-REQ-13`, `SRM-REQ-04`, `SRM-REQ-05`, `EC-04`, `EC-06`, `EC-07`, `EC-08`, `EC-11`, `RNF-04`.
  - **Archivos a crear/modificar:**
    - `src/main/java/com/eyelesscode/task_by_task/task/dto/SubtaskResponse.java`
    - `src/main/java/com/eyelesscode/task_by_task/task/dto/ReminderResponse.java`
    - `src/main/java/com/eyelesscode/task_by_task/task/dto/TaskResponse.java`
    - `src/main/java/com/eyelesscode/task_by_task/task/dto/CreateTaskRequest.java`
    - `src/main/java/com/eyelesscode/task_by_task/task/SubtaskMapper.java`
    - `src/main/java/com/eyelesscode/task_by_task/task/TaskReminderMapper.java`
    - `src/main/java/com/eyelesscode/task_by_task/task/TaskMapper.java`
    - `src/main/java/com/eyelesscode/task_by_task/task/TaskService.java`
    - `src/test/java/com/eyelesscode/task_by_task/task/TaskMapperTest.java`
    - `src/test/java/com/eyelesscode/task_by_task/task/SubtaskAndReminderMapperTest.java`
  - **Descripción:**
    - Crear `SubtaskResponse`, `ReminderResponse`, `SubtaskMapper` y `TaskReminderMapper`.
    - Extender `TaskResponse` con `subtasks` y `reminders` (inmutables, `[]` por defecto) y `TaskMapper` para mapearlos.
    - Extender `CreateTaskRequest` con `subtasks` opcional (`@Size(max = 25)`, elementos `@NotBlank @Size(max = 50)`, recortados con `trim()`) y `reminders` opcional (`List<@NotNull ReminderOffset>`, sin `@Size(max = 5)` crudo para permitir deduplicación).
    - Actualizar `TaskService`:
      - `createTask`: evaluar `TSK-REQ-03` antes de `REM-REQ-04`, deduplicar `reminders`, validar `dueDate+dueTime` y `triggerAt > now`, persistir subtareas y recordatorios, y sincronizar vía `TaskScheduleSyncService`.
      - `updateTask`: si cambia `dueDate`/`dueTime`, sincronizar o depurar recordatorios vía `TaskScheduleSyncService`.
      - `updateCompletion`: propagar `completed` a todas las subtareas (`updateCompletedByTaskId`) y sincronizar/cancelar vencimiento y recordatorios.
      - `copyTask`: adquirir bloqueo pesimista `findByIdForUpdate` sobre la tarea origen, duplicar subtareas y recordatorios, y programar únicamente los futuros si la copia queda pendiente.
      - `deleteTask`: cancelar ambos tipos de jobs vía `TaskScheduleSyncService.cancelAllJobsForTask`.
      - `getTask`, `moveTask`, `executeTaskListing`: hidratar `subtasks` y `reminders` (en listados usando consultas batch `IN :taskIds`, cero N+1).
    - Actualizar `TaskMapperTest` y crear `SubtaskAndReminderMapperTest`; ejecutar regresión sobre todas las suites existentes de `task/`.
  - **Criterio de finalización (Done when):** `./mvnw spotless:check compile test-compile` y `./mvnw test -Dtest=TaskMapperTest,SubtaskAndReminderMapperTest,Task*IntegrationTest` pasan al 100%.

- [x] **T4: API REST de Subtareas (`SubtaskService`, `SubtaskController`, DTOs) y suite de integración `RF-18`**
  - **Requisitos cubiertos:** `SUB-REQ-02`, `SUB-REQ-05` a `SUB-REQ-12`, `SRM-REQ-01` a `SRM-REQ-05`, `EC-01`, `EC-02`, `EC-03`, `EC-04`, `EC-05`.
  - **Archivos a crear:**
    - `src/main/java/com/eyelesscode/task_by_task/task/dto/CreateSubtaskRequest.java`
    - `src/main/java/com/eyelesscode/task_by_task/task/dto/UpdateSubtaskRequest.java`
    - `src/main/java/com/eyelesscode/task_by_task/task/dto/UpdateSubtaskCompletionRequest.java`
    - `src/main/java/com/eyelesscode/task_by_task/task/SubtaskService.java`
    - `src/main/java/com/eyelesscode/task_by_task/task/SubtaskController.java`
    - `src/test/java/com/eyelesscode/task_by_task/task/SubtaskLifecycleIntegrationTest.java`
  - **Descripción:**
    - Crear DTOs con `@JsonIgnoreProperties(ignoreUnknown = true)`, normalización `trim()` y Bean Validation en español.
    - Implementar `SubtaskService` con bloqueo pesimista de la tarea padre (`findByIdForUpdate`), precedencia estricta `404` -> `403` -> `404` (subtarea de otra tarea propia), límite `25` (`409 Conflicto de estado`), sincronización bidireccional completa (completar última subtarea completa padre y cancela jobs; desmarcar/agregar sobre padre completado reabre padre y sincroniza jobs según `TSK-REQ-11` + futuros recordatorios; borrar dejando solo completadas completa padre; borrar única subtarea conserva estado del padre), y títulos duplicados permitidos.
    - Exponer `GET /POST /api/v1/tasks/{taskId}/subtasks`, `PATCH /DELETE /api/v1/tasks/{taskId}/subtasks/{subtaskId}` y `PATCH /api/v1/tasks/{taskId}/subtasks/{subtaskId}/completion` en `SubtaskController` con anotaciones OpenAPI 3 (`@Tag`, `@Operation`, `@ApiResponses`, `@SecurityRequirements` en `GET`).
    - Escribir `SubtaskLifecycleIntegrationTest` cubriendo todos los flujos, `POST /groups/{id}/tasks` con subtareas, todas las ramas `EC-01`..`EC-04`, concurrencia real con `ExecutorService`/`CountDownLatch` sobre la subtarea #25 (`EC-05`), copia/movimiento/borrado en cascada, `401`, CSRF `403`, `404` -> `403` y validaciones `400`.
  - **Criterio de finalización (Done when):** `./mvnw spotless:check compile test-compile` y `./mvnw test -Dtest=SubtaskLifecycleIntegrationTest` pasan al 100%.

- [x] **T5: API REST de Recordatorios Previos (`TaskReminderService`, `TaskReminderController`, DTOs) y suite de integración `RF-20`**
  - **Requisitos cubiertos:** `REM-REQ-01` a `REM-REQ-12`, `SRM-REQ-01` a `SRM-REQ-05`, `EC-06`, `EC-07`, `EC-08`, `EC-09`, `EC-10`, `EC-11`.
  - **Archivos a crear:**
    - `src/main/java/com/eyelesscode/task_by_task/task/dto/AddTaskReminderRequest.java`
    - `src/main/java/com/eyelesscode/task_by_task/task/dto/ReplaceTaskRemindersRequest.java`
    - `src/main/java/com/eyelesscode/task_by_task/task/TaskReminderService.java`
    - `src/main/java/com/eyelesscode/task_by_task/task/TaskReminderController.java`
    - `src/test/java/com/eyelesscode/task_by_task/task/TaskReminderIntegrationTest.java`
  - **Descripción:**
    - Crear `AddTaskReminderRequest` y `ReplaceTaskRemindersRequest` con `@JsonIgnoreProperties(ignoreUnknown = true)` y `@NotNull` en `offset`/`offsets` y elementos de `offsets`.
    - Implementar `TaskReminderService` con bloqueo pesimista de la tarea padre (`findByIdForUpdate`), validación `dueDate != null && dueTime != null` (`REM-REQ-04`), rechazo `triggerAt <= now` (`REM-REQ-05`), `POST` idempotente (`201`/`200`), `PUT` deduplicado preservando recordatorios pasados ya existentes (`EC-09`) y limpiando todo con `[]`, y `DELETE /{offset}` (`204` / `404`).
    - Exponer `GET`/`POST`/`PUT /api/v1/tasks/{taskId}/reminders` y `DELETE /api/v1/tasks/{taskId}/reminders/{offset}` en `TaskReminderController` con anotaciones OpenAPI 3 en español.
    - Escribir `TaskReminderIntegrationTest` cubriendo creación con `reminders` (incluyendo elementos `null`, >5 crudos con duplicados y precedencia `TSK-REQ-03` -> `REM-REQ-04`), `GET`/`POST`/`PUT`/`DELETE`, rechazo en tareas sin fecha o solo-fecha (`EC-06`), limpieza automática al quitar `dueDate`/`dueTime` en `PATCH` (`EC-07`), recálculo al posponer o adelantar fecha (`EC-08`), preservación en `PUT` (`EC-09`), DST `DAYS_1` (`EC-10`), copia/movimiento (`EC-11`), offset inválido en path/body (`400 Solicitud inválida`), `401`, CSRF `403` y `404` -> `403`.
  - **Criterio de finalización (Done when):** `./mvnw spotless:check compile test-compile` y `./mvnw test -Dtest=TaskReminderIntegrationTest` pasan al 100%.

- [x] **T6: Pipeline de ejecución y entrega de recordatorios (`db-scheduler`, Web Push RFC 8291/8292, Centro de Notificaciones y resolución `RNF-20`)**
  - **Requisitos cubiertos:** `REM-REQ-14` a `REM-REQ-20`, `EC-13`, `RNF-14`, `RNF-20`.
  - **Archivos a crear/modificar:**
    - `src/main/java/com/eyelesscode/task_by_task/notification/NotificationEventType.java`
    - `src/main/java/com/eyelesscode/task_by_task/notification/NotificationContentFormatter.java`
    - `src/main/java/com/eyelesscode/task_by_task/notification/TaskNotificationRecipientResolver.java`
    - `src/main/java/com/eyelesscode/task_by_task/notification/WebPushDeliveryDispatcher.java`
    - `src/main/java/com/eyelesscode/task_by_task/notification/DueNotificationJobService.java`
    - `src/main/java/com/eyelesscode/task_by_task/notification/ReminderNotificationJobService.java`
    - `src/main/java/com/eyelesscode/task_by_task/notification/NotificationSchedulerConfig.java`
    - `src/test/java/com/eyelesscode/task_by_task/notification/NotificationContentFormatterTest.java`
    - `src/test/java/com/eyelesscode/task_by_task/notification/TaskNotificationRecipientResolverTest.java`
    - `src/test/java/com/eyelesscode/task_by_task/notification/ReminderNotificationJobServiceTest.java`
    - `src/test/java/com/eyelesscode/task_by_task/notification/ReminderNotificationDeliveryIntegrationTest.java`
    - `src/test/java/com/eyelesscode/task_by_task/notification/ReminderSchedulerIntegrationTest.java`
  - **Descripción:**
    - Añadir `TASK_REMINDER` a `NotificationEventType` y `formatTaskReminderContent(...)` + `REMINDER_PUSH_NOTIFICATION_TITLE = "Recordatorio de tarea"` a `NotificationContentFormatter`.
    - Extraer `TaskNotificationRecipientResolver` (`RNF-20`) y `WebPushDeliveryDispatcher` (TX-free HTTP push + TX2 limpieza `404`/`410`) y refactorizar `DueNotificationJobService` para reutilizarlos sin cambiar su comportamiento.
    - Implementar `ReminderNotificationJobService` (`TX1 -> push -> TX2`, `no-op` en instancia malformada/ausente/completada/sin hora/recordatorio borrado/destinatario vacío/`now >= dueInstant`, y `Reschedule` si `triggerAt > now + 1s`) y registrar `taskReminderNotificationTask` (`CustomTask<Void>`) en `NotificationSchedulerConfig`.
    - Ampliar `NotificationContentFormatterTest`, crear `TaskNotificationRecipientResolverTest`, `ReminderNotificationJobServiceTest`, `ReminderNotificationDeliveryIntegrationTest` (Testcontainers + `HttpServer` local + descifrado RFC 8291 + limpieza `404`/`410` + tolerancia `5xx`/VAPID off) y `ReminderSchedulerIntegrationTest` (`db-scheduler.enabled=true`, `polling-interval=200ms`, `@DirtiesContext(AFTER_CLASS)` + `Awaitility`).
  - **Criterio de finalización (Done when):** `./mvnw spotless:check compile test-compile` y `./mvnw test -Dtest=NotificationContentFormatterTest,TaskNotificationRecipientResolverTest,DueNotificationJobServiceTest,ReminderNotificationJobServiceTest,DueNotificationDeliveryIntegrationTest,ReminderNotificationDeliveryIntegrationTest,NotificationSchedulerIntegrationTest,ReminderSchedulerIntegrationTest` pasan al 100%.

- [x] **T7: Contrato OpenAPI 3 (`OpenApiConfig`, `OpenApiContractIntegrationTest`)**
  - **Requisitos cubiertos:** `SRM-REQ-01` a `SRM-REQ-04`, contrato OpenAPI 3 en español (`HRD-REQ-17`..`19`).
  - **Archivos a modificar:**
    - `src/main/java/com/eyelesscode/task_by_task/shared/config/OpenApiConfig.java`
    - `src/test/java/com/eyelesscode/task_by_task/shared/security/OpenApiContractIntegrationTest.java`
  - **Descripción:**
    - Actualizar la versión de `OpenApiConfig` a `"1.1.0"` y su descripción en español mencionando subtareas (`RF-18`) y recordatorios previos (`RF-20`), verificando que todas las respuestas `4xx`/`5xx` de los nuevos endpoints referencien `ProblemDetailResponse` en `application/problem+json`.
    - Actualizar `OpenApiContractIntegrationTest` para verificar versión `"1.1.0"`, presencia de las 5 nuevas rutas de subtareas y recordatorios, documentación de `403` por ownership en `GET /api/v1/tasks/{taskId}/subtasks` y `GET /api/v1/tasks/{taskId}/reminders`, y permanencia de prohibición de conceptos aún fuera de alcance (`invitation`, `member`, `shared`, `recurring`, `priority`, etc.).
  - **Criterio de finalización (Done when):** `./mvnw spotless:check compile test-compile` y `./mvnw test -Dtest=OpenApiContractIntegrationTest,ProdProfileIntegrationTest` pasan al 100%.

- [x] **T8: Verificación integral, formato Spotless, regresión completa del proyecto y cierre documental**
  - **Requisitos cubiertos:** Todos (`SUB-REQ-01`..`15`, `REM-REQ-01`..`20`, `SRM-REQ-01`..`05`, `EC-01`..`13`), Constitución Principios 1 a 6.
  - **Archivos a modificar/verificar:**
    - `docs/specs/006-subtasks-and-reminders/plan.md` (`**Estado:** completed`)
    - `docs/specs/006-subtasks-and-reminders/tasks.md` (`**Estado:** completed`, todas las casillas `[x]`)
    - `MEMORY.md`
  - **Descripción:**
    - Ejecutar `./mvnw spotless:apply` seguido de `./mvnw spotless:check compile test-compile`.
    - Ejecutar `./mvnw test` verificando 0 fallos, 0 errores y 0 pruebas omitidas en toda la suite (`000` a `006`, incluyendo Testcontainers y `ddl-auto=validate`).
    - Actualizar `MEMORY.md` reflejando la finalización de `006-subtasks-and-reminders`, la migración `V2__add_subtasks_and_reminders.sql`, las decisiones clave (`TaskScheduleSyncService`, `TaskNotificationRecipientResolver`, `WebPushDeliveryDispatcher`, bloqueo pesimista padre) y el nuevo conteo total de pruebas.
  - **Criterio de finalización (Done when):** `./mvnw spotless:check compile test-compile` y `./mvnw test` terminan en `BUILD SUCCESS` y `plan.md`, `tasks.md` y `MEMORY.md` reflejan el cierre completo.
