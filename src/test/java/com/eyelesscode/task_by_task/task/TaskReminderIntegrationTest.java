package com.eyelesscode.task_by_task.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.lenient;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.eyelesscode.task_by_task.shared.AbstractIntegrationTest;
import com.eyelesscode.task_by_task.shared.ratelimit.RateLimitService;
import com.eyelesscode.task_by_task.user.UserRepository;
import jakarta.servlet.http.Cookie;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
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

class TaskReminderIntegrationTest extends AbstractIntegrationTest {

    // 2027-01-10 14:40:00 America/Bogota (UTC-5)
    private static final Instant T0 = Instant.parse("2027-01-10T19:40:00Z");
    private static final ZoneId BOGOTA = ZoneId.of("America/Bogota");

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

    private AuthenticatedUser registerAndGetSession(String email, String username, String timezone)
            throws Exception {
        String payload =
                String.format(
                        """
                        {
                          "email": "%s",
                          "username": "%s",
                          "displayName": "Test User",
                          "password": "Password123",
                          "timezone": "%s"
                        }
                        """,
                        email, username, timezone);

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

    private int countReminderJob(Long taskId, String offset) {
        Integer count =
                jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM scheduled_tasks WHERE task_name ="
                                + " 'task-reminder-notification' AND task_instance = ?",
                        Integer.class,
                        "task-reminder-" + taskId + "-" + offset);
        return count != null ? count : 0;
    }

    private Instant getJobExecutionTime(String taskName, String taskInstance) {
        Timestamp ts =
                jdbcTemplate.queryForObject(
                        "SELECT execution_time FROM scheduled_tasks WHERE task_name = ? AND"
                                + " task_instance = ?",
                        Timestamp.class,
                        taskName,
                        taskInstance);
        assertThat(ts).isNotNull();
        return ts.toInstant();
    }

