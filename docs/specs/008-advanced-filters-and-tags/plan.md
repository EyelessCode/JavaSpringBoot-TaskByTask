# Plan Técnico de Implementación: 008-advanced-filters-and-tags (Filtros Avanzados, Vista de Resultados y Gestión de Etiquetas del Grupo)

**Fase:** 008-advanced-filters-and-tags  
**Estado:** completed  
**Fecha:** 2026-12-31  
**Autor:** SDD Planner Agent  
**Referencias:**
- `docs/specs/008-advanced-filters-and-tags/spec.md` (`FLT-REQ-01` a `FLT-REQ-10`, `GTM-REQ-01` a `GTM-REQ-04`, `EC-01` a `EC-12`)
- `docs/specs/003-tasks-and-tags/plan.md` y `docs/specs/007-shared-groups-and-collaboration/plan.md`
- `docs/constitution.md` (Principios 1 a 6)
- `AGENTS.md` (Convenciones Pure Java 21, domain rules, verificación)
- `src/main/resources/db/migration/V1__init_schema.sql` (`tasks`, `tags`, `task_tags`, `group_memberships` e índices existentes)

---

## 1. Resumen Ejecutivo y Enfoque de Diseño

El módulo **008-advanced-filters-and-tags** implementa los filtros avanzados y la Vista de resultados (`RF-26`, Apéndice C) junto con la pantalla de gestión de etiquetas por grupo (`RF-23`) manteniendo **cero nuevas migraciones Flyway**, **cero cambios en `pom.xml`**, **cero cambios en `SecurityConfig`** y la arquitectura estrictamente acíclica `shared <- user <- group <- tag <- task <- notification` sobre `ddl-auto=validate`.

El diseño técnico se apoya en cinco pilares:

1. **Cero cambios de esquema, dependencias ni seguridad global:**
   Opera 100% sobre las tablas e índices existentes de `V1__init_schema.sql` (`idx_tasks_keyset_order`, `idx_task_tags_tag_id`, `uq_tags_group_normalized_name`, `idx_tags_keyset_order`, `idx_group_memberships_group_id`). `SecurityConfig` ya protege todas las rutas `/api/v1/**` con autenticación y CSRF para `GET`/`POST`/`PATCH`/`DELETE`.
2. **Validación pura y determinista de rangos de fechas (`TaskDateField`, `TaskDateFilter`, `FLT-REQ-02..04`):**
   Se introduce `TaskDateFilter.resolve(dateField, dateFrom, dateTo, userZone, todayInUserZone)` como función pura (inyectando `ZoneId` y `LocalDate todayInUserZone` sin acoplarse al reloj del sistema), ejecutando exactamente los pasos 2–5 de `FLT-REQ-04` en orden estricto y calculando `[dateFrom.atStartOfDay(userZone), dateTo.plusDays(1).atStartOfDay(userZone))` para `CREATED` (respetando días DST de 23 h / 25 h) y límites calendario inclusivos sobre `due_date` (excluyendo `NULL`) para `DUE`.
3. **Cadena estricta de precedencia de 7 pasos (`FLT-REQ-10`) y subconsulta `EXISTS` sin duplicados Keyset:**
   - `TaskService.listTasks` y `listGroupTasks` ejecutan en orden exacto: (1) parsing MVC (`400`), (2) lógica de rango de fechas (`FLT-REQ-04`, `400`), (3) regla de grupo único para `tagIds` (`FLT-REQ-06`, `400`), (4) existencia (`404`) y membresía (`403`) de grupo(s), (5) validación `tagIds` en orden `404` (inexistente) -> `403` (grupo inaccesible) -> `400` (otro grupo propio) (`FLT-REQ-07`), y (6) `limit` (`1..50`) y `cursor` (`400`).
   - En `TaskQueryRepositoryImpl`, el filtro multi-etiqueta OR usa `EXISTS (SELECT 1 FROM TaskTag tt WHERE tt.task = t AND tt.tag.id IN :tagIds)` en lugar de `JOIN`, eliminando cualquier posibilidad de filas duplicadas en paginación Keyset (`RNF-04`, `EC-07`).
   - La Vista de resultados (`FLT-REQ-08`, activada cuando `groupIds` está vacío y `search` no es blanco o `dateField != null`) añade `AND (t.assignedUser.id = :memberUserId OR (SELECT COUNT(gm) FROM GroupMembership gm WHERE gm.group = g) = 1)`, devolviendo todas las tareas coincidentes de grupos individuales y solo las asignadas al usuario autenticado en grupos compartidos.
