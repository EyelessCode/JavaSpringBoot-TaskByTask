# Especificación de Requisitos: 008-advanced-filters-and-tags (Filtros Avanzados, Vista de Resultados y Gestión de Etiquetas del Grupo)

**Estado:** approved  
**Fecha:** 2026-12-30  
**Autor:** SDD Planner Agent  
**Referencias:**
- `docs/constitution.md` (Principios 1, 2, 3, 4, 5, 6)
- `docs/TaskByTask-SRS.md` v1.4 (`RF-09`, `RF-15`, `RF-22`, `RF-23`, `RF-24`, `RF-25`, `RF-26`, `RF-30`, `UI-06`; `RNF-04`, `RNF-07`, `RNF-14`, `RNF-17`, `RNF-18`, `RNF-19`; Apéndice B, Apéndice C)
- `docs/TaskByTask-SVD.md` (CP-04, CP-05, CP-09, Sección 3.3)
- `docs/specs/003-tasks-and-tags/spec.md` (`TSK-REQ-15` a `TSK-REQ-27`, `TAG-REQ-01` a `TAG-REQ-09`)
- `docs/specs/007-shared-groups-and-collaboration/spec.md` (`SHG-REQ-03`, `SHG-REQ-04`, `ROL-REQ-01`, `COL-REQ-02`, `COL-REQ-07`)
- `AGENTS.md` (Reglas de dominio, localización española RFC 7807, paginación Keyset `RNF-04`)
- `MEMORY.md` (Estado post-`007` y decisiones arquitecturales)

---

## 1. Propósito y Justificación (Why)

El módulo **008-advanced-filters-and-tags** completa las capacidades de búsqueda, filtrado avanzado y administración del catálogo de etiquetas de la fase Posterior de **Task by Task** (`CP-04`, `CP-09`), extendiendo directamente los endpoints existentes de tareas (`003-tasks-and-tags`) y etiquetas por grupo sobre el modelo colaborativo de `007-shared-groups-and-collaboration`:

1. **Filtros avanzados por rango de fechas y por etiquetas (`RF-26`):** Permite combinar los filtros básicos (`status`, `search`, `groupIds`) con rangos de fechas por fecha de creación (`CREATED`, sin fechas futuras) o fecha de caducidad (`DUE`, excluyendo tareas sin fecha), evaluados estrictamente por fecha calendario en la zona horaria IANA del usuario autenticado (`RNF-14`), y con filtrado multi-etiqueta con semántica lógica **OR** restringido a exactamente un grupo seleccionado.
2. **Vista de resultados en búsquedas generales (`RF-26`, Apéndice C):** Al ejecutar una búsqueda general por título o por rango de fechas **sin seleccionar grupo** (`GET /api/v1/tasks`), el sistema aplica automáticamente la regla de visibilidad del Apéndice C: incluye todas las tareas coincidentes de los grupos individuales del usuario y **únicamente las tareas asignadas al usuario** en los grupos compartidos, evitando ruido de tareas ajenas o huérfanas, mientras que la vista de grupos (`RF-24`) y cualquier filtrado con grupo(s) seleccionado(s) continúan mostrando todas las tareas de dichos grupos.
3. **Gestión completa de etiquetas por grupo (`RF-23`, `RF-22`, `RF-09`):** Expone la información de uso (`taskCount`) sobre el catálogo paginado de etiquetas del grupo (incluyendo etiquetas sin uso), incorpora el renombrado in-place (`PATCH /api/v1/groups/{groupId}/tags/{tagId}`) respetando la unicidad insensible a mayúsculas y espacios (`TRIM(LOWER(name))`) y los roles `CREATOR`/`MANAGER`, y consolida la eliminación a nivel de grupo ya integrada con eventos colaborativos.

> **Compatibilidad de esquema (`V1`–`V3`):** Toda la funcionalidad especificada en `008-advanced-filters-and-tags` opera íntegramente sobre las tablas e índices existentes (`tasks`, `tags`, `task_tags`, `groups`, `group_memberships`), **sin requerir nuevas migraciones SQL en Flyway**.

---

## 2. Alcance (Scope)

