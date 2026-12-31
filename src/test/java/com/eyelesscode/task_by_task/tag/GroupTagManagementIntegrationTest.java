package com.eyelesscode.task_by_task.tag;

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
import com.eyelesscode.task_by_task.notification.NotificationRepository;
import com.eyelesscode.task_by_task.shared.AbstractIntegrationTest;
import com.eyelesscode.task_by_task.shared.ratelimit.RateLimitService;
import com.eyelesscode.task_by_task.user.User;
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

class GroupTagManagementIntegrationTest extends AbstractIntegrationTest {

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

    private AuthenticatedUser register(String email, String username) throws Exception {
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
                        email, username, username);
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

    @Test
    @DisplayName(
            "GTM-REQ-01..04 / EC-11 / EC-12: taskCount total (pendientes+completadas), renombrado"
                    + " casing/idempotente sin TASK_UPDATED, permisos y borrado")
    void shouldExposeTaskCountRenameWithoutNotificationsAndEnforcePermissions() throws Exception {
        AuthenticatedUser creator = register("tm-c@example.com", "tmcreator");
        AuthenticatedUser manager = register("tm-m@example.com", "tmmanager");
        AuthenticatedUser visitor = register("tm-v@example.com", "tmvisitor");

        Long groupId = createGroup(creator.sessionCookie(), "Producto");
        addMember(groupId, manager.userId(), "MANAGER");
        addMember(groupId, visitor.userId(), "VISITOR");

        // Create unused tag -> taskCount = 0
        MvcResult unusedRes =
                mockMvc.perform(
                                post("/api/v1/groups/" + groupId + "/tags")
                                        .cookie(creator.sessionCookie())
                                        .with(csrf())
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content("{\"name\": \"libre\"}"))
                        .andExpect(status().isCreated())
                        .andExpect(jsonPath("$.taskCount").value(0))
                        .andReturn();
        Long unusedTagId =
                objectMapper
                        .readTree(unusedRes.getResponse().getContentAsString())
                        .get("id")
                        .asLong();

        // Create two tasks (1 pending assigned to visitor, 1 completed) sharing "urgente"
        MvcResult task1Res =
                mockMvc.perform(
                                post("/api/v1/groups/" + groupId + "/tasks")
                                        .cookie(creator.sessionCookie())
                                        .with(csrf())
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(
                                                "{\"title\": \"T1\", \"tags\": [\"urgente\"],"
                                                        + " \"assignedUserId\": "
                                                        + visitor.userId()
                                                        + "}"))
                        .andExpect(status().isCreated())
                        .andReturn();
        Long task1Id =
                objectMapper
                        .readTree(task1Res.getResponse().getContentAsString())
                        .get("id")
                        .asLong();
        Long urgentTagId =
                objectMapper
                        .readTree(task1Res.getResponse().getContentAsString())
                        .get("tags")
                        .get(0)
                        .get("id")
                        .asLong();

        MvcResult task2Res =
                mockMvc.perform(
                                post("/api/v1/groups/" + groupId + "/tasks")
                                        .cookie(creator.sessionCookie())
                                        .with(csrf())
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content("{\"title\": \"T2\", \"tags\": [\"urgente\"]}"))
                        .andExpect(status().isCreated())
                        .andReturn();
        Long task2Id =
                objectMapper
                        .readTree(task2Res.getResponse().getContentAsString())
                        .get("id")
                        .asLong();
        mockMvc.perform(
                        patch("/api/v1/tasks/" + task2Id + "/completion")
                                .cookie(creator.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"completed\": true}"))
                .andExpect(status().isOk());

        // Clear initial TASK_ASSIGNED notification for visitor
        jdbcTemplate.execute("DELETE FROM notifications");

        // VISITOR can list tags with full taskCount (pending + completed = 2) and unused (= 0)
        mockMvc.perform(get("/api/v1/groups/" + groupId + "/tags").cookie(visitor.sessionCookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(2))
                .andExpect(jsonPath("$.content[0].name").value("libre"))
                .andExpect(jsonPath("$.content[0].taskCount").value(0))
                .andExpect(jsonPath("$.content[1].name").value("urgente"))
                .andExpect(jsonPath("$.content[1].taskCount").value(2));

        // VISITOR cannot rename -> 403
        mockMvc.perform(
                        patch("/api/v1/groups/" + groupId + "/tags/" + urgentTagId)
                                .cookie(visitor.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"name\": \"No\"}"))
                .andExpect(status().isForbidden());

        // Casing-only update by MANAGER -> 200 OK, NO TASK_UPDATED emitted
        mockMvc.perform(
                        patch("/api/v1/groups/" + groupId + "/tags/" + urgentTagId)
                                .cookie(manager.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"name\": \"  Urgente  \", \"taskCount\": 999}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Urgente"))
                .andExpect(jsonPath("$.taskCount").value(2));

        // Idempotent exact repeat -> 200 OK
        mockMvc.perform(
                        patch("/api/v1/groups/" + groupId + "/tags/" + urgentTagId)
                                .cookie(manager.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"name\": \"Urgente\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Urgente"));

        // Task response reflects updated tag name without taskCount field
        mockMvc.perform(get("/api/v1/tasks/" + task1Id).cookie(visitor.sessionCookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tags[0].name").value("Urgente"))
                .andExpect(jsonPath("$.tags[0].taskCount").doesNotExist());

        // Zero TASK_UPDATED notifications created for visitor
        assertThat(
                        notificationRepository.findFirstPage(
                                visitor.userId(), false, PageRequest.of(0, 10)))
                .isEmpty();

        // Collision with different tag (case-insensitive) -> 409 Conflict
        mockMvc.perform(
                        patch("/api/v1/groups/" + groupId + "/tags/" + unusedTagId)
                                .cookie(creator.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"name\": \"URGENTE\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(TagService.DUPLICATE_TAG_NAME_MESSAGE));

        // Validation errors -> 400 Error de validación
        mockMvc.perform(
                        patch("/api/v1/groups/" + groupId + "/tags/" + unusedTagId)
                                .cookie(creator.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"name\": \"con,coma\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.title").value("Error de validación"));

        // Unauthenticated -> 401; missing CSRF -> 403
        mockMvc.perform(get("/api/v1/groups/" + groupId + "/tags"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(
                        patch("/api/v1/groups/" + groupId + "/tags/" + unusedTagId)
                                .cookie(creator.sessionCookie())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"name\": \"SinCsrf\"}"))
                .andExpect(status().isForbidden());

        // Unused tag deletion -> 204
        mockMvc.perform(
                        delete("/api/v1/groups/" + groupId + "/tags/" + unusedTagId)
                                .cookie(manager.sessionCookie())
                                .with(csrf()))
                .andExpect(status().isNoContent());
    }

    @Test
    @DisplayName(
            "EC-10: renombrado concurrente de dos etiquetas al mismo nombre normalizado devuelve"
                    + " exactamente un 200 y un 409")
    void shouldHandleConcurrentTagRenameCollisionsWith409() throws Exception {
        AuthenticatedUser owner = register("tc-o@example.com", "tcowner");
        Long groupId = owner.personalGroupId();

        Long tagAId =
                objectMapper
                        .readTree(
                                mockMvc.perform(
                                                post("/api/v1/groups/" + groupId + "/tags")
                                                        .cookie(owner.sessionCookie())
                                                        .with(csrf())
                                                        .contentType(MediaType.APPLICATION_JSON)
                                                        .content("{\"name\": \"alfa\"}"))
                                        .andExpect(status().isCreated())
                                        .andReturn()
                                        .getResponse()
                                        .getContentAsString())
                        .get("id")
                        .asLong();
        Long tagBId =
                objectMapper
                        .readTree(
                                mockMvc.perform(
                                                post("/api/v1/groups/" + groupId + "/tags")
                                                        .cookie(owner.sessionCookie())
                                                        .with(csrf())
                                                        .contentType(MediaType.APPLICATION_JSON)
                                                        .content("{\"name\": \"beta\"}"))
                                        .andExpect(status().isCreated())
                                        .andReturn()
                                        .getResponse()
                                        .getContentAsString())
                        .get("id")
                        .asLong();

        CountDownLatch gate = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        List<Integer> statuses = Collections.synchronizedList(new ArrayList<>());
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (Long tagId : List.of(tagAId, tagBId)) {
                futures.add(
                        executor.submit(
                                () -> {
                                    gate.await();
                                    int statusCode =
                                            mockMvc.perform(
                                                            patch(
                                                                            "/api/v1/groups/"
                                                                                    + groupId
                                                                                    + "/tags/"
                                                                                    + tagId)
                                                                    .cookie(owner.sessionCookie())
                                                                    .with(csrf())
                                                                    .contentType(
                                                                            MediaType
                                                                                    .APPLICATION_JSON)
                                                                    .content(
                                                                            "{\"name\":"
                                                                                + " \"Comun\"}"))
                                                    .andReturn()
                                                    .getResponse()
                                                    .getStatus();
                                    statuses.add(statusCode);
                                    return null;
                                }));
            }
            gate.countDown();
            for (Future<?> f : futures) {
                f.get(15, TimeUnit.SECONDS);
            }
        } finally {
            executor.shutdownNow();
        }

        assertThat(statuses).containsExactlyInAnyOrder(200, 409);
    }
}