4. **Hidratación batch `GROUP BY` de `taskCount` sin N+1 (`GTM-REQ-01`) sin romper aciclicidad:**
   `TagService` hidrata `GroupTagResponse(id, groupId, name, taskCount, createdAt)` en `GET /api/v1/groups/{groupId}/tags` mediante una única consulta nativa `SELECT tag_id, COUNT(*) AS cnt FROM task_tags WHERE tag_id IN (:tagIds) GROUP BY tag_id` vía `NamedParameterJdbcTemplate` (aprovechando `idx_task_tags_tag_id`, contando tareas pendientes y completadas sin importar asignado ni rol, cero N+1 y cero importaciones desde `task/`). `TaskResponse.tags` mantiene `TagResponse` liviano (`id`, `groupId`, `name`, `createdAt`).
5. **Renombrado atómico de etiquetas con manejo de colisiones concurrentes (`GTM-REQ-02`, `GTM-REQ-03`):**
   `PATCH /api/v1/groups/{groupId}/tags/{tagId}` (reservado a `CREATOR`/`MANAGER`) valida `UpdateTagRequest` reutilizando `TagNameRules`, permite actualización solo de mayúsculas/minúsculas sobre la misma etiqueta e idempotencia exacta, verifica colisión normalizada previa contra otras etiquetas del grupo y captura `DataIntegrityViolationException` sobre `uq_tags_group_normalized_name` devolviendo `HTTP 409 Conflict` (nunca `500`), sin emitir notificaciones `TASK_UPDATED`.

---

## 2. Inventario de Archivos Afectados

```
JavaSpringBoot-TaskByTask/
├── src/main/java/com/eyelesscode/task_by_task/
│   ├── shared/
│   │   └── config/
│   │       └── OpenApiConfig.java                                     # [MODIFICAR] Versión 1.3.0 y descripción con RF-26 y RF-23
│   ├── tag/
│   │   ├── dto/
│   │   │   ├── GroupTagResponse.java                                  # [CREAR] record(id, groupId, name, taskCount, createdAt)
│   │   │   └── UpdateTagRequest.java                                  # [CREAR] record(name) trim() + TagNameRules + @JsonIgnoreProperties
│   │   ├── TagRepository.java                                         # [MODIFICAR] Añadir findAllByIdInWithGroup(Collection<Long>)
│   │   ├── TagMapper.java                                             # [MODIFICAR] Añadir toGroupTagResponse(Tag, long taskCount)
│   │   ├── TagService.java                                            # [MODIFICAR] Batch taskCount (GROUP BY), renameGroupTag (409), precedencia FLT-REQ-10
│   │   └── TagController.java                                         # [MODIFICAR] Retornar GroupTagResponse en GET/POST y añadir PATCH /{tagId}
│   └── task/
│       ├── TaskDateField.java                                         # [CREAR] Enum CREATED, DUE
│       ├── TaskDateFilter.java                                        # [CREAR] Función pura de validación (FLT-REQ-04) y límites UTC/LocalDate
│       ├── TaskListFilter.java                                        # [CREAR] Objeto de criterio tipado para listado Keyset + flag resultView
│       ├── TaskQueryRepository.java                                   # [MODIFICAR] Firma con TaskListFilter
│       ├── TaskQueryRepositoryImpl.java                               # [MODIFICAR] Predicados CREATED/DUE, EXISTS tagIds OR y Vista de resultados
│       ├── TaskService.java                                           # [MODIFICAR] Cadena estricta de 7 pasos (FLT-REQ-10) en listTasks y listGroupTasks
│       └── TaskController.java                                        # [MODIFICAR] Exponer dateField, dateFrom, dateTo, tagIds en GET /tasks y /groups/{id}/tasks
└── src/test/java/com/eyelesscode/task_by_task/
    ├── shared/
    │   └── security/
    │       └── OpenApiContractIntegrationTest.java                    # [MODIFICAR] Verificar v1.3.0, PATCH tag, parámetros RF-26 y ProblemDetailResponse
    ├── tag/
    │   ├── TagMapperTest.java                                         # [MODIFICAR] Cubrir GroupTagResponse y UpdateTagRequest
    │   ├── TagEndpointsIntegrationTest.java                           # [REVISAR/AJUSTAR] Verificar compatibilidad aditiva de taskCount y precedencia
    │   └── GroupTagManagementIntegrationTest.java                     # [CREAR] IT: RF-23 completo, taskCount (pendientes+completadas, 0 sin uso), PATCH casing/idempotente/409 concurrencia/403 VISITOR, sin TASK_UPDATED
    └── task/
        ├── TaskDateFilterTest.java                                    # [CREAR] Unit: FLT-REQ-02..04 orden 5 pasos, DST 23h/25h, frontera userZone
        ├── TaskPaginationAndFilterIntegrationTest.java                # [REVISAR/AJUSTAR] Verificar regresión con 7-step precedence y Result View
        └── TaskAdvancedFiltersIntegrationTest.java                    # [CREAR] IT: RF-26 completo, EC-01..09, Apéndice C casos 1-4, OR Keyset sin duplicados, precedencia 7 pasos
```