### 2.1 En Alcance (Fase Posterior — Incremento 008)
- **Filtros por rango de fechas en `GET /api/v1/tasks` y `GET /api/v1/groups/{groupId}/tasks` (`RF-26`, Apéndice C):**
  - Parámetros opcionales aditivos: `dateField` (`CREATED` | `DUE`), `dateFrom` (`LocalDate` ISO-8601 `yyyy-MM-dd`), `dateTo` (`LocalDate` ISO-8601 `yyyy-MM-dd`).
  - Combinables con `status` (`PENDING`, `COMPLETED`, `ALL`), `search`, `groupIds`, `tagIds`, `cursor` y `limit` (`1..50`, defecto `20`), manteniendo inalterado el orden compuesto determinista de `RF-15` y la paginación Keyset (`RNF-04`).
  - Comparación estrictamente por fecha (sin hora) en la zona horaria IANA (`ZoneId`) del usuario autenticado:
    - `CREATED`: convierte `[dateFrom 00:00:00, (dateTo + 1 día) 00:00:00)` en `userZone` a instantes UTC comparados contra `tasks.created_at` (`>=` / `<`). Rechaza fechas futuras (`> today(userZone)`).
    - `DUE`: compara `tasks.due_date` de forma inclusiva (`>= dateFrom`, `<= dateTo`), excluyendo estrictamente tareas con `due_date IS NULL`. Admite fechas pasadas, de hoy y futuras.
  - Admite rangos abiertos (solo `dateFrom` o solo `dateTo`) y rangos de un solo día (`dateTo == dateFrom`).
  - Rechazo controlado `HTTP 400 Bad Request` en español cuando falta `dateField` al enviar `dateFrom`/`dateTo`, cuando se envía `dateField` sin `dateFrom` ni `dateTo`, cuando `dateTo < dateFrom`, cuando `dateField == CREATED` incluye fechas futuras, o ante formatos inválidos.
- **Filtro por etiquetas (`tagIds`) en `GET /api/v1/tasks` y `GET /api/v1/groups/{groupId}/tasks` (`RF-26`, `RNF-04`, `RNF-07`):**
  - Parámetro opcional aditivo `tagIds` (`List<Long>`, deduplicado; omitido o vacío `?tagIds=` sin efecto).
  - Permitido exclusivamente cuando hay **exactamente un grupo** seleccionado (`GET /api/v1/groups/{groupId}/tasks`, o `GET /api/v1/tasks` con `groupIds` de tamaño distinto `== 1`); rechazado con `HTTP 400 Bad Request` si se seleccionan `0` o `>= 2` grupos distintos.
  - Validación determinista de existencia (`404`), pertenencia a grupo accesible (`403`) y pertenencia al grupo seleccionado (`400`).
  - Semántica lógica **OR** (una tarea coincide si tiene al menos una de las etiquetas indicadas), sin duplicar filas en paginación Keyset.
- **Vista de resultados ("Vista de resultados" — `RF-26`, Apéndice C):**
  - Se activa automáticamente en `GET /api/v1/tasks` cuando `groupIds` está omitido/vacío **y** está activo al menos un filtro de búsqueda general (`search` no vacío tras `trim()`) o de rango de fechas (`dateField != null`).
  - En Vista de resultados: incluye todas las tareas coincidentes de los grupos individuales del usuario (`memberCount == 1`) y **únicamente** las tareas coincidentes asignadas al usuario autenticado (`assigned_user_id == currentUserId`) en grupos compartidos (`memberCount >= 2`).
  - Cuando `groupIds` contiene uno o más grupos, en `GET /api/v1/groups/{groupId}/tasks`, o en `GET /api/v1/tasks` sin `groupIds` ni `search` ni `dateField` (Vista de grupos por defecto `RF-24`): se muestran todas las tareas coincidentes de los grupos correspondientes sin restringir por asignado.
