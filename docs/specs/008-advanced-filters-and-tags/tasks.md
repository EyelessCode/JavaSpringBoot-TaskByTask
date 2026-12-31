# Lista de Tareas: 008-advanced-filters-and-tags (Filtros Avanzados, Vista de Resultados y Gestión de Etiquetas del Grupo)

**Fase:** 008-advanced-filters-and-tags  
**Estado:** completed  
**Fecha:** 2026-12-31  
**Autor:** SDD Planner Agent  
**Referencias:**
- `docs/specs/008-advanced-filters-and-tags/spec.md` (`FLT-REQ-01` a `FLT-REQ-10`, `GTM-REQ-01` a `GTM-REQ-04`, `EC-01` a `EC-12`)
- `docs/specs/008-advanced-filters-and-tags/plan.md` (Diseño técnico, cadena de precedencia y estrategia sin N+1)
- `docs/constitution.md` (Principios 1 a 6)
- `AGENTS.md` (Comandos de verificación y domain rules)

---

## Tareas de Implementación

- [x] **T1: Lógica pura de rangos de fechas (`TaskDateField`, `TaskDateFilter`, `TaskListFilter`), `TagRepository.findAllByIdInWithGroup` y pruebas unitarias**
  - **Requisitos cubiertos:** `FLT-REQ-02`, `FLT-REQ-03`, `FLT-REQ-04`, `EC-01`, `EC-02`, `EC-03`, `EC-04`.
  - **Archivos a crear/modificar:**
    - `src/main/java/com/eyelesscode/task_by_task/task/TaskDateField.java`
    - `src/main/java/com/eyelesscode/task_by_task/task/TaskDateFilter.java`
    - `src/main/java/com/eyelesscode/task_by_task/task/TaskListFilter.java`
    - `src/main/java/com/eyelesscode/task_by_task/tag/TagRepository.java`
    - `src/test/java/com/eyelesscode/task_by_task/task/TaskDateFilterTest.java`
  - **Descripción:**
    - Crear `TaskDateField` (`CREATED`, `DUE`), `TaskDateFilter` (función pura `resolve(dateField, dateFrom, dateTo, userZone, todayInUserZone)` aplicando estrictamente el orden secuencial de `FLT-REQ-04` pasos 2–5 y calculando `[dateFrom 00:00, (dateTo + 1d) 00:00)` en `userZone` para `CREATED` e inclusivos `LocalDate` para `DUE`) y `TaskListFilter`.
    - Añadir `findAllByIdInWithGroup(Collection<Long> ids)` en `TagRepository` para validar `tagIds` en 1 consulta.
    - Escribir `TaskDateFilterTest` cubriendo los 5 pasos de `FLT-REQ-04` (incluido `dateField=CREATED` con `dateFrom` futura `> dateTo`), fronteras de zona horaria (`America/Bogota`, `Europe/Madrid`), días DST de 23 h y 25 h (`EC-01`), fecha futura según `userZone` (`EC-02`), rangos abiertos y de un día (`EC-03`).
  - **Criterio de finalización (Done when):** `./mvnw spotless:check compile test-compile` y `./mvnw test -Dtest=TaskDateFilterTest` pasan al 100%.

- [x] **T2: Filtros avanzados `RF-26`, Vista de resultados y cadena de precedencia de 7 pasos (`TaskQueryRepositoryImpl`, `TaskService`, `TaskController`)**
  - **Requisitos cubiertos:** `FLT-REQ-01` a `FLT-REQ-10`, `EC-01` a `EC-09`, `RNF-04`, `RNF-07`, `RNF-14`.
  - **Archivos a crear/modificar:**
    - `src/main/java/com/eyelesscode/task_by_task/task/TaskQueryRepository.java`
    - `src/main/java/com/eyelesscode/task_by_task/task/TaskQueryRepositoryImpl.java`
    - `src/main/java/com/eyelesscode/task_by_task/task/TaskService.java`
    - `src/main/java/com/eyelesscode/task_by_task/task/TaskController.java`
    - `src/test/java/com/eyelesscode/task_by_task/task/TaskAdvancedFiltersIntegrationTest.java`
  - **Descripción:**
    - Actualizar `TaskQueryRepository` y `TaskQueryRepositoryImpl` para recibir `TaskListFilter`: añadir predicados `CREATED`/`DUE` (excluyendo `due_date IS NULL` en `DUE`), subconsulta `EXISTS (SELECT 1 FROM TaskTag tt WHERE tt.task = t AND tt.tag.id IN :tagIds)` para OR sin duplicados Keyset, y predicado de Vista de resultados (`t.assignedUser.id = :memberUserId OR (SELECT COUNT(gm) FROM GroupMembership gm WHERE gm.group = g) = 1`) cuando `resultView == true`.
    - Actualizar `TaskService.listTasks` y `listGroupTasks` aplicando la cadena estricta de 7 pasos (`FLT-REQ-10`): parsing -> `TaskDateFilter.resolve` (`400`) -> regla de grupo único para `tagIds` (`400`) -> existencia (`404`) y membresía (`403`) de grupo(s) -> validación `tagIds` (`404` -> `403` -> `400`, `FLT-REQ-07`) -> `limit` (`1..50`) y `cursor` (`400`).
    - Exponer parámetros opcionales `dateField`, `dateFrom`, `dateTo` y `tagIds` en `GET /api/v1/tasks` y `GET /api/v1/groups/{groupId}/tasks` de `TaskController` con anotaciones OpenAPI 3 en español.
    - Crear `TaskAdvancedFiltersIntegrationTest` cubriendo `EC-01`..`EC-09`, los 4 casos del Apéndice C, Vista de resultados vs. Vista de grupos (incluido `?search=   ` blanco), OR multi-etiqueta con paginación Keyset multi-página sin duplicados, y pruebas explícitas de la cadena de precedencia de 7 pasos.
  - **Criterio de finalización (Done when):** `./mvnw spotless:check compile test-compile` y `./mvnw test -Dtest=TaskAdvancedFiltersIntegrationTest,TaskPaginationAndFilterIntegrationTest,SharedGroupPermissionsIntegrationTest` pasan al 100%.