---

## 3. Decisiones de Diseño y Alternativas Descartadas

| Decisión de Diseño | Opción Elegida | Alternativa Descartada | Justificación Técnica |
| :--- | :--- | :--- | :--- |
| **Filtro multi-etiqueta OR en Keyset (`FLT-REQ-05`, `EC-07`)** | Subconsulta `EXISTS (SELECT 1 FROM TaskTag tt WHERE tt.task = t AND tt.tag.id IN :tagIds)` | `JOIN TaskTag` + `SELECT DISTINCT` | `JOIN` multiplica filas cuando una tarea posee 2+ etiquetas buscadas, distorsionando `setMaxResults(limit + 1)` o degradando el plan de ejecución de `ORDER BY` con `DISTINCT`. `EXISTS` garantiza exactamente 1 fila por tarea y preserva el índice compuesto `idx_tasks_keyset_order`. |
| **Conteo de uso `taskCount` en etiquetas (`GTM-REQ-01`)** | `GroupTagResponse(id, groupId, name, taskCount, createdAt)` en `/groups/{id}/tags/**` hidratado con 1 consulta `GROUP BY` en `NamedParameterJdbcTemplate`; `TaskResponse.tags` conserva `TagResponse` | Añadir `taskCount` a `TagResponse` (usado también dentro de `TaskResponse`) | Evita ejecutar una consulta extra de conteo en cada `GET /tasks`, `POST /tasks`, `PATCH /tasks`, `move` y `copy`, a la vez que entrega un contrato estrictamente aditivo y sin N+1 para la pantalla de etiquetas (`RF-23`) manteniendo `tag/` desacoplado de `task/`. |
| **Predicado de Vista de resultados (`FLT-REQ-08`)** | `(t.assignedUser.id = :memberUserId OR (SELECT COUNT(gm) FROM GroupMembership gm WHERE gm.group = g) = 1)` en JPQL | Filtrar en memoria después de cargar la página Keyset | Filtrar en memoria rompería `limit`, `hasNext` y `nextCursor`. Evaluarlo en SQL mantiene `KeysetPage` exacto en $O(1)$ por página. |
| **Colisiones concurrentes al renombrar etiquetas (`GTM-REQ-03`, `EC-10`)** | Pre-chequeo `findByGroupIdAndNormalizedName` + captura de `DataIntegrityViolationException` en `saveAndFlush` mapeada a `ResourceConflictException` (`409`) | Confiar únicamente en el pre-chequeo sin capturar la violación única | Bajo peticiones simultáneas intentando renombrar dos etiquetas distintas al mismo nombre normalizado, ambas podrían superar el `SELECT` inicial; capturar `DataIntegrityViolationException` en un servicio/método controlado (o ejecutar `UPDATE ...` con captura de `DataIntegrityViolationException` al hacer `flush`) garantiza `HTTP 409 Conflict` y nunca `500`. |
| **Tipo de objeto criterio en `TaskQueryRepository`** | Encapsular filtros en `TaskListFilter` (`record`) | Expandir `findTasksByKeyset(...)` a 10+ parámetros posicionales | Mejora legibilidad, evita errores de orden de argumentos y facilita pruebas unitarias y mantenimiento futuro. |

---

## 4. Diseño Detallado de Componentes

### 4.1 Dominio de Filtros Avanzados (`task/`)