- **Pantalla de gestión de etiquetas del grupo (`RF-23`, `RF-22`, `RF-09`):**
  - `GET /api/v1/groups/{groupId}/tags`: visible para `CREATOR`, `MANAGER` y `VISITOR`, incluye etiquetas usadas y sin uso (`taskCount == 0`), extendiendo de forma aditiva la respuesta de los endpoints `/api/v1/groups/{groupId}/tags/**` (`GroupTagResponse`) con `taskCount` (`long >= 0`, hidratado en batch sin N+1) mientras `TaskResponse.tags` conserva su contrato liviano (`TagResponse` sin `taskCount`).
  - `PATCH /api/v1/groups/{groupId}/tags/{tagId}` (`HTTP 200 OK`): renombrado de etiqueta del grupo reservado a `CREATOR` y `MANAGER` (`VISITOR` y no-miembros -> `403`), validando `1..30` caracteres tras `trim()` sin `,` ni `;`, permitiendo cambio solo de mayúsculas/minúsculas sobre la misma etiqueta e idempotencia ante nombre idéntico, rechazando colisiones `TRIM(LOWER(name))` con otra etiqueta del mismo grupo con `HTTP 409 Conflict`, y sin emitir notificaciones `TASK_UPDATED` al tratarse de un ajuste de catálogo del grupo.
  - `DELETE /api/v1/groups/{groupId}/tags/{tagId}` (`HTTP 204 No Content`): reservado a `CREATOR` y `MANAGER`, elimina etiquetas usadas o sin uso, borra en cascada sus vínculos en `task_tags` y conserva el comportamiento colaborativo de `007` (`COL-REQ-02`).

### 2.2 Fuera de Alcance (Diferido a Futuras Especificaciones o Exclusiones)
- Mover y copiar tareas hacia o desde grupos compartidos y advertencias de asignado ausente (`RF-17`, diferido a `009-shared-move-copy`).
- Funciones por correo electrónico / Brevo (`RF-11`), tareas repetitivas (`RF-21`), acceso y panel de Analista (`RF-31`, `RF-32`), arrastrar y soltar, actualización en tiempo real SSE y búsqueda sobre descripción o subtareas (`RF-33`).
- Fusión automática de dos etiquetas distintas al renombrar una con el nombre de otra (se rechaza controladamente con `409 Conflict`).
- Prioridades de tareas y colores personalizados (`docs/TaskByTask-SVD.md` Sección 3.3, excluidos permanentemente).

---

## 3. Requisitos del Sistema (EARS Format)

### 3.1 Filtros por Rango de Fechas (`RF-26`, `RF-15`, `RNF-04`, `RNF-07`, `RNF-14`, Apéndice C)

- **FLT-REQ-01 (Event-driven):** When an authenticated user requests `GET /api/v1/tasks` or `GET /api/v1/groups/{groupId}/tasks` supplying a valid date range (`dateField` = `CREATED` or `DUE`, together with `dateFrom` and/or `dateTo`), the system shall combine the date range predicate with `status` (`PENDING`, `COMPLETED`, `ALL`), `search`, `groupIds`, and `tagIds`, preserving the fixed composite Keyset sort order (`completed ASC` in `ALL`, `due_date ASC NULLS LAST`, `due_time ASC NULLS LAST`, `created_at ASC`, `id ASC`) and `KeysetPage<TaskResponse>` contract (`RF-15`, `RF-26`, `RNF-04`).
- **FLT-REQ-02 (State-driven):** While `dateField == CREATED` is active, the system shall evaluate date bounds strictly by calendar date (without time) in the authenticated user's persisted IANA `ZoneId` (`RNF-14`), converting `dateFrom` (when non-null) to the inclusive UTC lower bound `dateFrom.atStartOfDay(userZone).toInstant()` (`tasks.created_at >= lowerBound`) and `dateTo` (when non-null) to the exclusive UTC upper bound `dateTo.plusDays(1).atStartOfDay(userZone).toInstant()` (`tasks.created_at < upperBound`), supporting open ranges (only `dateFrom` or only `dateTo`) and single-day ranges (`dateFrom == dateTo`).
- **FLT-REQ-03 (State-driven):** While `dateField == DUE` is active, the system shall exclude all tasks with `due_date IS NULL`, ignore `due_time`, and match tasks whose calendar `due_date` satisfies `due_date >= dateFrom` (when `dateFrom != null`) and `due_date <= dateTo` (when `dateTo != null`), accepting past, current, and future dates, open ranges, and single-day ranges (`RF-26`).
- **FLT-REQ-04 (Unwanted event):** If a task listing request (`GET /api/v1/tasks` or `GET /api/v1/groups/{groupId}/tasks`) violates any date-range constraint, then the system shall reject the request with HTTP 400 Bad Request and a Spanish RFC 7807 `ProblemDetail` (`title: "Solicitud inválida"`, `RNF-07`, `RNF-14`), evaluating format parsing first and then the logical checks strictly in the following sequential order:
  1. Unrecognized `dateField` value or malformed ISO-8601 `dateFrom`/`dateTo` parameter: `"El cuerpo o parámetro de la solicitud no tiene un formato válido"`.
  2. `dateFrom != null || dateTo != null` while `dateField == null`: `"Debe especificar 'dateField' (CREATED o DUE) al filtrar por rango de fechas."`.
  3. `dateField != null` while `dateFrom == null && dateTo == null`: `"Debe especificar al menos 'dateFrom' o 'dateTo' al filtrar por rango de fechas."`.
  4. `dateFrom != null && dateTo != null && dateTo.isBefore(dateFrom)`: `"La fecha final no puede ser anterior a la fecha inicial."`.
  5. `dateField == CREATED` and (`(dateFrom != null && dateFrom.isAfter(todayInUserZone)) || (dateTo != null && dateTo.isAfter(todayInUserZone))`): `"No se aceptan fechas futuras al filtrar por fecha de creación."`.