- [x] **T3: Gestión de etiquetas del grupo (`RF-23`): `GroupTagResponse` con `taskCount` batch sin N+1 y `PATCH /api/v1/groups/{groupId}/tags/{tagId}`**
  - **Requisitos cubiertos:** `GTM-REQ-01`, `GTM-REQ-02`, `GTM-REQ-03`, `GTM-REQ-04`, `FLT-REQ-10`, `EC-10`, `EC-11`, `EC-12`, `RNF-17`.
  - **Archivos a crear/modificar:**
    - `src/main/java/com/eyelesscode/task_by_task/tag/dto/GroupTagResponse.java`
    - `src/main/java/com/eyelesscode/task_by_task/tag/dto/UpdateTagRequest.java`
    - `src/main/java/com/eyelesscode/task_by_task/tag/TagMapper.java`
    - `src/main/java/com/eyelesscode/task_by_task/tag/TagService.java`
    - `src/main/java/com/eyelesscode/task_by_task/tag/TagController.java`
    - `src/test/java/com/eyelesscode/task_by_task/tag/TagMapperTest.java`
    - `src/test/java/com/eyelesscode/task_by_task/tag/GroupTagManagementIntegrationTest.java`
  - **Descripción:**
    - Crear `GroupTagResponse` (`id`, `groupId`, `name`, `taskCount`, `createdAt`) y `UpdateTagRequest` (`@JsonIgnoreProperties(ignoreUnknown = true)`, `trim()`, `TagNameRules`); añadir `TagMapper.toGroupTagResponse(Tag, long)`.
    - Actualizar `TagService`:
      - Hidratar `taskCount` (pendientes + completadas, sin importar asignado ni rol) mediante 1 consulta batch `SELECT tag_id, COUNT(*) AS cnt FROM task_tags WHERE tag_id IN (:tagIds) GROUP BY tag_id` con `NamedParameterJdbcTemplate` (cero N+1, cero importaciones de `task/`).
      - Alinear orden de validación de `listGroupTags` con `FLT-REQ-10` (membresía `404`/`403` -> `limit`/`cursor` `400`).
      - Implementar `renameGroupTag(groupId, tagId, request)`: solo `CREATOR`/`MANAGER` (`VISITOR` -> `403`), precedencia `404`/`403` idéntica a `deleteGroupTag`, idempotencia ante nombre exacto, cambio de mayúsculas/minúsculas permitido en la misma etiqueta, colisión `409 Conflict` (`"Ya existe una etiqueta con ese nombre en el grupo"`) ante otra etiqueta o ante `DataIntegrityViolationException` concurrente (leyendo `taskCount` antes de `saveAndFlush` para no tocar la transacción tras fallo), y sin emitir `TASK_UPDATED`.
    - Actualizar `TagController` retornando `GroupTagResponse` en `GET`/`POST` y exponiendo `PATCH /api/v1/groups/{groupId}/tags/{tagId}` con anotaciones OpenAPI 3 en español.
    - Ampliar `TagMapperTest` y crear `GroupTagManagementIntegrationTest` cubriendo `GTM-REQ-01..04`, `EC-10` (incluida carrera concurrente real con `ExecutorService`/`CountDownLatch`), `EC-11`, `EC-12`, `401`, CSRF `403` y verificación de que `PATCH` no crea notificaciones `TASK_UPDATED`.
  - **Criterio de finalización (Done when):** `./mvnw spotless:check compile test-compile` y `./mvnw test -Dtest=TagMapperTest,GroupTagManagementIntegrationTest,TagEndpointsIntegrationTest` pasan al 100%.

