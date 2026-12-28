package com.eyelesscode.task_by_task.group;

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

class GroupMemberAndLifecycleIntegrationTest extends AbstractIntegrationTest {

    // 2027-01-10 10:00:00 UTC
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

    private void addMember(Long groupId, Long userId, String role, Instant joinedAt) {
        Group group = groupRepository.findById(groupId).orElseThrow();
        User user = userRepository.findById(userId).orElseThrow();
        groupMembershipRepository.saveAndFlush(new GroupMembership(group, user, role, joinedAt));
    }

    private int countJobs(String taskName, String taskInstance) {
        Integer count =
                jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM scheduled_tasks WHERE task_name = ? AND"
                                + " task_instance = ?",
                        Integer.class,
                        taskName,
                        taskInstance);
        return count != null ? count : 0;
    }

    private List<Notification> getNotifications(Long userId) {
        return notificationRepository.findFirstPage(userId, false, PageRequest.of(0, 50));
    }

    @Test
    @DisplayName(
            "ROL-REQ-02/03: GET /members (individual/compartido, sin email) y PATCH /role con"
                    + " contrato 400 unificado e idempotencia")
    void shouldListMembersAndUpdateRolesWithStrictValidation() throws Exception {
        AuthenticatedUser creator = register("c1@example.com", "creator1", "Creador");
        AuthenticatedUser visitor = register("v1@example.com", "visitor1", "Visitante");
        AuthenticatedUser outsider = register("o1@example.com", "outsider1", "Externo");

        // Individual/Personal group returns [creator] without email
        mockMvc.perform(
                        get("/api/v1/groups/" + creator.personalGroupId() + "/members")
                                .cookie(creator.sessionCookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].userId").value(creator.userId()))
                .andExpect(jsonPath("$[0].role").value("CREATOR"))
                .andExpect(jsonPath("$[0].email").doesNotExist());

        Long groupId = createGroup(creator.sessionCookie(), "Equipo");
        addMember(groupId, visitor.userId(), "VISITOR", T0.plusSeconds(10));

        // Shared group orders CREATOR first
        mockMvc.perform(
                        get("/api/v1/groups/" + groupId + "/members")
                                .cookie(visitor.sessionCookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].role").value("CREATOR"))
                .andExpect(jsonPath("$[1].role").value("VISITOR"));

        // Non-member -> 403; missing group -> 404; unauthenticated -> 401
        mockMvc.perform(
                        get("/api/v1/groups/" + groupId + "/members")
                                .cookie(outsider.sessionCookie()))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/groups/999999/members").cookie(creator.sessionCookie()))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/groups/" + groupId + "/members"))
                .andExpect(status().isUnauthorized());

        // Validation 400 contracts on PATCH /role
        mockMvc.perform(
                        patch(
                                        "/api/v1/groups/"
                                                + groupId
                                                + "/members/"
                                                + visitor.userId()
                                                + "/role")
                                .cookie(creator.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.title").value("Error de validación"))
                .andExpect(jsonPath("$.invalidParams[0].name").value("role"));
        mockMvc.perform(
                        patch(
                                        "/api/v1/groups/"
                                                + groupId
                                                + "/members/"
                                                + visitor.userId()
                                                + "/role")
                                .cookie(creator.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"role\": \"CREATOR\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.title").value("Error de validación"))
                .andExpect(
                        jsonPath("$.invalidParams[0].reason")
                                .value(GroupMemberService.INVALID_ROLE_VALUE_MESSAGE));
        mockMvc.perform(
                        patch(
                                        "/api/v1/groups/"
                                                + groupId
                                                + "/members/"
                                                + visitor.userId()
                                                + "/role")
                                .cookie(creator.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"role\": \"ADMIN\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.title").value("Solicitud inválida"))
                .andExpect(jsonPath("$.invalidParams").doesNotExist());

        // Creator cannot change own role -> 409
        mockMvc.perform(
                        patch(
                                        "/api/v1/groups/"
                                                + groupId
                                                + "/members/"
                                                + creator.userId()
                                                + "/role")
                                .cookie(creator.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"role\": \"MANAGER\"}"))
                .andExpect(status().isConflict());

        // Non-creator cannot change roles -> 403
        mockMvc.perform(
                        patch(
                                        "/api/v1/groups/"
                                                + groupId
                                                + "/members/"
                                                + visitor.userId()
                                                + "/role")
                                .cookie(visitor.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"role\": \"MANAGER\"}"))
                .andExpect(status().isForbidden());

        // Missing CSRF -> 403
        mockMvc.perform(
                        patch(
                                        "/api/v1/groups/"
                                                + groupId
                                                + "/members/"
                                                + visitor.userId()
                                                + "/role")
                                .cookie(creator.sessionCookie())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"role\": \"MANAGER\"}"))
                .andExpect(status().isForbidden());

        // Valid VISITOR -> MANAGER emits ROLE_CHANGED once; repeat is idempotent
        mockMvc.perform(
                        patch(
                                        "/api/v1/groups/"
                                                + groupId
                                                + "/members/"
                                                + visitor.userId()
                                                + "/role")
                                .cookie(creator.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"role\": \"MANAGER\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("MANAGER"));
        mockMvc.perform(
                        patch(
                                        "/api/v1/groups/"
                                                + groupId
                                                + "/members/"
                                                + visitor.userId()
                                                + "/role")
                                .cookie(creator.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"role\": \"MANAGER\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("MANAGER"));

        List<Notification> visitorNotifs = getNotifications(visitor.userId());
        assertThat(visitorNotifs)
                .hasSize(1)
                .first()
                .satisfies(
                        n -> {
                            assertThat(n.getEventType())
                                    .isEqualTo(NotificationEventType.ROLE_CHANGED);
                            assertThat(n.getContent()).contains("Gestor");
                        });
    }

    @Test
    @DisplayName(
            "EC-02 / ROL-REQ-04: expulsión desasigna, notifica y revierte 2->1 reprogramando"
                    + " alertas futuras del creador sin TASK_UNASSIGNED al creador")
    void shouldKickMemberRevertToIndividualAndRescheduleCreatorJobs() throws Exception {
        AuthenticatedUser creator = register("c2@example.com", "creator2", "Creador");
        AuthenticatedUser member = register("m2@example.com", "member2", "Miembro");

        Long groupId = createGroup(creator.sessionCookie(), "Proyecto");
        addMember(groupId, member.userId(), "MANAGER", T0.plusSeconds(10));

        // Task assigned to member (future due+time)
        Long memberTaskId =
                jdbcTemplate.queryForObject(
                        "INSERT INTO tasks (group_id, assigned_user_id, title, completed,"
                                + " due_date, due_time) VALUES (?, ?, 'Tarea Miembro', false,"
                                + " '2027-01-12', '15:00:00') RETURNING id",
                        Long.class,
                        groupId,
                        member.userId());
        // Task assigned to creator (future due+time + reminder)
        Long creatorTaskId =
                jdbcTemplate.queryForObject(
                        "INSERT INTO tasks (group_id, assigned_user_id, title, completed,"
                                + " due_date, due_time) VALUES (?, ?, 'Tarea Creador', false,"
                                + " '2027-01-12', '16:00:00') RETURNING id",
                        Long.class,
                        groupId,
                        creator.userId());
        jdbcTemplate.update(
                "INSERT INTO task_reminders (task_id, reminder_offset) VALUES (?, 'HOURS_1')",
                creatorTaskId);
        jdbcTemplate.update(
                "INSERT INTO scheduled_tasks (task_name, task_instance, execution_time, picked,"
                        + " version) VALUES ('task-due-notification', ?, ?, false, 1)",
                "task-due-" + memberTaskId,
                Timestamp.from(Instant.parse("2027-01-12T15:00:00Z")));

        // Creator cannot kick self -> 409
        mockMvc.perform(
                        delete("/api/v1/groups/" + groupId + "/members/" + creator.userId())
                                .cookie(creator.sessionCookie())
                                .with(csrf()))
                .andExpect(status().isConflict());

        // Kick member -> 204
        mockMvc.perform(
                        delete("/api/v1/groups/" + groupId + "/members/" + member.userId())
                                .cookie(creator.sessionCookie())
                                .with(csrf()))
                .andExpect(status().isNoContent());

        // Group reverted to INDIVIDUAL, isPersonal remains false, all assignees cleared
        mockMvc.perform(get("/api/v1/groups/" + groupId).cookie(creator.sessionCookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.type").value("INDIVIDUAL"))
                .andExpect(jsonPath("$.memberCount").value(1))
                .andExpect(jsonPath("$.isPersonal").value(false));

        assertThat(
                        jdbcTemplate.queryForObject(
                                "SELECT assigned_user_id FROM tasks WHERE id = ?",
                                Long.class,
                                memberTaskId))
                .isNull();
        assertThat(
                        jdbcTemplate.queryForObject(
                                "SELECT assigned_user_id FROM tasks WHERE id = ?",
                                Long.class,
                                creatorTaskId))
                .isNull();

        // Option A: future due & reminder jobs rescheduled for creator
        assertThat(countJobs("task-due-notification", "task-due-" + memberTaskId)).isEqualTo(1);
        assertThat(countJobs("task-due-notification", "task-due-" + creatorTaskId)).isEqualTo(1);
        assertThat(
                        countJobs(
                                "task-reminder-notification",
                                "task-reminder-" + creatorTaskId + "-HOURS_1"))
                .isEqualTo(1);

        // Kicked member receives MEMBER_KICKED + TASK_UNASSIGNED
        assertThat(getNotifications(member.userId()))
                .extracting(Notification::getEventType)
                .containsExactlyInAnyOrder(
                        NotificationEventType.MEMBER_KICKED, NotificationEventType.TASK_UNASSIGNED);
        // Creator does NOT receive TASK_UNASSIGNED for their own task
        assertThat(getNotifications(creator.userId())).isEmpty();
    }

    @Test
    @DisplayName(
            "ROL-REQ-05 / COL-REQ-03: abandonar grupo notifica MEMBER_LEFT y borrar compartido"
                    + " envía GROUP_DELETED con detalle selectivo")
    void shouldLeaveGroupAndDeleteSharedGroupWithSelectiveNotices() throws Exception {
        AuthenticatedUser creator = register("c3@example.com", "creator3", "Creador");
        AuthenticatedUser memberA = register("a3@example.com", "membera3", "Ana");
        AuthenticatedUser memberB = register("b3@example.com", "memberb3", "Beto");
        AuthenticatedUser memberC = register("d3@example.com", "memberc3", "Carla");

        Long groupId = createGroup(creator.sessionCookie(), "Lanzamiento");
        addMember(groupId, memberA.userId(), "MANAGER", T0.plusSeconds(1));
        addMember(groupId, memberB.userId(), "VISITOR", T0.plusSeconds(2));
        addMember(groupId, memberC.userId(), "VISITOR", T0.plusSeconds(3));

        // Creator cannot leave -> 409
        mockMvc.perform(
                        delete("/api/v1/groups/" + groupId + "/members/me")
                                .cookie(creator.sessionCookie())
                                .with(csrf()))
                .andExpect(status().isConflict());

        // Member A leaves -> notifies creator, B, C with MEMBER_LEFT
        mockMvc.perform(
                        delete("/api/v1/groups/" + groupId + "/members/me")
                                .cookie(memberA.sessionCookie())
                                .with(csrf()))
                .andExpect(status().isNoContent());

        assertThat(getNotifications(creator.userId()))
                .extracting(Notification::getEventType)
                .containsExactly(NotificationEventType.MEMBER_LEFT);

        // Assign task only to member B (member C has 0 assigned tasks)
        jdbcTemplate.update(
                "INSERT INTO tasks (group_id, assigned_user_id, title, completed) VALUES (?, ?,"
                        + " 'Deploy final', false)",
                groupId,
                memberB.userId());

        // Insert a pending invitation expiration job to verify cleanup on group delete
        Long invId =
                jdbcTemplate.queryForObject(
                        "INSERT INTO group_invitations (group_id, inviter_id, invitee_id, status,"
                                + " created_at, expires_at) VALUES (?, ?, ?, 'PENDING', ?, ?)"
                                + " RETURNING id",
                        Long.class,
                        groupId,
                        creator.userId(),
                        memberA.userId(),
                        Timestamp.from(T0),
                        Timestamp.from(T0.plusSeconds(86_400)));
        jdbcTemplate.update(
                "INSERT INTO scheduled_tasks (task_name, task_instance, execution_time, picked,"
                        + " version) VALUES ('group-invitation-expiration', ?, ?, false, 1)",
                GroupInvitationSchedulePort.instanceId(invId),
                Timestamp.from(T0.plusSeconds(86_400)));

        // Creator deletes shared group -> 204
        mockMvc.perform(
                        delete("/api/v1/groups/" + groupId)
                                .cookie(creator.sessionCookie())
                                .with(csrf()))
                .andExpect(status().isNoContent());

        assertThat(
                        countJobs(
                                GroupInvitationSchedulePort.TASK_NAME,
                                GroupInvitationSchedulePort.instanceId(invId)))
                .isZero();

        Notification bDeleted =
                getNotifications(memberB.userId()).stream()
                        .filter(n -> n.getEventType() == NotificationEventType.GROUP_DELETED)
                        .findFirst()
                        .orElseThrow();
        assertThat(bDeleted.getContent()).contains("Deploy final");

        Notification cDeleted =
                getNotifications(memberC.userId()).stream()
                        .filter(n -> n.getEventType() == NotificationEventType.GROUP_DELETED)
                        .findFirst()
                        .orElseThrow();
        assertThat(cDeleted.getContent()).doesNotContain("tarea").doesNotContain("Deploy final");
    }
}