### 3.2 Filtro por Etiquetas (`RF-26`, `RF-22`, `RNF-04`, `RNF-07`)

- **FLT-REQ-05 (Event-driven):** When an authenticated user requests tasks with a non-empty `tagIds` list on `GET /api/v1/groups/{groupId}/tasks` or on `GET /api/v1/tasks` with `groupIds` resolving to **exactly one** distinct group ID (`distinctGroupIds.size() == 1`), the system shall deduplicate `tagIds`, validate that all referenced tags exist and belong to that selected group (`FLT-REQ-07`), and return only tasks matching all other active filters that are associated with **at least one** of the requested tags (logical **OR** semantics) with zero duplicate task rows across Keyset pagination (`RF-26`, `RNF-04`).
- **FLT-REQ-06 (Unwanted event):** If an authenticated user supplies a non-empty `tagIds` parameter on `GET /api/v1/tasks` while `groupIds` is omitted/empty (`0` groups) or resolves to `2` or more distinct group IDs (`distinctGroupIds.size() != 1`), then the system shall reject the request with HTTP 400 Bad Request and a Spanish RFC 7807 `ProblemDetail` (`title: "Solicitud inválida"`, `detail: "El filtro por etiquetas solo está disponible cuando se selecciona exactamente un grupo."`, `RF-26`, `RNF-07`); an omitted or empty `?tagIds=` parameter shall be ignored regardless of the number of selected groups.
- **FLT-REQ-07 (Unwanted event):** When validating a non-empty deduplicated `tagIds` list for the single authorized group `G`, the system shall enforce deterministic error precedence in Spanish RFC 7807 `ProblemDetail`:
  1. If any ID in `tagIds` does not exist in `tags`: HTTP 404 Not Found (`title: "Recurso no encontrado"`, `detail: "Etiqueta no encontrada"`).
  2. If any existing tag in `tagIds` belongs to a group in which the authenticated user does not hold a membership: HTTP 403 Forbidden (`title: "Acceso denegado"`, `detail: "No tiene permisos para realizar esta acción"`).
  3. If any existing tag in `tagIds` belongs to a different group in which the authenticated user is a member (`tag.groupId != G.id`): HTTP 400 Bad Request (`title: "Solicitud inválida"`, `detail: "Todas las etiquetas del filtro deben pertenecer al grupo seleccionado."`).

### 3.3 Vista de Resultados vs. Vista de Grupos (`RF-24`, `RF-25`, `RF-26`, Apéndice C)

- **FLT-REQ-08 (State-driven):** While processing `GET /api/v1/tasks` when `groupIds` is omitted or empty **and** at least one general search (`search != null && !search.isBlank()`) or date-range filter (`dateField != null`) is active, the system shall activate **Result View** ("Vista de resultados", `RF-26`, Apéndice C), restricting results to:
  - All matching tasks belonging to the user's **individual** groups (`memberCount == 1`), **plus**
  - Strictly the matching tasks **assigned to the authenticated user** (`tasks.assigned_user_id == authenticatedUserId`) belonging to **shared** groups (`memberCount >= 2`), excluding unassigned tasks and tasks assigned to other members regardless of whether the authenticated user is `CREATOR`, `MANAGER`, or `VISITOR`.