- [x] **T4: Revisión de regresión y alineación de suites existentes (`task/`, `tag/`)**
  - **Requisitos cubiertos:** `FLT-REQ-08`, `FLT-REQ-09`, `FLT-REQ-10`, `GTM-REQ-01`.
  - **Archivos a revisar/ajustar (solo si se requiere):**
    - `src/test/java/com/eyelesscode/task_by_task/task/TaskPaginationAndFilterIntegrationTest.java`
    - `src/test/java/com/eyelesscode/task_by_task/tag/TagEndpointsIntegrationTest.java`
  - **Descripción:**
    - Verificar que todas las pruebas previas de `task/` y `tag/` pasen íntegramente tras la cadena de precedencia de 7 pasos (`FLT-REQ-10`), la Vista de resultados (`FLT-REQ-08`) y el campo aditivo `taskCount` en `GET`/`POST /groups/{groupId}/tags` (`GTM-REQ-01`), ajustando únicamente cualquier aserción previa que asumiera explícitamente la antigua precedencia o ausencia de `taskCount`.
  - **Criterio de finalización (Done when):** `./mvnw spotless:check compile test-compile` y `./mvnw test -Dtest=Task*IntegrationTest,Tag*IntegrationTest,Subtask*IntegrationTest,SharedGroup*IntegrationTest` pasan al 100%.

- [x] **T5: Contrato OpenAPI 3 `v1.3.0` (`OpenApiConfig` y `OpenApiContractIntegrationTest`)**
  - **Requisitos cubiertos:** `FLT-REQ-10`, `GTM-REQ-01`..`04`, contrato OpenAPI 3 en español (`HRD-REQ-17`..`19`).
  - **Archivos a modificar:**
    - `src/main/java/com/eyelesscode/task_by_task/shared/config/OpenApiConfig.java`
    - `src/test/java/com/eyelesscode/task_by_task/shared/security/OpenApiContractIntegrationTest.java`
  - **Descripción:**
    - Actualizar `OpenApiConfig` a versión `"1.3.0"` y actualizar su descripción en español incorporando filtros avanzados por fecha y etiqueta (`RF-26`), Vista de resultados y gestión de etiquetas del grupo (`RF-23`).
    - Actualizar `OpenApiContractIntegrationTest` para verificar versión `"1.3.0"`, operación `PATCH /api/v1/groups/{groupId}/tags/{tagId}`, parámetros `dateField`, `dateFrom`, `dateTo`, `tagIds` en `/api/v1/tasks` y `/api/v1/groups/{groupId}/tasks`, esquema `GroupTagResponse` con `taskCount`, `ProblemDetailResponse` en todos los `4xx`/`5xx`, y prohibición vigente de conceptos fuera de alcance (`recurring`, `priority`, `comment`, `oauth`, etc.).
  - **Criterio de finalización (Done when):** `./mvnw spotless:check compile test-compile` y `./mvnw test -Dtest=OpenApiContractIntegrationTest,ProdProfileIntegrationTest` pasan al 100%.

- [x] **T6: Verificación integral, formato Spotless, regresión completa del proyecto y cierre documental**
  - **Requisitos cubiertos:** Todos (`FLT-REQ-01`..`10`, `GTM-REQ-01`..`04`, `EC-01`..`12`), Constitución Principios 1 a 6.
  - **Archivos a modificar/verificar:**
    - `docs/specs/008-advanced-filters-and-tags/plan.md` (`**Estado:** completed`)
    - `docs/specs/008-advanced-filters-and-tags/tasks.md` (`**Estado:** completed`, todas las casillas `[x]`)
    - `MEMORY.md`
  - **Descripción:**
    - Ejecutar `./mvnw spotless:apply` seguido de `./mvnw spotless:check compile test-compile`.
    - Ejecutar `./mvnw test` verificando 0 fallos, 0 errores y 0 pruebas omitidas en toda la suite (`000` a `008`, con Testcontainers y `ddl-auto=validate`).
    - Actualizar `MEMORY.md` documentando la finalización de `008-advanced-filters-and-tags` (`RF-23`, `RF-26`, SRS v1.4 sincronizado, OpenAPI `v1.3.0`, sin nuevas migraciones Flyway) y el nuevo conteo total de pruebas.
  - **Criterio de finalización (Done when):** `./mvnw spotless:check compile test-compile` y `./mvnw test` terminan en `BUILD SUCCESS` y `plan.md`, `tasks.md` y `MEMORY.md` reflejan el cierre completo.
