package com.eyelesscode.task_by_task.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.lenient;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.eyelesscode.task_by_task.shared.AbstractIntegrationTest;
import com.eyelesscode.task_by_task.shared.ratelimit.RateLimitService;
import com.eyelesscode.task_by_task.user.UserRepository;
import jakarta.servlet.http.Cookie;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.session.Session;
import org.springframework.session.web.http.SessionRepositoryFilter;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

class SubtaskLifecycleIntegrationTest extends AbstractIntegrationTest {

    // 2027-01-10 09:00:00 America/Bogota (UTC-5)
    private static final Instant T0 = Instant.parse("2027-01-10T14:00:00Z");
    private static final Instant T1 = Instant.parse("2027-01-10T14:05:00Z");

    @Autowired private WebApplicationContext context;
    @Autowired private SessionRepositoryFilter<? extends Session> sessionRepositoryFilter;
    @Autowired private UserRepository userRepository;
    @Autowired private RateLimitService rateLimitService;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private ObjectMapper objectMapper;

    @MockitoBean private Clock clock;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        setClock(T0);
        mockMvc =
                MockMvcBuilders.webAppContextSetup(context)
                        .addFilters(sessionRepositoryFilter)
                        .apply(springSecurity())
                        .build();
        rateLimitService.clear();
        jdbcTemplate.execute("DELETE FROM scheduled_tasks");
        jdbcTemplate.execute("DELETE FROM SPRING_SESSION");
        userRepository.deleteAll();
    }

    private void setClock(Instant instant) {
        lenient().when(clock.instant()).thenReturn(instant);
        lenient().when(clock.getZone()).thenReturn(ZoneOffset.UTC);
    }

    private record AuthenticatedUser(Long userId, Long personalGroupId, Cookie sessionCookie) {}

    private AuthenticatedUser registerAndGetSession(String email, String username)
            throws Exception {
        String payload =
                String.format(
                        """
                        {
                          "email": "%s",
                          "username": "%s",
                          "displayName": "Test User",
                          "password": "Password123",
                          "timezone": "America/Bogota"
                        }
                        """,
                        email, username);

        MvcResult result =
                mockMvc.perform(
                                post("/api/v1/auth/register")
                                        .with(csrf())
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(payload))
                        .andExpect(status().isCreated())
                        .andReturn();

        rateLimitService.clear();

        JsonNode body = objectMapper.readTree(result.getResponse().getContentAsString());
        Long userId = body.get("user").get("id").asLong();
        Cookie cookie = result.getResponse().getCookie("SESSION");
        assertThat(cookie).isNotNull();

        Long personalGroupId =
                jdbcTemplate.queryForObject(
                        "SELECT id FROM groups WHERE creator_id = ? AND is_personal = TRUE",
                        Long.class,
                        userId);

        return new AuthenticatedUser(userId, personalGroupId, cookie);
    }

    private Long createGroup(Cookie cookie, String name) throws Exception {
        MvcResult result =
                mockMvc.perform(
                                post("/api/v1/groups")
                                        .cookie(cookie)
                                        .with(csrf())
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content("{\"name\": \"" + name + "\"}"))
                        .andExpect(status().isCreated())
                        .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).get("id").asLong();
    }

    private JsonNode createTask(AuthenticatedUser user, String jsonBody) throws Exception {
        MvcResult result =
                mockMvc.perform(
                                post("/api/v1/groups/" + user.personalGroupId() + "/tasks")
                                        .cookie(user.sessionCookie())
                                        .with(csrf())
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(jsonBody))
                        .andExpect(status().isCreated())
                        .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    private int countScheduledJobs(String taskName, String taskInstance) {
        Integer count =
                jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM scheduled_tasks WHERE task_name = ? AND"
                                + " task_instance = ?",
                        Integer.class,
                        taskName,
                        taskInstance);
        return count != null ? count : 0;
    }

    @Test
    @DisplayName(
            "POST /groups/{id}/tasks acepta subtareas iniciales recortadas y duplicadas, y rechaza"
                    + " entradas inválidas (SUB-REQ-02/03/04)")
    void shouldCreateTaskWithInitialSubtasksAndRejectInvalidOnes() throws Exception {
        AuthenticatedUser user = registerAndGetSession("sub-create@example.com", "subcreate");

        JsonNode created =
                createTask(
                        user,
                        """
                        {
                          "title": "Preparar presentación",
                          "subtasks": ["  Revisar datos  ", "Revisar datos", "Enviar correo"]
                        }
                        """);

        Long taskId = created.get("id").asLong();
        assertThat(created.get("subtasks")).hasSize(3);
        assertThat(created.get("subtasks").get(0).get("title").asText()).isEqualTo("Revisar datos");
        assertThat(created.get("subtasks").get(1).get("title").asText()).isEqualTo("Revisar datos");
        assertThat(created.get("subtasks").get(2).get("title").asText()).isEqualTo("Enviar correo");
        assertThat(created.get("subtasks").get(0).get("completed").asBoolean()).isFalse();
        assertThat(created.get("subtasks").get(0).get("taskId").asLong()).isEqualTo(taskId);
        assertThat(created.get("reminders")).isEmpty();

        // List endpoint also includes subtasks
        mockMvc.perform(
                        get("/api/v1/tasks")
                                .cookie(user.sessionCookie())
                                .param("status", "PENDING"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].subtasks.length()").value(3));

        // 26 subtasks -> 400
        StringBuilder twentySix = new StringBuilder("[");
        for (int i = 0; i < 26; i++) {
            if (i > 0) twentySix.append(",");
            twentySix.append("\"S").append(i).append("\"");
        }
        twentySix.append("]");

        mockMvc.perform(
                        post("/api/v1/groups/" + user.personalGroupId() + "/tasks")
                                .cookie(user.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        "{\"title\": \"Demasiadas\", \"subtasks\": "
                                                + twentySix
                                                + "}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.title").value("Error de validación"))
                .andExpect(jsonPath("$.invalidParams[0].name").value("subtasks"));

        // Blank, null, > 50 chars -> 400
        for (String badList : List.of("[\"   \"]", "[null]", "[\"" + "a".repeat(51) + "\"]")) {
            mockMvc.perform(
                            post("/api/v1/groups/" + user.personalGroupId() + "/tasks")
                                    .cookie(user.sessionCookie())
                                    .with(csrf())
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(
                                            "{\"title\": \"Inválida\", \"subtasks\": "
                                                    + badList
                                                    + "}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.title").value("Error de validación"));
        }
    }

    @Test
    @DisplayName(
            "EC-01/EC-02/EC-04: sincronización bidireccional entre subtareas, tarea padre y jobs"
                    + " de vencimiento/recordatorio")
    void shouldSynchronizeParentTaskAndScheduledJobsBidirectionally() throws Exception {
        AuthenticatedUser user = registerAndGetSession("sub-sync@example.com", "subsync");

        // Task due 2027-01-10 15:00 Bogota (20:00Z); T0 is 09:00 Bogota (14:00Z)
        JsonNode created =
                createTask(
                        user,
                        """
                        {
                          "title": "Entrega final",
                          "dueDate": "2027-01-10",
                          "dueTime": "15:00:00",
                          "subtasks": ["Paso 1", "Paso 2"],
                          "reminders": ["MINUTES_30"]
                        }
                        """);
        Long taskId = created.get("id").asLong();
        Long s1 = created.get("subtasks").get(0).get("id").asLong();
        Long s2 = created.get("subtasks").get(1).get("id").asLong();

        assertThat(countScheduledJobs("task-due-notification", "task-due-" + taskId)).isEqualTo(1);
        assertThat(
                        countScheduledJobs(
                                "task-reminder-notification",
                                "task-reminder-" + taskId + "-MINUTES_30"))
                .isEqualTo(1);

        // Complete first subtask -> parent stays pending
        mockMvc.perform(
                        patch("/api/v1/tasks/" + taskId + "/subtasks/" + s1 + "/completion")
                                .cookie(user.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"completed\": true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.completed").value(true));

        // Idempotent repeat -> 200 OK
        mockMvc.perform(
                        patch("/api/v1/tasks/" + taskId + "/subtasks/" + s1 + "/completion")
                                .cookie(user.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"completed\": true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.completed").value(true));

        mockMvc.perform(get("/api/v1/tasks/" + taskId).cookie(user.sessionCookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.completed").value(false));

        // EC-02: complete last subtask -> parent completes & jobs canceled
        setClock(T1);
        mockMvc.perform(
                        patch("/api/v1/tasks/" + taskId + "/subtasks/" + s2 + "/completion")
                                .cookie(user.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"completed\": true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.completed").value(true));

        mockMvc.perform(get("/api/v1/tasks/" + taskId).cookie(user.sessionCookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.completed").value(true))
                .andExpect(jsonPath("$.completedAt").isNotEmpty());
        assertThat(countScheduledJobs("task-due-notification", "task-due-" + taskId)).isZero();
        assertThat(
                        countScheduledJobs(
                                "task-reminder-notification",
                                "task-reminder-" + taskId + "-MINUTES_30"))
                .isZero();

        // EC-01: adding a new subtask to a completed parent reopens parent & reschedules jobs
        mockMvc.perform(
                        post("/api/v1/tasks/" + taskId + "/subtasks")
                                .cookie(user.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"title\": \"Paso 3\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.completed").value(false));

        mockMvc.perform(get("/api/v1/tasks/" + taskId).cookie(user.sessionCookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.completed").value(false))
                .andExpect(jsonPath("$.completedAt").doesNotExist());
        assertThat(countScheduledJobs("task-due-notification", "task-due-" + taskId)).isEqualTo(1);
        assertThat(
                        countScheduledJobs(
                                "task-reminder-notification",
                                "task-reminder-" + taskId + "-MINUTES_30"))
                .isEqualTo(1);

        // EC-04: completing parent marks all subtasks completed; unchecking parent marks all false
        mockMvc.perform(
                        patch("/api/v1/tasks/" + taskId + "/completion")
                                .cookie(user.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"completed\": true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.completed").value(true))
                .andExpect(jsonPath("$.subtasks[0].completed").value(true))
                .andExpect(jsonPath("$.subtasks[1].completed").value(true))
                .andExpect(jsonPath("$.subtasks[2].completed").value(true));
        assertThat(countScheduledJobs("task-due-notification", "task-due-" + taskId)).isZero();

        mockMvc.perform(
                        patch("/api/v1/tasks/" + taskId + "/completion")
                                .cookie(user.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"completed\": false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.completed").value(false))
                .andExpect(jsonPath("$.subtasks[0].completed").value(false))
                .andExpect(jsonPath("$.subtasks[1].completed").value(false))
                .andExpect(jsonPath("$.subtasks[2].completed").value(false));
        assertThat(countScheduledJobs("task-due-notification", "task-due-" + taskId)).isEqualTo(1);

        // Unchecking a subtask on a completed parent reopens parent & reschedules jobs
        mockMvc.perform(
                        patch("/api/v1/tasks/" + taskId + "/completion")
                                .cookie(user.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"completed\": true}"))
                .andExpect(status().isOk());
        mockMvc.perform(
                        patch("/api/v1/tasks/" + taskId + "/subtasks/" + s1 + "/completion")
                                .cookie(user.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"completed\": false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.completed").value(false));
        mockMvc.perform(get("/api/v1/tasks/" + taskId).cookie(user.sessionCookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.completed").value(false));
        assertThat(countScheduledJobs("task-due-notification", "task-due-" + taskId)).isEqualTo(1);
    }

    @Test
    @DisplayName(
            "EC-03: borrar la última subtarea pendiente completa al padre; borrar la única"
                    + " subtarea conserva su estado")
    void shouldHandleDeletionEdgeCasesOnParentState() throws Exception {
        AuthenticatedUser user = registerAndGetSession("sub-del@example.com", "subdel");

        JsonNode created =
                createTask(
                        user,
                        """
                        {
                          "title": "Con dos subtareas",
                          "subtasks": ["Hecha", "Pendiente"]
                        }
                        """);
        Long taskId = created.get("id").asLong();
        Long doneId = created.get("subtasks").get(0).get("id").asLong();
        Long pendingId = created.get("subtasks").get(1).get("id").asLong();

        mockMvc.perform(
                        patch("/api/v1/tasks/" + taskId + "/subtasks/" + doneId + "/completion")
                                .cookie(user.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"completed\": true}"))
                .andExpect(status().isOk());

        // Delete the only pending subtask -> remaining [true] -> parent auto-completes
        mockMvc.perform(
                        delete("/api/v1/tasks/" + taskId + "/subtasks/" + pendingId)
                                .cookie(user.sessionCookie())
                                .with(csrf()))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/v1/tasks/" + taskId).cookie(user.sessionCookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.completed").value(true))
                .andExpect(jsonPath("$.subtasks.length()").value(1));

        // Delete the only remaining subtask -> parent stays completed
        mockMvc.perform(
                        delete("/api/v1/tasks/" + taskId + "/subtasks/" + doneId)
                                .cookie(user.sessionCookie())
                                .with(csrf()))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/v1/tasks/" + taskId).cookie(user.sessionCookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.completed").value(true))
                .andExpect(jsonPath("$.subtasks").isEmpty());

        // Same check on a pending task with a single pending subtask -> stays pending
        JsonNode singlePending =
                createTask(user, "{\"title\": \"Sola\", \"subtasks\": [\"Única\"]}");
        Long singleTaskId = singlePending.get("id").asLong();
        Long singleSubId = singlePending.get("subtasks").get(0).get("id").asLong();
        mockMvc.perform(
                        delete("/api/v1/tasks/" + singleTaskId + "/subtasks/" + singleSubId)
                                .cookie(user.sessionCookie())
                                .with(csrf()))
                .andExpect(status().isNoContent());
        mockMvc.perform(get("/api/v1/tasks/" + singleTaskId).cookie(user.sessionCookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.completed").value(false));
    }

    @Test
    @DisplayName(
            "PATCH título ignora campos desconocidos/completed; copia, movimiento y borrado en"
                    + " cascada preservan invariantes (SUB-REQ-08/14/15)")
    void shouldUpdateTitleCopyMoveAndCascadeDeleteSubtasks() throws Exception {
        AuthenticatedUser user = registerAndGetSession("sub-ops@example.com", "subops");
        Long secondGroupId = createGroup(user.sessionCookie(), "Trabajo");

        JsonNode created =
                createTask(
                        user,
                        """
                        {
                          "title": "Original",
                          "subtasks": ["Uno", "Dos"]
                        }
                        """);
        Long taskId = created.get("id").asLong();
        Long s1 = created.get("subtasks").get(0).get("id").asLong();

        // Mark first completed
        mockMvc.perform(
                        patch("/api/v1/tasks/" + taskId + "/subtasks/" + s1 + "/completion")
                                .cookie(user.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"completed\": true}"))
                .andExpect(status().isOk());

        // Rename title passing completed:false and unknown field -> completed remains true
        setClock(T1);
        mockMvc.perform(
                        patch("/api/v1/tasks/" + taskId + "/subtasks/" + s1)
                                .cookie(user.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        """
                                        {
                                          "title": "  Uno editado  ",
                                          "completed": false,
                                          "extraField": "ignored"
                                        }
                                        """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("Uno editado"))
                .andExpect(jsonPath("$.completed").value(true));

        // Copy preserves subtasks & completed state with new IDs
        MvcResult copyResult =
                mockMvc.perform(
                                post("/api/v1/tasks/" + taskId + "/copy")
                                        .cookie(user.sessionCookie())
                                        .with(csrf())
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content("{\"targetGroupId\": " + secondGroupId + "}"))
                        .andExpect(status().isCreated())
                        .andExpect(jsonPath("$.subtasks.length()").value(2))
                        .andExpect(jsonPath("$.subtasks[0].title").value("Uno editado"))
                        .andExpect(jsonPath("$.subtasks[0].completed").value(true))
                        .andExpect(jsonPath("$.subtasks[1].title").value("Dos"))
                        .andExpect(jsonPath("$.subtasks[1].completed").value(false))
                        .andReturn();
        JsonNode copied = objectMapper.readTree(copyResult.getResponse().getContentAsString());
        Long copiedTaskId = copied.get("id").asLong();
        assertThat(copied.get("subtasks").get(0).get("id").asLong()).isNotEqualTo(s1);

        // Move preserves subtasks
        mockMvc.perform(
                        post("/api/v1/tasks/" + copiedTaskId + "/move")
                                .cookie(user.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"targetGroupId\": " + user.personalGroupId() + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.subtasks.length()").value(2));

        // Delete cascades subtasks
        mockMvc.perform(delete("/api/v1/tasks/" + taskId).cookie(user.sessionCookie()).with(csrf()))
                .andExpect(status().isNoContent());
        Integer remaining =
                jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM subtasks WHERE task_id = ?", Integer.class, taskId);
        assertThat(remaining).isZero();
    }

    @Test
    @DisplayName("EC-05: concurrencia real al agregar la subtarea #25 permite solo una (201/409)")
    void shouldEnforce25SubtaskLimitUnderRealConcurrency() throws Exception {
        AuthenticatedUser user = registerAndGetSession("sub-conc@example.com", "subconc");

        StringBuilder twentyFour = new StringBuilder("[");
        for (int i = 0; i < 24; i++) {
            if (i > 0) twentyFour.append(",");
            twentyFour.append("\"Paso ").append(i + 1).append("\"");
        }
        twentyFour.append("]");
        JsonNode created =
                createTask(user, "{\"title\": \"Límite 25\", \"subtasks\": " + twentyFour + "}");
        Long taskId = created.get("id").asLong();

        CountDownLatch startGate = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        List<Integer> statuses = Collections.synchronizedList(new ArrayList<>());

        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                final int idx = i;
                futures.add(
                        executor.submit(
                                () -> {
                                    startGate.await();
                                    int statusCode =
                                            mockMvc.perform(
                                                            post("/api/v1/tasks/"
                                                                            + taskId
                                                                            + "/subtasks")
                                                                    .cookie(user.sessionCookie())
                                                                    .with(csrf())
                                                                    .contentType(
                                                                            MediaType
                                                                                    .APPLICATION_JSON)
                                                                    .content(
                                                                            "{\"title\": \"Carrera "
                                                                                    + idx
                                                                                    + "\"}"))
                                                    .andReturn()
                                                    .getResponse()
                                                    .getStatus();
                                    statuses.add(statusCode);
                                    return null;
                                }));
            }
            startGate.countDown();
            for (Future<?> f : futures) {
                f.get(15, TimeUnit.SECONDS);
            }
        } finally {
            executor.shutdownNow();
        }

        assertThat(statuses).containsExactlyInAnyOrder(201, 409);
        Integer total =
                jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM subtasks WHERE task_id = ?", Integer.class, taskId);
        assertThat(total).isEqualTo(25);

        // Sequential 26th -> 409 Conflict with Spanish ProblemDetail
        mockMvc.perform(
                        post("/api/v1/tasks/" + taskId + "/subtasks")
                                .cookie(user.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"title\": \"Sobrante\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(SubtaskTitleRules.MAX_COUNT_MESSAGE));
    }

    @Test
    @DisplayName("Seguridad: 401 sin sesión, 403 sin CSRF y precedencia 404 -> 403 -> 404")
    void shouldEnforceAuthCsrfAndOwnershipPrecedence() throws Exception {
        AuthenticatedUser owner = registerAndGetSession("sub-owner@example.com", "subowner");
        AuthenticatedUser other = registerAndGetSession("sub-other@example.com", "subother");

        JsonNode ownerTask1 = createTask(owner, "{\"title\": \"T1\", \"subtasks\": [\"S1\"]}");
        JsonNode ownerTask2 = createTask(owner, "{\"title\": \"T2\", \"subtasks\": [\"S2\"]}");
        Long taskId1 = ownerTask1.get("id").asLong();
        Long taskId2 = ownerTask2.get("id").asLong();
        Long subId1 = ownerTask1.get("subtasks").get(0).get("id").asLong();
        Long subId2 = ownerTask2.get("subtasks").get(0).get("id").asLong();

        // 401 unauthenticated
        mockMvc.perform(get("/api/v1/tasks/" + taskId1 + "/subtasks"))
                .andExpect(status().isUnauthorized());

        // 403 missing CSRF
        mockMvc.perform(
                        post("/api/v1/tasks/" + taskId1 + "/subtasks")
                                .cookie(owner.sessionCookie())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"title\": \"Sin CSRF\"}"))
                .andExpect(status().isForbidden());

        // 404 non-existent task
        mockMvc.perform(get("/api/v1/tasks/999999/subtasks").cookie(other.sessionCookie()))
                .andExpect(status().isNotFound());

        // 403 task owned by someone else
        mockMvc.perform(get("/api/v1/tasks/" + taskId1 + "/subtasks").cookie(other.sessionCookie()))
                .andExpect(status().isForbidden());
        mockMvc.perform(
                        patch("/api/v1/tasks/" + taskId1 + "/subtasks/" + subId1)
                                .cookie(other.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"title\": \"Intruso\"}"))
                .andExpect(status().isForbidden());

        // 404 subtask belonging to a different task of the same owner
        mockMvc.perform(
                        patch("/api/v1/tasks/" + taskId1 + "/subtasks/" + subId2)
                                .cookie(owner.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"title\": \"Cruzada\"}"))
                .andExpect(status().isNotFound());
        mockMvc.perform(
                        delete("/api/v1/tasks/" + taskId2 + "/subtasks/" + subId1)
                                .cookie(owner.sessionCookie())
                                .with(csrf()))
                .andExpect(status().isNotFound());

        // 404 non-existent subtask
        mockMvc.perform(
                        patch("/api/v1/tasks/" + taskId1 + "/subtasks/999999/completion")
                                .cookie(owner.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"completed\": true}"))
                .andExpect(status().isNotFound());

        // SRM-REQ-03: owner's taskId + other user's subtaskId -> 403 Forbidden
        JsonNode otherTask =
                createTask(other, "{\"title\": \"Other T\", \"subtasks\": [\"Other S\"]}");
        Long otherSubId = otherTask.get("subtasks").get(0).get("id").asLong();
        mockMvc.perform(
                        patch("/api/v1/tasks/" + taskId1 + "/subtasks/" + otherSubId)
                                .cookie(owner.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"title\": \"Cruzada ajena\"}"))
                .andExpect(status().isForbidden());
    }
}