- **FLT-REQ-09 (State-driven):** While processing `GET /api/v1/groups/{groupId}/tasks`, `GET /api/v1/tasks` with one or more `groupIds`, or `GET /api/v1/tasks` with no `groupIds`, no non-blank `search`, and no `dateField` (default Group View, `RF-24`), the system shall return all matching tasks across the selected/accessible groups regardless of role or assignment (`RF-24`, Apéndice C).

### 3.4 Gestión de Etiquetas del Grupo (`RF-23`, `RF-22`, `RF-09`, `RNF-04`, `RNF-07`, `RNF-17`, Apéndice B)

- **GTM-REQ-01 (Event-driven):** When an authenticated member (`CREATOR`, `MANAGER`, or `VISITOR`) requests `GET /api/v1/groups/{groupId}/tags` (with optional prefix `query`, `cursor`, and `limit` `1..50` default `20`), the system shall return HTTP 200 OK containing a `KeysetPage<GroupTagResponse>` ordered deterministically by `name ASC, id ASC`, including both used and unused tags (`RF-22`, `RF-23`), where each `GroupTagResponse` additively exposes `id`, `groupId`, `name`, `taskCount` (`long >= 0`, total count of **all** tasks currently associated with the tag in that group — **both pending and completed**, regardless of assignee or caller role per `RF-24` — hydrated without N+1 queries), and `createdAt`; `POST /api/v1/groups/{groupId}/tags` shall likewise return `GroupTagResponse` (`taskCount = 0` on `201 Created`, or current total `taskCount` on `200 OK` reuse), while `TaskResponse.tags` continues returning lightweight `TagResponse` (`id`, `groupId`, `name`, `createdAt`).
- **GTM-REQ-02 (Event-driven):** When a `CREATOR` or `MANAGER` submits `PATCH /api/v1/groups/{groupId}/tags/{tagId}` with `{ "name": "..." }` (ignoring unknown/server-managed JSON properties such as `id`, `groupId`, `taskCount`, `createdAt`), the system shall trim `name`, validate `1 <= char_length(TRIM(name)) <= 30` and no `,`/`;` delimiters (`TAG-REQ-01`), verify group existence (`404` `"Grupo no encontrado"`) and `CREATOR`/`MANAGER` role (`403`), verify tag existence (`404` `"Etiqueta no encontrada"`) and group ownership (`403` if `{tagId}` belongs to a group where the user is not `CREATOR`/`MANAGER`, `404` `"Etiqueta no encontrada"` if `{tagId}` belongs to another group where the user is `CREATOR`/`MANAGER`), and:
  - If the trimmed `name` equals the tag's current `name` verbatim: act idempotently and return HTTP 200 OK with `GroupTagResponse`.
  - If a **different** tag (`other.id != tagId`) in `{groupId}` matches `TRIM(LOWER(other.name)) == TRIM(LOWER(name))`: reject with HTTP 409 Conflict (`title: "Conflicto de estado"`, `detail: "Ya existe una etiqueta con ese nombre en el grupo"`).
  - Otherwise (including casing-only updates on the same tag, e.g. `"urgente"` -> `"Urgente"`): update `tags.name`, reflect the updated name automatically on all tasks linked via `task_tags` without emitting `TASK_UPDATED` notifications, and return HTTP 200 OK with `GroupTagResponse` (`RF-22`, `RF-23`).
- **GTM-REQ-03 (Unwanted event):** If a rename request to `PATCH /api/v1/groups/{groupId}/tags/{tagId}` omits `name`, sets `name` to `null`/blank, exceeds 30 characters after trimming, or contains `,` or `;`, then the system shall reject the request with HTTP 400 Bad Request and a Spanish RFC 7807 `ProblemDetail` (`title: "Error de validación"`, `detail: "Uno o más campos contienen errores de validación"`) including an `invalidParams` entry for `"name"`; concurrent rename collisions on the group normalized uniqueness constraint shall return HTTP 409 Conflict (`"Ya existe una etiqueta con ese nombre en el grupo"`) rather than HTTP 500 (`RNF-07`, `RNF-17`).
- **GTM-REQ-04 (Ubiquitous):** The system shall preserve full group-level deletion via `DELETE /api/v1/groups/{groupId}/tags/{tagId}` for both unused (`taskCount == 0`) and used (`taskCount > 0`) tags exclusively by `CREATOR` and `MANAGER` (`VISITOR` and non-members -> `403`), cascading `task_tags` removal, emitting `TASK_UPDATED` for affected assigned tasks of other members in shared groups (`COL-REQ-02`), and returning HTTP 204 No Content (`RF-22`, `RF-23`, `RF-09`).