#### 4.1.1 `TaskDateField` y `TaskDateFilter` (`FLT-REQ-02`, `FLT-REQ-03`, `FLT-REQ-04`)
- **`TaskDateField`:** `CREATED`, `DUE`.
- **`TaskDateFilter` (record inmutable + función pura `resolve`):**
  ```java
  public record TaskDateFilter(
          TaskDateField dateField,
          Instant createdFromInclusive,
          Instant createdToExclusive,
          LocalDate dueFromInclusive,
          LocalDate dueToInclusive) {

      public static TaskDateFilter none() {
          return new TaskDateFilter(null, null, null, null, null);
      }

      public boolean isActive() {
          return dateField != null;
      }

      public static TaskDateFilter resolve(
              TaskDateField dateField,
              LocalDate dateFrom,
              LocalDate dateTo,
              ZoneId userZone,
              LocalDate todayInUserZone) { ... }
  }
  ```
  Orden estricto dentro de `resolve(...)` (`FLT-REQ-04` pasos 2–5):
  1. Si `dateField == null`: si `dateFrom != null || dateTo != null`, lanza `BadRequestException("Debe especificar 'dateField' (CREATED o DUE) al filtrar por rango de fechas.")`; si ambos son `null`, retorna `none()`.
  2. Si `dateFrom == null && dateTo == null`: lanza `BadRequestException("Debe especificar al menos 'dateFrom' o 'dateTo' al filtrar por rango de fechas.")`.
  3. Si `dateFrom != null && dateTo != null && dateTo.isBefore(dateFrom)`: lanza `BadRequestException("La fecha final no puede ser anterior a la fecha inicial.")`.
  4. Si `dateField == TaskDateField.CREATED`: si `(dateFrom != null && dateFrom.isAfter(todayInUserZone)) || (dateTo != null && dateTo.isAfter(todayInUserZone))`, lanza `BadRequestException("No se aceptan fechas futuras al filtrar por fecha de creación.")`. Calcula `createdFromInclusive = dateFrom != null ? dateFrom.atStartOfDay(userZone).toInstant() : null` y `createdToExclusive = dateTo != null ? dateTo.plusDays(1).atStartOfDay(userZone).toInstant() : null`.
  5. Si `dateField == TaskDateField.DUE`: retorna `new TaskDateFilter(DUE, null, null, dateFrom, dateTo)`.

#### 4.1.2 `TaskListFilter`, `TaskQueryRepository` y `TaskQueryRepositoryImpl`
- **`TaskListFilter`:**
  ```java
  public record TaskListFilter(
          Long memberUserId,
          List<Long> groupIds,
          TaskStatusFilter status,
          String searchPattern,
          TaskDateFilter dateFilter,
          List<Long> tagIds,
          boolean resultView) {}
  ```
- **`TaskQueryRepositoryImpl.findTasksByKeyset(TaskListFilter filter, KeysetCursor.TaskCursor cursor, int limit)`:**
  - Base: `SELECT t FROM Task t JOIN FETCH t.group g WHERE EXISTS (SELECT 1 FROM GroupMembership m WHERE m.group = g AND m.user.id = :memberUserId)`
  - `groupIds` no vacío: `AND g.id IN :groupIds`
  - `resultView == true`: `AND (t.assignedUser.id = :memberUserId OR (SELECT COUNT(gm) FROM GroupMembership gm WHERE gm.group = g) = 1)`
  - `status`: `PENDING` (`t.completed = false`) / `COMPLETED` (`t.completed = true`) / `ALL` (sin restricción)
  - `searchPattern != null`: `AND LOWER(t.title) LIKE :searchPattern ESCAPE '!'`
  - `dateFilter.dateField() == CREATED`:
    - `createdFromInclusive != null`: `AND t.createdAt >= :createdFromInclusive`
    - `createdToExclusive != null`: `AND t.createdAt < :createdToExclusive`
  - `dateFilter.dateField() == DUE`:
    - `AND t.dueDate IS NOT NULL`
    - `dueFromInclusive != null`: `AND t.dueDate >= :dueFromInclusive`
    - `dueToInclusive != null`: `AND t.dueDate <= :dueToInclusive`
  - `tagIds` no vacío: `AND EXISTS (SELECT 1 FROM TaskTag tt WHERE tt.task = t AND tt.tag.id IN :tagIds)`
  - Seek Keyset + `ORDER BY t.completed ASC, t.dueDate ASC NULLS LAST, t.dueTime ASC NULLS LAST, t.createdAt ASC, t.id ASC` + `setMaxResults(limit + 1)`.

