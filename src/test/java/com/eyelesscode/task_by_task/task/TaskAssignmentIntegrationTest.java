package com.eyelesscode.task_by_task.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.lenient;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.eyelesscode.task_by_task.group.Group;
import com.eyelesscode.task_by_task.group.GroupMembership;
import com.eyelesscode.task_by_task.group.GroupMembershipRepository;
import com.eyelesscode.task_by_task.group.GroupRepository;
import com.eyelesscode.task_by_task.notification.Notification;
import com.eyelesscode.task_by_task.notification.NotificationEventType;
import com.eyelesscode.task_by_task.notification.NotificationRepository;
import com.eyelesscode.task_by_task.shared.AbstractIntegrationTest;
import com.eyelesscode.task_by_task.shared.ratelimit.RateLimitService;
import com.eyelesscode.task_by_task.user.User;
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
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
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

class TaskAssignmentIntegrationTest extends AbstractIntegrationTest {

    // 2027-01-10 10:00:00Z
    private static final Instant T0 = Instant.parse("2027-01-10T10:00:00Z");

    @Autowired private WebApplicationContext context;
    @Autowired private SessionRepositoryFilter<? extends Session> sessionRepositoryFilter;
    @Autowired private UserRepository userRepository;
    @Autowired private GroupRepository groupRepository;
    @Autowired private GroupMembershipRepository groupMembershipRepository;
    @Autowired private NotificationRepository notificationRepository;
    @Autowired private RateLimitService rateLimitService;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private ObjectMapper objectMapper;

    @MockitoBean private Clock clock;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        lenient().when(clock.instant()).thenReturn(T0);
        lenient().when(clock.getZone()).thenReturn(ZoneOffset.UTC);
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

    private record AuthenticatedUser(Long userId, Long personalGroupId, Cookie sessionCookie) {}