    @Test
    @DisplayName(
            "POST /groups/{id}/tasks deduplica >5 recordatorios, valida nulos y evalúa TSK-REQ-03"
                    + " antes de REM-REQ-04")
    void shouldCreateTaskWithDeduplicatedRemindersAndValidatePrecedence() throws Exception {
        AuthenticatedUser user =
                registerAndGetSession("rem-create@example.com", "remcreate", "America/Bogota");

        // 6 raw elements with duplicate -> deduplicated to 5 sorted
        JsonNode created =
                createTask(
                        user,
                        """
                        {
                          "title": "Viaje",
                          "dueDate": "2027-01-12",
                          "dueTime": "18:00:00",
                          "reminders": ["DAYS_1", "MINUTES_15", "MINUTES_15", "HOURS_6", "MINUTES_30", "HOURS_1"]
                        }
                        """);
        Long taskId = created.get("id").asLong();
        assertThat(created.get("reminders")).hasSize(5);
        assertThat(created.get("reminders").get(0).get("offset").asText()).isEqualTo("MINUTES_15");
        assertThat(created.get("reminders").get(4).get("offset").asText()).isEqualTo("DAYS_1");
        assertThat(countReminderJob(taskId, "MINUTES_15")).isEqualTo(1);
        assertThat(countReminderJob(taskId, "DAYS_1")).isEqualTo(1);

        // Null element inside reminders -> 400 Error de validación
        mockMvc.perform(
                        post("/api/v1/groups/" + user.personalGroupId() + "/tasks")
                                .cookie(user.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        """
                                        {
                                          "title": "Con nulo",
                                          "dueDate": "2027-01-12",
                                          "dueTime": "18:00:00",
                                          "reminders": [null]
                                        }
                                        """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.title").value("Error de validación"));

        // TSK-REQ-03 (dueTime without dueDate) must be evaluated BEFORE REM-REQ-04
        mockMvc.perform(
                        post("/api/v1/groups/" + user.personalGroupId() + "/tasks")
                                .cookie(user.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        """
                                        {
                                          "title": "Sin fecha con hora",
                                          "dueTime": "18:00:00",
                                          "reminders": ["MINUTES_15"]
                                        }
                                        """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.title").value("Solicitud inválida"))
                .andExpect(
                        jsonPath("$.detail")
                                .value(
                                        "La hora de vencimiento requiere especificar una fecha de"
                                                + " vencimiento."));

        // EC-06: Reminders on task without dueDate or date-only -> REM-REQ-04
        mockMvc.perform(
                        post("/api/v1/groups/" + user.personalGroupId() + "/tasks")
                                .cookie(user.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        """
                                        {
                                          "title": "Solo fecha",
                                          "dueDate": "2027-01-12",
                                          "reminders": ["HOURS_1"]
                                        }
                                        """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.title").value("Solicitud inválida"))
                .andExpect(
                        jsonPath("$.detail")
                                .value(TaskReminderService.REQUIRES_DUE_DATE_AND_TIME_MESSAGE));
    }

    @Test
    @DisplayName("GET/POST/PUT/DELETE recordatorios, idempotencia, EC-06, EC-08 y EC-09")
    void shouldManageRemindersWithIdempotencyAndPastPreservation() throws Exception {
        AuthenticatedUser user =
                registerAndGetSession("rem-crud@example.com", "remcrud", "America/Bogota");

        // EC-06: date-only task rejects POST and non-empty PUT, allows GET [] and PUT []
        JsonNode dateOnly =
                createTask(user, "{\"title\": \"Solo fecha\", \"dueDate\": \"2027-01-12\"}");
        Long dateOnlyId = dateOnly.get("id").asLong();
        mockMvc.perform(
                        get("/api/v1/tasks/" + dateOnlyId + "/reminders")
                                .cookie(user.sessionCookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isEmpty());
        mockMvc.perform(
                        post("/api/v1/tasks/" + dateOnlyId + "/reminders")
                                .cookie(user.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"offset\": \"MINUTES_15\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(
                        jsonPath("$.detail")
                                .value(TaskReminderService.REQUIRES_DUE_DATE_AND_TIME_MESSAGE));
        mockMvc.perform(
                        put("/api/v1/tasks/" + dateOnlyId + "/reminders")
                                .cookie(user.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"offsets\": []}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isEmpty());

        // Task due today at 15:00 Bogota; T0 is 14:40 Bogota
        JsonNode task =
                createTask(
                        user,
                        """
                        {
                          "title": "Reunión",
                          "dueDate": "2027-01-10",
                          "dueTime": "15:00:00"
                        }
                        """);
        Long taskId = task.get("id").asLong();

        // POST MINUTES_15 (14:45 > 14:40) -> 201 Created
        mockMvc.perform(
                        post("/api/v1/tasks/" + taskId + "/reminders")
                                .cookie(user.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"offset\": \"MINUTES_15\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.offset").value("MINUTES_15"))
                .andExpect(jsonPath("$.triggerAt").value("2027-01-10T19:45:00Z"));
        assertThat(countReminderJob(taskId, "MINUTES_15")).isEqualTo(1);

        // Idempotent repeat -> 200 OK
        mockMvc.perform(
                        post("/api/v1/tasks/" + taskId + "/reminders")
                                .cookie(user.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"offset\": \"MINUTES_15\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.offset").value("MINUTES_15"));

        // EC-08: POST MINUTES_30 (14:30 <= 14:40) -> 400 Solicitud inválida
        mockMvc.perform(
                        post("/api/v1/tasks/" + taskId + "/reminders")
                                .cookie(user.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"offset\": \"MINUTES_30\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.title").value("Solicitud inválida"))
                .andExpect(jsonPath("$.detail").value(TaskReminderService.PAST_TRIGGER_MESSAGE));

        // EC-09: Advance clock past 14:45 (14:46 Bogota = 19:46Z); PUT preserving MINUTES_15 stays
        // 200 OK
        setClock(Instant.parse("2027-01-10T19:46:00Z"));
        mockMvc.perform(
                        put("/api/v1/tasks/" + taskId + "/reminders")
                                .cookie(user.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"offsets\": [\"MINUTES_15\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].offset").value("MINUTES_15"));

        // DELETE existing -> 204; repeat -> 404
        mockMvc.perform(
                        delete("/api/v1/tasks/" + taskId + "/reminders/MINUTES_15")
                                .cookie(user.sessionCookie())
                                .with(csrf()))
                .andExpect(status().isNoContent());
        assertThat(countReminderJob(taskId, "MINUTES_15")).isZero();
        mockMvc.perform(
                        delete("/api/v1/tasks/" + taskId + "/reminders/MINUTES_15")
                                .cookie(user.sessionCookie())
                                .with(csrf()))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName(
            "EC-07/EC-08/EC-10/EC-11: PATCH fecha/hora, DST DAYS_1 y copia/movimiento de"
                    + " recordatorios")
    void shouldReschedulePurgeCopyMoveAndHandleDstReminders() throws Exception {
        AuthenticatedUser user =
                registerAndGetSession("rem-sync@example.com", "remsync", "America/New_York");
        Long secondGroupId = createGroup(user.sessionCookie(), "Trabajo");

        // T0 in New York is 2027-01-10 14:40 EST; task due 2027-01-12 10:00
        JsonNode created =
                createTask(
                        user,
                        """
                        {
                          "title": "Con recordatorios",
                          "dueDate": "2027-01-12",
                          "dueTime": "10:00:00",
                          "reminders": ["DAYS_1", "MINUTES_15"]
                        }
                        """);
        Long taskId = created.get("id").asLong();
        assertThat(countReminderJob(taskId, "DAYS_1")).isEqualTo(1);
        assertThat(countReminderJob(taskId, "MINUTES_15")).isEqualTo(1);

        // EC-08: Pull due date forward to today 15:20 EST (40 min from now) -> DAYS_1 canceled,
        // MINUTES_15 rescheduled
        mockMvc.perform(
                        patch("/api/v1/tasks/" + taskId)
                                .cookie(user.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        "{\"dueDate\": \"2027-01-10\", \"dueTime\": \"15:20:00\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reminders.length()").value(2));
        assertThat(countReminderJob(taskId, "DAYS_1")).isZero();
        assertThat(countReminderJob(taskId, "MINUTES_15")).isEqualTo(1);

        // EC-11: Copy pending task with [DAYS_1 (past), MINUTES_15 (future)]
        MvcResult copyResult =
                mockMvc.perform(
                                post("/api/v1/tasks/" + taskId + "/copy")
                                        .cookie(user.sessionCookie())
                                        .with(csrf())
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content("{\"targetGroupId\": " + secondGroupId + "}"))
                        .andExpect(status().isCreated())
                        .andExpect(jsonPath("$.reminders.length()").value(2))
                        .andReturn();
        Long copyId =
                objectMapper
                        .readTree(copyResult.getResponse().getContentAsString())
                        .get("id")
                        .asLong();
        assertThat(countReminderJob(copyId, "DAYS_1")).isZero();
        assertThat(countReminderJob(copyId, "MINUTES_15")).isEqualTo(1);

        // Move preserves reminders and pending job
        mockMvc.perform(
                        post("/api/v1/tasks/" + copyId + "/move")
                                .cookie(user.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"targetGroupId\": " + user.personalGroupId() + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reminders.length()").value(2));
        assertThat(countReminderJob(copyId, "MINUTES_15")).isEqualTo(1);

        // EC-07: Removing dueTime deletes all reminders and cancels jobs
        mockMvc.perform(
                        patch("/api/v1/tasks/" + taskId)
                                .cookie(user.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"dueTime\": null}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reminders").isEmpty());
        assertThat(countReminderJob(taskId, "DAYS_1")).isZero();
        assertThat(countReminderJob(taskId, "MINUTES_15")).isZero();
        Integer dbReminders =
                jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM task_reminders WHERE task_id = ?",
                        Integer.class,
                        taskId);
        assertThat(dbReminders).isZero();

        // EC-10: DST spring forward on 2027-03-14 in America/New_York
        JsonNode dstTask =
                createTask(
                        user,
                        """
                        {
                          "title": "DST",
                          "dueDate": "2027-03-14",
                          "dueTime": "10:00:00",
                          "reminders": ["DAYS_1"]
                        }
                        """);
        Long dstTaskId = dstTask.get("id").asLong();
        Instant expectedDstTrigger =
                ZonedDateTime.of(
                                LocalDate.of(2027, 3, 13),
                                LocalTime.of(10, 0),
                                ZoneId.of("America/New_York"))
                        .toInstant();
        assertThat(Instant.parse(dstTask.get("reminders").get(0).get("triggerAt").asText()))
                .isEqualTo(expectedDstTrigger);
        assertThat(
                        getJobExecutionTime(
                                "task-reminder-notification",
                                "task-reminder-" + dstTaskId + "-DAYS_1"))
                .isEqualTo(expectedDstTrigger);
    }

    @Test
    @DisplayName(
            "Seguridad y validación: 400 offset inválido, 401 sin sesión, 403 sin CSRF y"
                    + " precedencia 404 -> 403")
    void shouldEnforceSecurityAndInvalidOffsetValidation() throws Exception {
        AuthenticatedUser owner =
                registerAndGetSession("rem-owner@example.com", "remowner", "America/Bogota");
        AuthenticatedUser other =
                registerAndGetSession("rem-other@example.com", "remother", "America/Bogota");

        JsonNode task =
                createTask(
                        owner,
                        """
                        {
                          "title": "Propia",
                          "dueDate": "2027-01-12",
                          "dueTime": "18:00:00"
                        }
                        """);
        Long taskId = task.get("id").asLong();

        // 401 unauthenticated
        mockMvc.perform(get("/api/v1/tasks/" + taskId + "/reminders"))
                .andExpect(status().isUnauthorized());

        // 403 missing CSRF
        mockMvc.perform(
                        post("/api/v1/tasks/" + taskId + "/reminders")
                                .cookie(owner.sessionCookie())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"offset\": \"MINUTES_15\"}"))
                .andExpect(status().isForbidden());

        // 404 non-existent task
        mockMvc.perform(get("/api/v1/tasks/999999/reminders").cookie(other.sessionCookie()))
                .andExpect(status().isNotFound());

        // 403 task owned by someone else
        mockMvc.perform(get("/api/v1/tasks/" + taskId + "/reminders").cookie(other.sessionCookie()))
                .andExpect(status().isForbidden());
        mockMvc.perform(
                        post("/api/v1/tasks/" + taskId + "/reminders")
                                .cookie(other.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"offset\": \"MINUTES_15\"}"))
                .andExpect(status().isForbidden());

        // 400 invalid enum in path and body
        mockMvc.perform(
                        delete("/api/v1/tasks/" + taskId + "/reminders/INVALID_OFFSET")
                                .cookie(owner.sessionCookie())
                                .with(csrf()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.title").value("Solicitud inválida"));
        mockMvc.perform(
                        post("/api/v1/tasks/" + taskId + "/reminders")
                                .cookie(owner.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"offset\": \"INVALID_OFFSET\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.title").value("Solicitud inválida"));
    }

    @Test
    @DisplayName(
            "REM-REQ-10/02: PATCH quitando dueTime/dueDate en tarea completada depura"
                    + " task_reminders y no los resucita; POST/PUT en completada no programa hasta"
                    + " reabrir (REM-REQ-07/08/11)")
    void shouldPurgeRemindersOnCompletedTaskWhenClearingDueAndDeferSchedulingUntilUncompleted()
            throws Exception {
        AuthenticatedUser user =
                registerAndGetSession("rem-comp@example.com", "remcomp", "America/Bogota");

        JsonNode created =
                createTask(
                        user,
                        """
                        {
                          "title": "Completada con recordatorios",
                          "dueDate": "2027-01-12",
                          "dueTime": "18:00:00",
                          "reminders": ["MINUTES_15", "DAYS_1"]
                        }
                        """);
        Long taskId = created.get("id").asLong();

        // Complete task -> preserves DB rows, cancels jobs
        mockMvc.perform(
                        patch("/api/v1/tasks/" + taskId + "/completion")
                                .cookie(user.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"completed\": true}"))
                .andExpect(status().isOk());
        assertThat(countReminderJob(taskId, "MINUTES_15")).isZero();
        assertThat(countReminderJob(taskId, "DAYS_1")).isZero();
        assertThat(
                        jdbcTemplate.queryForObject(
                                "SELECT COUNT(*) FROM task_reminders WHERE task_id = ?",
                                Integer.class,
                                taskId))
                .isEqualTo(2);

        // POST/PUT while completed persist rows without scheduling jobs
        mockMvc.perform(
                        post("/api/v1/tasks/" + taskId + "/reminders")
                                .cookie(user.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"offset\": \"HOURS_1\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.offset").value("HOURS_1"));
        assertThat(countReminderJob(taskId, "HOURS_1")).isZero();

        mockMvc.perform(
                        put("/api/v1/tasks/" + taskId + "/reminders")
                                .cookie(user.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"offsets\": [\"MINUTES_30\", \"HOURS_6\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2));
        assertThat(countReminderJob(taskId, "MINUTES_30")).isZero();
        assertThat(countReminderJob(taskId, "HOURS_6")).isZero();

        // Reopen -> schedules both future reminders
        mockMvc.perform(
                        patch("/api/v1/tasks/" + taskId + "/completion")
                                .cookie(user.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"completed\": false}"))
                .andExpect(status().isOk());
        assertThat(countReminderJob(taskId, "MINUTES_30")).isEqualTo(1);
        assertThat(countReminderJob(taskId, "HOURS_6")).isEqualTo(1);

        // Complete again and clear dueTime -> MUST purge task_reminders in DB
        mockMvc.perform(
                        patch("/api/v1/tasks/" + taskId + "/completion")
                                .cookie(user.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"completed\": true}"))
                .andExpect(status().isOk());
        mockMvc.perform(
                        patch("/api/v1/tasks/" + taskId)
                                .cookie(user.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"dueTime\": null}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reminders").isEmpty());
        assertThat(
                        jdbcTemplate.queryForObject(
                                "SELECT COUNT(*) FROM task_reminders WHERE task_id = ?",
                                Integer.class,
                                taskId))
                .isZero();

        // Restore dueDate+dueTime and reopen -> old reminders must NOT resurrect
        mockMvc.perform(
                        patch("/api/v1/tasks/" + taskId)
                                .cookie(user.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        "{\"dueDate\": \"2027-01-12\", \"dueTime\": \"18:00:00\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reminders").isEmpty());
        mockMvc.perform(
                        patch("/api/v1/tasks/" + taskId + "/completion")
                                .cookie(user.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"completed\": false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reminders").isEmpty());
        assertThat(countReminderJob(taskId, "MINUTES_30")).isZero();
        assertThat(countReminderJob(taskId, "HOURS_6")).isZero();
    }
}