### 3.5 Seguridad, Precedencia y Contratos RFC 7807 (`RNF-07`, `RNF-14`, `RNF-18`)

- **FLT-REQ-10 (Unwanted event):** Across all task-filtering and tag-management endpoints, the system shall enforce session authentication (`401 Unauthorized` `"No autenticado"`), CSRF validation on `PATCH`/`POST`/`DELETE` (`403 Forbidden` `"Token CSRF ausente o inválido para la solicitud."`), localized Spanish RFC 7807 `ProblemDetail` responses (`RNF-07`, `RNF-14`, `RNF-18`), and a single strict sequential validation precedence chain:
  1. Parameter parsing / type mismatch and Bean Validation (`400`, including `dateField`/`dateFrom`/`dateTo`/`limit`/`cursor` format errors and tag `name` validation).
  2. Date-range logical checks (`FLT-REQ-04` steps 2–5: `400`).
  3. Single-group `tagIds` rule (`FLT-REQ-06`: `400`).
  4. Group existence (`404`) and membership/role authorization (`403`).
  5. `tagIds` existence (`404`) -> accessible group membership (`403`) -> selected-group ownership (`400`) (`FLT-REQ-07`), or target `{tagId}` existence/ownership (`404`/`403`) on `PATCH`/`DELETE`.
  6. `limit` bounds (`1..50`) and `cursor` validation (`TSK-REQ-20`, `TSK-REQ-21`, `TAG-REQ-04`: `400`).
  7. Domain state conflicts (`409` on duplicate or concurrent tag rename collision, `GTM-REQ-02`/`03`).

---

## 4. Casos Borde y Condiciones de Fallo (Edge Cases)

- **EC-01 (Frontera de zona horaria y DST en `dateField = CREATED` — `RF-26`, `RNF-14`):** Un usuario con zona horaria `America/Bogota` (`UTC-5`) crea una tarea a las `2026-12-10T03:00:00Z` (`2026-12-09 22:00` locales). Filtrar `dateField=CREATED&dateFrom=2026-12-09&dateTo=2026-12-09` incluye esa tarea, mientras que `dateFrom=2026-12-10&dateTo=2026-12-10` la excluye. En días de cambio de horario DST (23 h o 25 h locales), usar `[dateFrom 00:00, (dateTo + 1d) 00:00)` en `userZone` captura exactamente el día calendario local completo.
- **EC-02 (Rechazo de fechas futuras en `CREATED` según `userZone` — `RF-26`):** Si en UTC ya es `2026-12-11T02:00:00Z` pero en `America/Bogota` (`UTC-5`) sigue siendo `2026-12-10 21:00`, enviar `dateField=CREATED&dateTo=2026-12-10` es válido (`200 OK`), mientras que `dateField=CREATED&dateTo=2026-12-11` (o `dateFrom=2026-12-11`) es rechazado con `HTTP 400 Bad Request` (`"No se aceptan fechas futuras al filtrar por fecha de creación."`).
- **EC-03 (Rango `DUE` excluye tareas sin fecha, ignora `dueTime` y admite rangos abiertos/futuros — `RF-26`):** Una tarea sin `dueDate` nunca aparece al filtrar por `dateField=DUE` (aunque `dateFrom` o `dateTo` sea abierto). Una tarea con `dueDate=2027-01-15` y `dueTime=23:59` coincide con `dateField=DUE&dateFrom=2027-01-15&dateTo=2027-01-15`. Solo `dateFrom` o solo `dateTo` funcionan como rangos abiertos.
- **EC-04 (Combinaciones inválidas de parámetros de rango de fechas):**
  - `?dateFrom=2026-12-01` sin `dateField` -> `400` (`"Debe especificar 'dateField' (CREATED o DUE) al filtrar por rango de fechas."`).
  - `?dateField=DUE` sin `dateFrom` ni `dateTo` -> `400` (`"Debe especificar al menos 'dateFrom' o 'dateTo' al filtrar por rango de fechas."`).
  - `?dateField=DUE&dateFrom=2026-12-20&dateTo=2026-12-10` -> `400` (`"La fecha final no puede ser anterior a la fecha inicial."`).
  - `?dateField=INVALID&dateFrom=2026-12-01` o `?dateField=DUE&dateFrom=no-date` -> `400` (`"El cuerpo o parámetro de la solicitud no tiene un formato válido"`).