#### 4.1.3 Precedencia de 7 pasos en `TaskService` (`FLT-REQ-10`) y `TaskController`
- **`TaskController`:** Añade en `GET /api/v1/tasks` y `GET /api/v1/groups/{groupId}/tasks`:
  - `@RequestParam(required = false) TaskDateField dateField`
  - `@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateFrom`
  - `@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateTo`
  - `@RequestParam(required = false) List<Long> tagIds`
- **`TaskService.listTasks(...)` y `listGroupTasks(...)`:**
  1. Cargar `User` autenticado -> `userZone = dateTimeProvider.parseZoneId(user.getTimezone())`, `today = dateTimeProvider.today(userZone)`.
  2. **(Paso 2 — `FLT-REQ-04`)** `TaskDateFilter dateFilter = TaskDateFilter.resolve(dateField, dateFrom, dateTo, userZone, today)`.
  3. Deduplicar `groupIds` (`distinctGroupIds`) y `tagIds` (`distinctTagIds`).
  4. **(Paso 3 — `FLT-REQ-06`)** En `listTasks`, si `!distinctTagIds.isEmpty() && distinctGroupIds.size() != 1`: lanzar `BadRequestException("El filtro por etiquetas solo está disponible cuando se selecciona exactamente un grupo.")`.
  5. **(Paso 4 — `SHG-REQ-04`/`TSK-REQ-16`)** Validar existencia (`404` `"Grupo no encontrado"`) y membresía (`403` `"No tiene permisos para realizar esta acción"`) del grupo o de todos los `distinctGroupIds`.
  6. **(Paso 5 — `FLT-REQ-07`)** Si `!distinctTagIds.isEmpty()` para el grupo autorizado único `targetGroupId`:
     - `List<Tag> foundTags = tagRepository.findAllByIdInWithGroup(distinctTagIds);`
     - Si `foundTags.size() != distinctTagIds.size()` -> `ResourceNotFoundException("Etiqueta no encontrada")` (`404`).
     - Primero verificar membresía en cualquier `tag.getGroup().getId()` distinto de `targetGroupId`: `groupAuthorizationService.requireMember(otherGroupId, userId)` (lanza `403` si el usuario no pertenece a ese grupo).
     - Luego, si alguna etiqueta tiene `!tag.getGroup().getId().equals(targetGroupId)` -> `BadRequestException("Todas las etiquetas del filtro deben pertenecer al grupo seleccionado.")` (`400`).
  7. **(Paso 6 — `TSK-REQ-21`/`TSK-REQ-20`)** `validateLimit(limit)` (`1..50`) y decodificar/validar `cursor` (`400` si inválido o incompatible con `status`).
  8. Calcular `searchPattern` (`search != null && !search.isBlank() ? SqlLikePattern.containsIgnoreCase(search.trim()) : null`), `resultView = distinctGroupIds.isEmpty() && (searchPattern != null || dateFilter.isActive())`, ejecutar `taskRepository.findTasksByKeyset(...)` e hidratar `tags`, `subtasks` y `reminders` en batch.

### 4.2 Gestión de Etiquetas del Grupo (`tag/`)

#### 4.2.1 DTOs, `TagRepository` y `TagMapper`
- **`GroupTagResponse`:** `record GroupTagResponse(Long id, Long groupId, String name, long taskCount, Instant createdAt)` con anotaciones `@Schema` en español.
- **`UpdateTagRequest`:** `@JsonIgnoreProperties(ignoreUnknown = true)` `record UpdateTagRequest(@NotBlank(message = TagNameRules.REQUIRED_MESSAGE) @Size(max = TagNameRules.MAX_LENGTH, message = TagNameRules.LENGTH_MESSAGE) @Pattern(regexp = TagNameRules.NO_DELIMITERS_REGEX, message = TagNameRules.DELIMITERS_MESSAGE) String name)` con `trim()` en el constructor compacto.
- **`TagRepository`:** añadir `@Query("SELECT t FROM Tag t JOIN FETCH t.group g WHERE t.id IN :ids") List<Tag> findAllByIdInWithGroup(@Param("ids") Collection<Long> ids);`.
- **`TagMapper`:** añadir `toGroupTagResponse(Tag tag, long taskCount)`.