    private AuthenticatedUser register(
            String email, String username, String displayName, String timezone) throws Exception {
        String payload =
                String.format(
                        """
                        {
                          "email": "%s",
                          "username": "%s",
                          "displayName": "%s",
                          "password": "Password123",
                          "timezone": "%s"
                        }
                        """,
                        email, username, displayName, timezone);
        MvcResult result =
                mockMvc.perform(
                                post("/api/v1/auth/register")
                                        .with(csrf())
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(payload))
                        .andExpect(status().isCreated())
                        .andReturn();
        rateLimitService.clear();
        JsonNode root = objectMapper.readTree(result.getResponse().getContentAsString());
        Long userId = root.get("user").get("id").asLong();
        Cookie cookie = result.getResponse().getCookie("SESSION");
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

    private void addMember(Long groupId, Long userId, String role) {
        Group group = groupRepository.findById(groupId).orElseThrow();
        User user = userRepository.findById(userId).orElseThrow();
        groupMembershipRepository.saveAndFlush(new GroupMembership(group, user, role, T0));
    }

    private Instant getJobExecutionTime(String taskName, String taskInstance) {
        List<Timestamp> rows =
                jdbcTemplate.query(
                        "SELECT execution_time FROM scheduled_tasks WHERE task_name = ? AND"
                                + " task_instance = ?",
                        (rs, i) -> rs.getTimestamp("execution_time"),
                        taskName,
                        taskInstance);
        return rows.isEmpty() ? null : rows.getFirst().toInstant();
    }

    private List<Notification> getNotifications(Long userId) {
        return notificationRepository.findFirstPage(userId, false, PageRequest.of(0, 50));
    }

    @Test
    @DisplayName(
            "EC-07 / EC-08: asignación, reasignación por ZoneId del asignado, desasignación,"
                    + " validaciones {} / 409 / 400 y notificaciones")
    void shouldAssignReassignUnassignAndSyncJobsByAssigneeTimezone() throws Exception {
        AuthenticatedUser creator = register("as-c@example.com", "ascreator", "Ana", "UTC");
        AuthenticatedUser bogotaMember =
                register("as-b@example.com", "asbogota", "Beto", "America/Bogota"); // UTC-5
        AuthenticatedUser madridMember =
                register("as-m@example.com", "asmadrid", "Carlos", "Europe/Madrid"); // UTC+1
        AuthenticatedUser outsider = register("as-o@example.com", "asoutsider", "Externo", "UTC");

        Long sharedGroupId = createGroup(creator.sessionCookie(), "Global");
        addMember(sharedGroupId, bogotaMember.userId(), "VISITOR");
        addMember(sharedGroupId, madridMember.userId(), "MANAGER");

        // Individual group rejects assignment on create and PATCH -> 409
        mockMvc.perform(
                        post("/api/v1/groups/" + creator.personalGroupId() + "/tasks")
                                .cookie(creator.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        "{\"title\": \"No\", \"assignedUserId\": "
                                                + creator.userId()
                                                + "}"))
                .andExpect(status().isConflict())
                .andExpect(
                        jsonPath("$.detail")
                                .value(
                                        TaskAssigneeService
                                                .INDIVIDUAL_GROUP_ASSIGN_FORBIDDEN_MESSAGE));

        // Create task in shared group with assignedUserId = bogotaMember
        MvcResult createRes =
                mockMvc.perform(
                                post("/api/v1/groups/" + sharedGroupId + "/tasks")
                                        .cookie(creator.sessionCookie())
                                        .with(csrf())
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(
                                                String.format(
                                                        """
                                                        {
                                                          "title": "Demo cliente",
                                                          "dueDate": "2027-01-12",
                                                          "dueTime": "10:00:00",
                                                          "reminders": ["HOURS_1"],
                                                          "assignedUserId": %d
                                                        }
                                                        """,
                                                        bogotaMember.userId())))
                        .andExpect(status().isCreated())
                        .andExpect(jsonPath("$.assignedUserId").value(bogotaMember.userId()))
                        .andReturn();
        Long taskId =
                objectMapper
                        .readTree(createRes.getResponse().getContentAsString())
                        .get("id")
                        .asLong();

        // Jobs scheduled against America/Bogota (10:00 Bogota = 15:00Z, reminder 14:00Z)
        Instant expectedBogotaDue =
                ZonedDateTime.of(
                                LocalDate.of(2027, 1, 12),
                                LocalTime.of(10, 0),
                                ZoneId.of("America/Bogota"))
                        .toInstant();
        assertThat(getJobExecutionTime("task-due-notification", "task-due-" + taskId))
                .isEqualTo(expectedBogotaDue);
        assertThat(
                        getJobExecutionTime(
                                "task-reminder-notification",
                                "task-reminder-" + taskId + "-HOURS_1"))
                .isEqualTo(expectedBogotaDue.minusSeconds(3600));
        assertThat(getNotifications(bogotaMember.userId()))
                .extracting(Notification::getEventType)
                .containsExactly(NotificationEventType.TASK_ASSIGNED);

        // Omitted {} -> 400 Error de validación
        mockMvc.perform(
                        patch("/api/v1/tasks/" + taskId + "/assignee")
                                .cookie(creator.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.title").value("Error de validación"))
                .andExpect(jsonPath("$.invalidParams[0].name").value("assignedUserId"));

        // Non-member assignee -> 400 Solicitud inválida
        mockMvc.perform(
                        patch("/api/v1/tasks/" + taskId + "/assignee")
                                .cookie(creator.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"assignedUserId\": " + outsider.userId() + "}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.title").value("Solicitud inválida"))
                .andExpect(
                        jsonPath("$.detail")
                                .value(TaskAssigneeService.ASSIGNEE_NOT_MEMBER_MESSAGE));

        // VISITOR cannot assign -> 403
        mockMvc.perform(
                        patch("/api/v1/tasks/" + taskId + "/assignee")
                                .cookie(bogotaMember.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"assignedUserId\": " + madridMember.userId() + "}"))
                .andExpect(status().isForbidden());

        // Reassign to madridMember -> reschedules against Europe/Madrid (10:00 Madrid = 09:00Z),
        // emits TASK_UNASSIGNED to bogotaMember and TASK_ASSIGNED to madridMember
        mockMvc.perform(
                        patch("/api/v1/tasks/" + taskId + "/assignee")
                                .cookie(creator.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"assignedUserId\": " + madridMember.userId() + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.assignedUserId").value(madridMember.userId()));

        Instant expectedMadridDue =
                ZonedDateTime.of(
                                LocalDate.of(2027, 1, 12),
                                LocalTime.of(10, 0),
                                ZoneId.of("Europe/Madrid"))
                        .toInstant();
        assertThat(getJobExecutionTime("task-due-notification", "task-due-" + taskId))
                .isEqualTo(expectedMadridDue);
        assertThat(
                        getJobExecutionTime(
                                "task-reminder-notification",
                                "task-reminder-" + taskId + "-HOURS_1"))
                .isEqualTo(expectedMadridDue.minusSeconds(3600));
        assertThat(getNotifications(bogotaMember.userId()))
                .extracting(Notification::getEventType)
                .containsExactlyInAnyOrder(
                        NotificationEventType.TASK_ASSIGNED, NotificationEventType.TASK_UNASSIGNED);
        assertThat(getNotifications(madridMember.userId()))
                .extracting(Notification::getEventType)
                .containsExactly(NotificationEventType.TASK_ASSIGNED);

        // Explicit null unassigns -> cancels all jobs, notifies TASK_UNASSIGNED
        mockMvc.perform(
                        patch("/api/v1/tasks/" + taskId + "/assignee")
                                .cookie(creator.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"assignedUserId\": null}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.assignedUserId").doesNotExist());
        assertThat(getJobExecutionTime("task-due-notification", "task-due-" + taskId)).isNull();
        assertThat(
                        getJobExecutionTime(
                                "task-reminder-notification",
                                "task-reminder-" + taskId + "-HOURS_1"))
                .isNull();
        assertThat(getNotifications(madridMember.userId()))
                .extracting(Notification::getEventType)
                .containsExactlyInAnyOrder(
                        NotificationEventType.TASK_ASSIGNED, NotificationEventType.TASK_UNASSIGNED);

        // Issue #1 regression: uncompleting a completed assigned shared-group task must NOT throw
        // LazyInitializationException and must reschedule jobs in the assignee's ZoneId
        mockMvc.perform(
                        patch("/api/v1/tasks/" + taskId + "/assignee")
                                .cookie(creator.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"assignedUserId\": " + madridMember.userId() + "}"))
                .andExpect(status().isOk());
        mockMvc.perform(
                        patch("/api/v1/tasks/" + taskId + "/completion")
                                .cookie(madridMember.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"completed\": true}"))
                .andExpect(status().isOk());
        assertThat(getJobExecutionTime("task-due-notification", "task-due-" + taskId)).isNull();
        mockMvc.perform(
                        patch("/api/v1/tasks/" + taskId + "/completion")
                                .cookie(madridMember.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"completed\": false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.completed").value(false));
        assertThat(getJobExecutionTime("task-due-notification", "task-due-" + taskId))
                .isEqualTo(expectedMadridDue);
        assertThat(
                        getJobExecutionTime(
                                "task-reminder-notification",
                                "task-reminder-" + taskId + "-HOURS_1"))
                .isEqualTo(expectedMadridDue.minusSeconds(3600));

        // Optional EC-08: unassigned shared-group task with reminders persists rows with 0 jobs,
        // then assigning schedules them in the assignee's ZoneId
        MvcResult unassignedRes =
                mockMvc.perform(
                                post("/api/v1/groups/" + sharedGroupId + "/tasks")
                                        .cookie(creator.sessionCookie())
                                        .with(csrf())
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(
                                                """
                                                {
                                                  "title": "Sin asignar con aviso",
                                                  "dueDate": "2027-01-12",
                                                  "dueTime": "10:00:00",
                                                  "reminders": ["MINUTES_30"]
                                                }
                                                """))
                        .andExpect(status().isCreated())
                        .andExpect(jsonPath("$.reminders.length()").value(1))
                        .andReturn();
        Long unassignedTaskId =
                objectMapper
                        .readTree(unassignedRes.getResponse().getContentAsString())
                        .get("id")
                        .asLong();
        assertThat(
                        jdbcTemplate.queryForObject(
                                "SELECT COUNT(*) FROM task_reminders WHERE task_id = ?",
                                Integer.class,
                                unassignedTaskId))
                .isEqualTo(1);
        assertThat(getJobExecutionTime("task-due-notification", "task-due-" + unassignedTaskId))
                .isNull();
        assertThat(
                        getJobExecutionTime(
                                "task-reminder-notification",
                                "task-reminder-" + unassignedTaskId + "-MINUTES_30"))
                .isNull();

        mockMvc.perform(
                        patch("/api/v1/tasks/" + unassignedTaskId + "/assignee")
                                .cookie(creator.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"assignedUserId\": " + bogotaMember.userId() + "}"))
                .andExpect(status().isOk());
        assertThat(getJobExecutionTime("task-due-notification", "task-due-" + unassignedTaskId))
                .isEqualTo(expectedBogotaDue);
        assertThat(
                        getJobExecutionTime(
                                "task-reminder-notification",
                                "task-reminder-" + unassignedTaskId + "-MINUTES_30"))
                .isEqualTo(expectedBogotaDue.minusSeconds(1800));
    }
}