- **EC-05 (Regla de grupo único para `tagIds` — `RF-26`):**
  - `GET /api/v1/tasks?tagIds=10` (sin `groupIds`) -> `400` (`"El filtro por etiquetas solo está disponible cuando se selecciona exactamente un grupo."`).
  - `GET /api/v1/tasks?groupIds=1&groupIds=2&tagIds=10` (2 grupos distintos) -> `400`.
  - `GET /api/v1/tasks?groupIds=1&groupIds=1&tagIds=10` (ID duplicado que deduplica a 1 grupo) -> `200 OK`.
  - `GET /api/v1/tasks?groupIds=1&groupIds=2&tagIds=` (`tagIds` vacío) -> `200 OK` sin filtro de etiquetas.
- **EC-06 (Precedencia de errores en `tagIds` — `FLT-REQ-07`):**
  - `tagIds` con un ID inexistente -> `404` (`"Etiqueta no encontrada"`).
  - `tagIds` con una etiqueta de un grupo donde el usuario no es miembro -> `403` (`"No tiene permisos para realizar esta acción"`).
  - `tagIds` con una etiqueta de otro grupo donde el usuario sí es miembro -> `400` (`"Todas las etiquetas del filtro deben pertenecer al grupo seleccionado."`).
  - `tagIds` con una etiqueta sin uso (`taskCount == 0`) perteneciente al grupo seleccionado -> `200 OK` con `KeysetPage` vacía.
- **EC-07 (Semántica OR y cero duplicados en paginación Keyset con múltiples `tagIds` — `RF-26`, `RNF-04`):** Si la Tarea T1 tiene las etiquetas `A` y `B`, y el usuario consulta `GET /api/v1/groups/{groupId}/tasks?tagIds=A&tagIds=B&limit=1`, T1 aparece exactamente **una vez** y la paginación con `nextCursor` recorre las tareas restantes sin omitir ni duplicar registros.
- **EC-08 (Vista de resultados vs. Vista de grupos en grupos compartidos — `RF-24`, `RF-26`, Apéndice C):** Un usuario tiene un grupo individual `"Personal"` (3 tareas), y un grupo compartido `"Equipo"` (5 tareas: 2 asignadas al usuario, 2 asignadas a otro miembro, 1 sin asignar; el usuario es `CREATOR` o `VISITOR`):
  - `GET /api/v1/tasks?status=PENDING` (sin `groupIds`, sin `search` o con `?search=   `, sin `dateField`) -> Vista de grupos: retorna las 8 tareas (`3 + 5`).
  - `GET /api/v1/tasks?search=tarea` o `GET /api/v1/tasks?dateField=CREATED&dateTo=...` (sin `groupIds`) -> Vista de resultados: retorna solo las coincidentes de `"Personal"` más **únicamente** las 2 asignadas al usuario en `"Equipo"` (excluye las 2 ajenas y la 1 huérfana).
  - `GET /api/v1/tasks?groupIds={equipoId}&search=tarea` o `GET /api/v1/groups/{equipoId}/tasks?search=tarea` -> Vista de grupos: retorna todas las coincidentes de `"Equipo"` sin importar el asignado (incluso si el usuario es `VISITOR`).
- **EC-09 (Casos combinados del Apéndice C):** Los 4 casos del Apéndice C (`status=PENDING + DUE`, `status=COMPLETED + 1 grupo + tagIds`, `status=ALL + search + CREATED`, `status=PENDING + search sin grupo`) funcionan combinados con `cursor` y `limit` respetando `completed ASC` en `ALL`.
- **EC-10 (Renombrado de etiquetas: solo mayúsculas, idempotencia, colisión y concurrencia — `RF-22`, `RF-23`, `RNF-17`):**
  - Renombrar `"urgente"` (id=10) a `"Urgente"` en el mismo grupo -> `200 OK` (actualiza `name` sin conflicto, reflejándose en todas las tareas asociadas sin emitir `TASK_UPDATED`).
  - Renombrar `"Urgente"` (id=10) a `"  Urgente  "` -> `200 OK` idempotente.
  - Renombrar `"api"` (id=11) a `" URGENTE "` cuando existe `"Urgente"` (id=10) en el mismo grupo -> `409 Conflict` (`"Ya existe una etiqueta con ese nombre en el grupo"`). Si dos peticiones concurrentes intentan renombrar dos etiquetas distintas al mismo nombre normalizado, una gana (`200 OK`) y la otra responde `409 Conflict` (nunca `500`).
  - Un `VISITOR` intentando `PATCH /api/v1/groups/{groupId}/tags/{tagId}` recibe `403 Forbidden`.