#### 4.2.2 `TagService` y `TagController` (`GTM-REQ-01`..`04`)
- **Conteo batch sin N+1 (`NamedParameterJdbcTemplate`):**
  ```java
  private Map<Long, Long> countTasksByTagIds(List<Long> tagIds) {
      if (tagIds.isEmpty()) {
          return Map.of();
      }
      Map<Long, Long> counts = new HashMap<>();
      namedParameterJdbcTemplate.query(
              "SELECT tag_id, COUNT(*) AS cnt FROM task_tags WHERE tag_id IN (:tagIds) GROUP BY tag_id",
              Map.of("tagIds", tagIds),
              rs -> {
                  counts.put(rs.getLong("tag_id"), rs.getLong("cnt"));
              });
      return counts;
  }
  ```
- **`listGroupTags` (`GET /api/v1/groups/{groupId}/tags`):**
  - Valida primero `groupAuthorizationService.requireMember(groupId, userId)` (paso 4: `404`/`403`), luego `validateLimit(limit)` y `decodeTagCursor(cursor)` (paso 6: `400`, cumpliendo `FLT-REQ-10`).
  - Tras obtener `pageTags` (`limit + 1` recortado a `limit`), llama una vez a `countTasksByTagIds(pageTagIds)` y mapea a `KeysetPage<GroupTagResponse>`.
- **`createOrReuseTag` (`POST /api/v1/groups/{groupId}/tags`):**
  - Retorna `GroupTagResponse` (`taskCount = 0L` si `created == true`, o `countTasksByTagIds(List.of(tag.getId())).getOrDefault(..., 0L)` si reutilizó una existente).
- **`renameGroupTag` (`PATCH /api/v1/groups/{groupId}/tags/{tagId}`):**
  1. `@Valid UpdateTagRequest` (paso 1: `400 Error de validación` + `invalidParams` `"name"`).
  2. `groupAuthorizationService.requireManagerOrCreator(groupId, userId)` (paso 4: `404`/`403`).
  3. Cargar `Tag` (`findByIdWithGroupAndCreator`): si ausente -> `404` `"Etiqueta no encontrada"`; si `!tag.getGroup().getId().equals(groupId)` -> `requireManagerOrCreator(tag.getGroup().getId(), userId)` (`403` si no gestiona ese otro grupo) y luego `404` `"Etiqueta no encontrada"`.
  4. Si `request.name().equals(tag.getName())` -> idempotente (`200 OK` con `GroupTagResponse`).
  5. Pre-chequeo de colisión: `tagRepository.findByGroupIdAndNormalizedName(groupId, request.name())`; si existe y `!existing.getId().equals(tagId)` -> `ResourceConflictException("Ya existe una etiqueta con ese nombre en el grupo")` (`409`).
  6. Actualizar nombre con protección ante colisiones concurrentes: ejecutar `UPDATE tags SET name = ? WHERE id = ?` (o `tag.setName(...)` + `saveAndFlush`) capturando `DataIntegrityViolationException` en el límite transaccional (p. ej. `TransactionTemplate` o helper en `TagController`/`TagService` o bloque `SAVEPOINT` / captura directa al hacer `flush` y relanzar `ResourceConflictException`) para devolver siempre `HTTP 409 Conflict` (`"Ya existe una etiqueta con ese nombre en el grupo"`) y nunca `500` (`GTM-REQ-03`, `EC-10`). *Nota técnica:* Si ocurre `DataIntegrityViolationException` en PostgreSQL dentro de `@Transactional`, el `flush()` lanza la excepción y Spring hace rollback limpio de la transacción cuando el método propaga `ResourceConflictException` (`RuntimeException`) -> `GlobalExceptionHandler` responde `409 Conflict` sin intentar consultas posteriores en la transacción abortada! (Por ello leer `taskCount` **antes** del `saveAndFlush` o usar un bloque limpio garantiza cero errores `current transaction is aborted`!)
  7. Sin emitir `TASK_UPDATED` (`GTM-REQ-02`).

---

## 5. Estrategia de Pruebas y Verificación

Todas las pruebas siguen el estándar del proyecto (JUnit 5 + AssertJ + Mockito para unitarias puras; `@SpringBootTest` + `Testcontainers` `postgres:alpine` + `MockMvc` para integración; nunca H2 ni Supabase remoto):

1. **Pruebas Unitarias Puras:**
   - `TaskDateFilterTest`: los 5 pasos secuenciales de `FLT-REQ-04` (incl. `dateField=CREATED` con `dateFrom` futura `> dateTo` verificando que `dateTo < dateFrom` precede a fecha futura), conversión UTC en `America/Bogota` y `Europe/Madrid`, días DST de 23 h y 25 h (`EC-01`), frontera `todayInUserZone` (`EC-02`), rangos abiertos y de un día (`EC-03`).
   - `TagMapperTest`: `GroupTagResponse` con `taskCount` y validación/trim de `UpdateTagRequest`.
