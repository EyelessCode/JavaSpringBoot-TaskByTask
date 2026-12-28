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
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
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

class SharedGroupPermissionsIntegrationTest extends AbstractIntegrationTest {

    private static final Instant T0 = Instant.parse("2027-01-10T12:00:00Z");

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

    private AuthenticatedUser register(String email, String username, String displayName)
            throws Exception {
        String payload =
                String.format(
                        """
                        {
                          "email": "%s",
                          "username": "%s",
                          "displayName": "%s",
                          "password": "Password123",
                          "timezone": "UTC"
                        }
                        """,
                        email, username, displayName);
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

    private List<Notification> getNotifications(Long userId) {
        return notificationRepository.findFirstPage(userId, false, PageRequest.of(0, 50));
    }

    @Test
    @DisplayName(
            "RF-09 / EC-06 / EC-12: matriz cerrada de permisos para VISITOR, MANAGER y CREATOR"
                    + " más guarda 409 en move/copy")
    void shouldEnforceClosedRoleMatrixAndSharedMoveCopyGuards() throws Exception {
        AuthenticatedUser creator = register("p-c@example.com", "pcreator", "Creador");
        AuthenticatedUser manager = register("p-m@example.com", "pmanager", "Gestor");
        AuthenticatedUser visitor = register("p-v@example.com", "pvisitor", "Visitante");
        AuthenticatedUser outsider = register("p-o@example.com", "poutsider", "Externo");

        Long sharedGroupId = createGroup(creator.sessionCookie(), "Compartido");
        addMember(sharedGroupId, manager.userId(), "MANAGER");
        addMember(sharedGroupId, visitor.userId(), "VISITOR");

        // MANAGER can create a task with subtasks and tags
        MvcResult createdRes =
                mockMvc.perform(
                                post("/api/v1/groups/" + sharedGroupId + "/tasks")
                                        .cookie(manager.sessionCookie())
                                        .with(csrf())
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(
                                                """
                                                {
                                                  "title": "Tarea compartida",
                                                  "subtasks": ["S1", "S2"],
                                                  "tags": ["qa"]
                                                }
                                                """))
                        .andExpect(status().isCreated())
                        .andReturn();
        JsonNode createdTask = objectMapper.readTree(createdRes.getResponse().getContentAsString());
        Long taskId = createdTask.get("id").asLong();
        Long s1Id = createdTask.get("subtasks").get(0).get("id").asLong();
        Long tagId = createdTask.get("tags").get(0).get("id").asLong();

        // Assign task directly to VISITOR for EC-06 verification
        jdbcTemplate.update(
                "UPDATE tasks SET assigned_user_id = ? WHERE id = ?", visitor.userId(), taskId);

        // Unassigned task in same group
        Long unassignedTaskId =
                jdbcTemplate.queryForObject(
                        "INSERT INTO tasks (group_id, title, completed) VALUES (?, 'Sin asignar',"
                                + " false) RETURNING id",
                        Long.class,
                        sharedGroupId);

        // VISITOR can list tasks across membership (SHG-REQ-04) and read details/subtasks/tags
        mockMvc.perform(get("/api/v1/tasks").cookie(visitor.sessionCookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(2));
        mockMvc.perform(
                        get("/api/v1/groups/" + sharedGroupId + "/tags")
                                .cookie(visitor.sessionCookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1));

        // Outsider gets 403
        mockMvc.perform(get("/api/v1/tasks/" + taskId).cookie(outsider.sessionCookie()))
                .andExpect(status().isForbidden());

        // VISITOR cannot create/edit/delete tasks, subtasks structure, reminders, or tags
        mockMvc.perform(
                        post("/api/v1/groups/" + sharedGroupId + "/tasks")
                                .cookie(visitor.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"title\": \"No\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(
                        patch("/api/v1/tasks/" + taskId)
                                .cookie(visitor.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"title\": \"Editada\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(
                        delete("/api/v1/tasks/" + taskId)
                                .cookie(visitor.sessionCookie())
                                .with(csrf()))
                .andExpect(status().isForbidden());
        mockMvc.perform(
                        post("/api/v1/tasks/" + taskId + "/subtasks")
                                .cookie(visitor.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"title\": \"S3\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(
                        patch("/api/v1/tasks/" + taskId + "/subtasks/" + s1Id)
                                .cookie(visitor.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"title\": \"Edit\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(
                        delete("/api/v1/groups/" + sharedGroupId + "/tags/" + tagId)
                                .cookie(visitor.sessionCookie())
                                .with(csrf()))
                .andExpect(status().isForbidden());

        // VISITOR cannot complete unassigned task -> 403
        mockMvc.perform(
                        patch("/api/v1/tasks/" + unassignedTaskId + "/completion")
                                .cookie(visitor.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"completed\": true}"))
                .andExpect(status().isForbidden());

        // EC-06: VISITOR CAN toggle subtask & parent completion on their own assigned task (no
        // self-notification!)
        mockMvc.perform(
                        patch("/api/v1/tasks/" + taskId + "/subtasks/" + s1Id + "/completion")
                                .cookie(visitor.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"completed\": true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.completed").value(true));
        mockMvc.perform(
                        patch("/api/v1/tasks/" + taskId + "/completion")
                                .cookie(visitor.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"completed\": true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.completed").value(true));
        assertThat(getNotifications(visitor.userId())).isEmpty();

        // EC-12: move/copy -> 403 for VISITOR, 409 for CREATOR/MANAGER when source or target shared
        mockMvc.perform(
                        post("/api/v1/tasks/" + taskId + "/move")
                                .cookie(visitor.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"targetGroupId\": " + visitor.personalGroupId() + "}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(
                        post("/api/v1/tasks/" + taskId + "/move")
                                .cookie(creator.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"targetGroupId\": " + creator.personalGroupId() + "}"))
                .andExpect(status().isConflict())
                .andExpect(
                        jsonPath("$.detail")
                                .value(TaskService.SHARED_GROUP_MOVE_COPY_FORBIDDEN_MESSAGE));
        mockMvc.perform(
                        post("/api/v1/tasks/" + taskId + "/copy")
                                .cookie(creator.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"targetGroupId\": " + creator.personalGroupId() + "}"))
                .andExpect(status().isConflict())
                .andExpect(
                        jsonPath("$.detail")
                                .value(TaskService.SHARED_GROUP_MOVE_COPY_FORBIDDEN_MESSAGE));

        // Issue #2 regression (SHG-REQ-04 / TSK-REQ-17): mixed [unauthorized, nonExistent] -> 404
        mockMvc.perform(
                        get("/api/v1/tasks")
                                .cookie(outsider.sessionCookie())
                                .param("groupIds", sharedGroupId + ",999999"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value("Grupo no encontrado"));
    }

    @Test
    @DisplayName(
            "COL-REQ-02 / EC-11: eventos TASK_UPDATED (sin no-op), TASK_COMPLETION_CHANGED, borrado"
                    + " de tag de grupo y TASK_DELETED")
    void shouldEmitCollaborativeTaskNotificationsWithoutNoOpNoise() throws Exception {
        AuthenticatedUser creator = register("n-c@example.com", "ncreator", "Ana");
        AuthenticatedUser assignee = register("n-a@example.com", "nassignee", "Luis");

        Long groupId = createGroup(creator.sessionCookie(), "Ops");
        addMember(groupId, assignee.userId(), "VISITOR");

        MvcResult createdRes =
                mockMvc.perform(
                                post("/api/v1/groups/" + groupId + "/tasks")
                                        .cookie(creator.sessionCookie())
                                        .with(csrf())
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(
                                                """
                                                {
                                                  "title": "Revisar logs",
                                                  "subtasks": ["S1", "S2"],
                                                  "tags": ["infra"]
                                                }
                                                """))
                        .andExpect(status().isCreated())
                        .andReturn();
        JsonNode task = objectMapper.readTree(createdRes.getResponse().getContentAsString());
        Long taskId = task.get("id").asLong();
        Long s1Id = task.get("subtasks").get(0).get("id").asLong();
        Long tagId = task.get("tags").get(0).get("id").asLong();
        jdbcTemplate.update(
                "UPDATE tasks SET assigned_user_id = ? WHERE id = ?", assignee.userId(), taskId);

        // EC-11: Non-empty PATCH with identical title emits NO notification
        mockMvc.perform(
                        patch("/api/v1/tasks/" + taskId)
                                .cookie(creator.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"title\": \"Revisar logs\"}"))
                .andExpect(status().isOk());
        assertThat(getNotifications(assignee.userId())).isEmpty();

        // Real PATCH change -> TASK_UPDATED
        mockMvc.perform(
                        patch("/api/v1/tasks/" + taskId)
                                .cookie(creator.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"title\": \"Revisar logs prod\"}"))
                .andExpect(status().isOk());

        // Subtask toggle without flipping parent -> TASK_UPDATED
        mockMvc.perform(
                        patch("/api/v1/tasks/" + taskId + "/subtasks/" + s1Id + "/completion")
                                .cookie(creator.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"completed\": true}"))
                .andExpect(status().isOk());

        // Group tag deletion -> TASK_UPDATED
        mockMvc.perform(
                        delete("/api/v1/groups/" + groupId + "/tags/" + tagId)
                                .cookie(creator.sessionCookie())
                                .with(csrf()))
                .andExpect(status().isNoContent());

        // Completion change -> TASK_COMPLETION_CHANGED
        mockMvc.perform(
                        patch("/api/v1/tasks/" + taskId + "/completion")
                                .cookie(creator.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"completed\": true}"))
                .andExpect(status().isOk());

        // Delete task -> TASK_DELETED
        mockMvc.perform(
                        delete("/api/v1/tasks/" + taskId)
                                .cookie(creator.sessionCookie())
                                .with(csrf()))
                .andExpect(status().isNoContent());

        assertThat(getNotifications(assignee.userId()))
                .extracting(Notification::getEventType)
                .containsExactlyInAnyOrder(
                        NotificationEventType.TASK_UPDATED,
                        NotificationEventType.TASK_UPDATED,
                        NotificationEventType.TASK_UPDATED,
                        NotificationEventType.TASK_COMPLETION_CHANGED,
                        NotificationEventType.TASK_DELETED);
    }
}