- **EC-11 (Ciclo de etiquetas sin uso en la pantalla de gestión — `RF-23`):** Una etiqueta creada sin asociarse a tareas (o cuyas tareas fueron eliminadas/desasociadas) aparece en `GET /api/v1/groups/{groupId}/tags` con `taskCount: 0` para todos los roles del grupo, puede renombrarse (`PATCH` por `CREATOR`/`MANAGER`) y eliminarse (`DELETE` por `CREATOR`/`MANAGER`).
- **EC-12 (Seguridad, CSRF e ignorado de campos desconocidos):** Todas las rutas requieren sesión (`401`), `PATCH /api/v1/groups/{groupId}/tags/{tagId}` exige CSRF (`403`) e ignora campos desconocidos o controlados por el servidor (`id`, `groupId`, `taskCount`, `createdAt`).

---

## 5. Matriz de Trazabilidad

| ID Requisito | Origen (SRS / SVD / Specs Previas) | Capacidad / Contrato | Verificación Esperada |
| :--- | :--- | :--- | :--- |
| **FLT-REQ-01** | RF-15, RF-26, RNF-04 | Combinación de `dateField`/`dateFrom`/`dateTo` con `status`, `search`, `groupIds`, `tagIds` y Keyset | Tests integración filtros combinados |
| **FLT-REQ-02** | RF-26, RNF-14 | Rango `CREATED` en `userZone` `[dateFrom 00:00, (dateTo+1d) 00:00)` UTC, abierto y un día | Tests unitarios + integración `EC-01` |
| **FLT-REQ-03** | RF-26 | Rango `DUE` inclusivo sobre `due_date`, excluyendo `due_date IS NULL` e ignorando `due_time` | Tests integración `EC-03` |
| **FLT-REQ-04** | RF-26, RNF-07, RNF-14 | Rechazos `400` en español (`dateField` faltante, rango vacío, `dateTo < dateFrom`, futuro en `CREATED`, formato) | Tests integración `EC-02`, `EC-04` |
| **FLT-REQ-05**..**07** | RF-22, RF-26, RNF-04, RNF-07 | Filtro `tagIds` OR sin duplicados Keyset, restricción a exactamente 1 grupo (`400`), precedencia `404->403->400` | Tests integración `EC-05`, `EC-06`, `EC-07` |
| **FLT-REQ-08**, **09** | RF-24, RF-25, RF-26, Apéndice C | Vista de resultados (`search`/fecha sin `groupIds`: asignadas en compartidos + todas en individuales) vs. Vista de grupos | Tests integración `EC-08`, `EC-09` |
| **GTM-REQ-01** | RF-22, RF-23, RNF-04 | `GroupTagResponse` aditivo con `taskCount` sin N+1 en `GET`/`POST /groups/{id}/tags` (incl. sin uso) | Tests integración `EC-11` |
| **GTM-REQ-02**, **03** | RF-09, RF-22, RF-23, RNF-07, RNF-17, Apéndice B | `PATCH /groups/{id}/tags/{tagId}` (`CREATOR`/`MANAGER`, `1..30` sin `,`/`;`, casing ok, colisión `409` incl. concurrencia, sin `TASK_UPDATED`) | Tests integración + concurrencia `EC-10` |
| **GTM-REQ-04** | RF-09, RF-22, RF-23, COL-REQ-02 | `DELETE /groups/{id}/tags/{tagId}` para usadas/sin uso, cascada y `TASK_UPDATED` | Tests integración `EC-11` |
| **FLT-REQ-10** | RNF-07, RNF-14, RNF-18 | `401`, CSRF `403`, orden determinista de validación y RFC 7807 en español | Tests integración seguridad `EC-12` |