2. **Pruebas de Integración (`Testcontainers` PostgreSQL + Flyway V1–V3 + `ddl-auto=validate`):**
   - `TaskAdvancedFiltersIntegrationTest`:
     - `CREATED` en `userZone` (`EC-01`, `EC-02`), `DUE` excluyendo `NULL` e ignorando `dueTime` (`EC-03`), combinaciones inválidas (`EC-04`).
     - `tagIds` en `GET /groups/{id}/tasks` y `GET /tasks?groupIds={singleId}` (`EC-05`: 0 grupos `400`, 2+ grupos `400`, ID repetido `200`, `?tagIds=` vacío `200`), precedencia `404->403->400` (`EC-06`), OR sin duplicados en Keyset multipágina (`EC-07`).
     - Vista de resultados vs. Vista de grupos (`EC-08`, incluyendo `?search=   ` blanco sin activar Vista de resultados, `CREATOR`/`MANAGER`/`VISITOR` en compartido), y los 4 casos del Apéndice C (`EC-09`).
     - Verificación explícita de la cadena de precedencia de 7 pasos (`FLT-REQ-10`).
   - `GroupTagManagementIntegrationTest`:
     - `GET /groups/{id}/tags` para `CREATOR`/`MANAGER`/`VISITOR` verificando `taskCount` (suma pendientes + completadas, `0` para sin uso `EC-11`, sin importar asignado ni rol).
     - `POST /groups/{id}/tags` devolviendo `taskCount` (`0` en creación `201`, conteo actual en reutilización `200`).
     - `PATCH /groups/{id}/tags/{tagId}`: renombrado normal reflejado en `TaskResponse.tags`, solo mayúsculas (`"urgente"` -> `"Urgente"`), idempotencia, colisión `409` con otra etiqueta, carrera concurrente real con `ExecutorService`/`CountDownLatch` (`200` + `409`, nunca `500`, `EC-10`), verificación explícita de que NO emite `TASK_UPDATED`, `VISITOR` `403`, validaciones `400` (`1..30`, `,`, `;`), precedencia `404`/`403`, `401`/CSRF `403` e ignorado de campos desconocidos (`EC-12`).
     - `DELETE /groups/{id}/tags/{tagId}` para etiquetas sin uso (`taskCount == 0`) y usadas (`taskCount > 0` con `TASK_UPDATED`, `GTM-REQ-04`).
   - `OpenApiContractIntegrationTest`: versión `1.3.0`, `PATCH /api/v1/groups/{groupId}/tags/{tagId}`, parámetros `dateField`/`dateFrom`/`dateTo`/`tagIds`, `GroupTagResponse`, `ProblemDetailResponse` en todos los `4xx`/`5xx`, y prohibición vigente de conceptos fuera de alcance.
3. **Verificación Final:**
   - `./mvnw spotless:apply` -> `./mvnw spotless:check compile test-compile` -> `./mvnw test` (100% verde, 0 fallos/errores/omitidos).

---

## 6. Mapa de Cobertura de Requisitos

| Componente / Bloque | Requisitos Cubiertos |
| :--- | :--- |
| `TaskDateField` + `TaskDateFilter` | `FLT-REQ-02`, `FLT-REQ-03`, `FLT-REQ-04`, `EC-01`..`04` |
| `TaskListFilter` + `TaskQueryRepositoryImpl` | `FLT-REQ-01`, `FLT-REQ-02`, `FLT-REQ-03`, `FLT-REQ-05`, `FLT-REQ-08`, `FLT-REQ-09`, `EC-07`..`09`, `RNF-04` |
| `TaskService` + `TaskController` | `FLT-REQ-01`, `FLT-REQ-04`..`10`, `EC-04`..`09` |
| `GroupTagResponse` + `UpdateTagRequest` + `TagMapper` + `TagService` + `TagController` | `GTM-REQ-01`..`04`, `FLT-REQ-10`, `EC-10`..`12`, `RNF-17` |
| `OpenApiConfig` + `OpenApiContractIntegrationTest` | Contrato OpenAPI 3 `v1.3.0` + `ProblemDetailResponse` |
