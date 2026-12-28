package com.eyelesscode.task_by_task.group;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.lenient;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.eyelesscode.task_by_task.notification.Notification;
import com.eyelesscode.task_by_task.notification.NotificationEventType;
import com.eyelesscode.task_by_task.notification.NotificationRepository;
import com.eyelesscode.task_by_task.shared.AbstractIntegrationTest;
import com.eyelesscode.task_by_task.shared.ratelimit.RateLimitService;
import com.eyelesscode.task_by_task.user.UserRepository;
import jakarta.servlet.http.Cookie;
import java.sql.Timestamp;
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

class GroupInvitationIntegrationTest extends AbstractIntegrationTest {

    private static final Instant T0 = Instant.parse("2027-01-10T12:00:00Z");

    @Autowired private WebApplicationContext context;
    @Autowired private SessionRepositoryFilter<? extends Session> sessionRepositoryFilter;
    @Autowired private UserRepository userRepository;
    @Autowired private NotificationRepository notificationRepository;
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

    private Long sendInvitation(Cookie creatorCookie, Long groupId, String identifier)
            throws Exception {
        MvcResult res =
                mockMvc.perform(
                                post("/api/v1/groups/" + groupId + "/invitations")
                                        .cookie(creatorCookie)
                                        .with(csrf())
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content("{\"identifier\": \"" + identifier + "\"}"))
                        .andExpect(status().isCreated())
                        .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asLong();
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
            "EC-01 / INV-REQ-01..04: invitación case-insensitive, conversión 1->2 cancela jobs,"
                    + " validaciones y seguridad")
    void shouldInviteConvertToSharedCancelJobsAndValidateConstraints() throws Exception {
        AuthenticatedUser creator = register("ic1@example.com", "icreator1", "Creador");
        AuthenticatedUser invitee = register("ii1@example.com", "iinvitee1", "Invitado");
        AuthenticatedUser outsider = register("io1@example.com", "ioutsider1", "Externo");

        Long groupId = createGroup(creator.sessionCookie(), "Producto");
        Long existingTaskId =
                jdbcTemplate.queryForObject(
                        "INSERT INTO tasks (group_id, title, completed, due_date, due_time) VALUES"
                                + " (?, 'Tarea previa', false, '2027-01-12', '15:00:00') RETURNING"
                                + " id",
                        Long.class,
                        groupId);
        jdbcTemplate.update(
                "INSERT INTO scheduled_tasks (task_name, task_instance, execution_time, picked,"
                        + " version) VALUES ('task-due-notification', ?, ?, false, 1)",
                "task-due-" + existingTaskId,
                Timestamp.from(Instant.parse("2027-01-12T15:00:00Z")));

        // Personal group forbidden -> 409
        mockMvc.perform(
                        post("/api/v1/groups/" + creator.personalGroupId() + "/invitations")
                                .cookie(creator.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"identifier\": \"iinvitee1\"}"))
                .andExpect(status().isConflict());

        // Self-invite -> 400
        mockMvc.perform(
                        post("/api/v1/groups/" + groupId + "/invitations")
                                .cookie(creator.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"identifier\": \"IC1@EXAMPLE.COM\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(GroupInvitationService.SELF_INVITE_MESSAGE));

        // Unknown user -> 404
        mockMvc.perform(
                        post("/api/v1/groups/" + groupId + "/invitations")
                                .cookie(creator.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"identifier\": \"noexiste@example.com\"}"))
                .andExpect(status().isNotFound());

        // Non-creator / outsider -> 403
        mockMvc.perform(
                        post("/api/v1/groups/" + groupId + "/invitations")
                                .cookie(outsider.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"identifier\": \"iinvitee1\"}"))
                .andExpect(status().isForbidden());

        // Valid invite by uppercase email
        Long invId = sendInvitation(creator.sessionCookie(), groupId, "  II1@EXAMPLE.COM  ");
        assertThat(
                        countJobs(
                                GroupInvitationSchedulePort.TASK_NAME,
                                GroupInvitationSchedulePort.instanceId(invId)))
                .isEqualTo(1);
        assertThat(getNotifications(invitee.userId()))
                .hasSize(1)
                .first()
                .satisfies(
                        n -> {
                            assertThat(n.getEventType())
                                    .isEqualTo(NotificationEventType.INVITATION_RECEIVED);
                            assertThat(n.getReferenceId()).isEqualTo(invId);
                        });

        // Duplicate pending -> 409
        mockMvc.perform(
                        post("/api/v1/groups/" + groupId + "/invitations")
                                .cookie(creator.sessionCookie())
                                .with(csrf())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"identifier\": \"iinvitee1\"}"))
                .andExpect(status().isConflict());

        // Incoming and group pending lists
        mockMvc.perform(get("/api/v1/invitations").cookie(invitee.sessionCookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(invId));
        mockMvc.perform(
                        get("/api/v1/groups/" + groupId + "/invitations")
                                .cookie(creator.sessionCookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1));

        // Outsider cannot accept -> 403
        mockMvc.perform(
                        post("/api/v1/invitations/" + invId + "/accept")
                                .cookie(outsider.sessionCookie())
                                .with(csrf()))
                .andExpect(status().isForbidden());

        // Invitee accepts -> 200 OK, converts 1->2, cancels existing task jobs, notifies creator
        mockMvc.perform(
                        post("/api/v1/invitations/" + invId + "/accept")
                                .cookie(invitee.sessionCookie())
                                .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACCEPTED"))
                .andExpect(jsonPath("$.respondedAt").isNotEmpty());

        assertThat(
                        countJobs(
                                GroupInvitationSchedulePort.TASK_NAME,
                                GroupInvitationSchedulePort.instanceId(invId)))
                .isZero();
        assertThat(countJobs("task-due-notification", "task-due-" + existingTaskId)).isZero();

        mockMvc.perform(get("/api/v1/groups/" + groupId).cookie(invitee.sessionCookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.type").value("SHARED"))
                .andExpect(jsonPath("$.memberCount").value(2))
                .andExpect(jsonPath("$.currentUserRole").value("VISITOR"));

        assertThat(getNotifications(creator.userId()))
                .extracting(Notification::getEventType)
                .containsExactlyInAnyOrder(
                        NotificationEventType.INVITATION_ACCEPTED,
                        NotificationEventType.MEMBER_JOINED);
    }

    @Test
    @DisplayName(
            "EC-04 / EC-05: rechazo, expiración perezosa atómica (una sola INVITATION_EXPIRED) y"
                    + " reinvitación inmediata")
    void shouldRejectExpireOnceAndAllowImmediateReinvite() throws Exception {
        AuthenticatedUser creator = register("ic2@example.com", "icreator2", "Creador");
        AuthenticatedUser invitee = register("ii2@example.com", "iinvitee2", "Invitado");
        Long groupId = createGroup(creator.sessionCookie(), "Ventas");

        // Reject -> immediate re-invite allowed
        Long inv1 = sendInvitation(creator.sessionCookie(), groupId, "iinvitee2");
        mockMvc.perform(
                        post("/api/v1/invitations/" + inv1 + "/reject")
                                .cookie(invitee.sessionCookie())
                                .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REJECTED"));
        assertThat(getNotifications(creator.userId()))
                .extracting(Notification::getEventType)
                .containsExactly(NotificationEventType.INVITATION_REJECTED);

        // Re-invite immediately -> 201 Created
        Long inv2 = sendInvitation(creator.sessionCookie(), groupId, "iinvitee2");

        // Advance past 24h -> accept returns 409 and commits EXPIRED + single notification
        setClock(T0.plusSeconds(86_401));
        mockMvc.perform(
                        post("/api/v1/invitations/" + inv2 + "/accept")
                                .cookie(invitee.sessionCookie())
                                .with(csrf()))
                .andExpect(status().isConflict())
                .andExpect(
                        jsonPath("$.detail")
                                .value(GroupInvitationService.INVITATION_EXPIRED_MESSAGE));

        // Repeat list/reject does not emit duplicate INVITATION_EXPIRED
        mockMvc.perform(get("/api/v1/invitations").cookie(invitee.sessionCookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isEmpty());
        mockMvc.perform(
                        post("/api/v1/invitations/" + inv2 + "/reject")
                                .cookie(invitee.sessionCookie())
                                .with(csrf()))
                .andExpect(status().isConflict());

        long expiredCount =
                getNotifications(creator.userId()).stream()
                        .filter(n -> n.getEventType() == NotificationEventType.INVITATION_EXPIRED)
                        .count();
        assertThat(expiredCount).isEqualTo(1L);

        // Re-invite after expiry succeeds immediately
        Long inv3 = sendInvitation(creator.sessionCookie(), groupId, "iinvitee2");
        assertThat(inv3).isNotNull();

        // Accept and leave -> re-invite succeeds immediately
        mockMvc.perform(
                        post("/api/v1/invitations/" + inv3 + "/accept")
                                .cookie(invitee.sessionCookie())
                                .with(csrf()))
                .andExpect(status().isOk());
        mockMvc.perform(
                        delete("/api/v1/groups/" + groupId + "/members/me")
                                .cookie(invitee.sessionCookie())
                                .with(csrf()))
                .andExpect(status().isNoContent());
        Long inv4 = sendInvitation(creator.sessionCookie(), groupId, "iinvitee2");
        assertThat(inv4).isNotNull();
    }

    @Test
    @DisplayName(
            "EC-03: invitaciones no reservan cupo; dos aceptaciones concurrentes por el 5to cupo"
                    + " resultan en exactamente un 200 y un 409")
    void shouldEnforceFiveMemberCapUnderConcurrentAccepts() throws Exception {
        AuthenticatedUser creator = register("cap0@example.com", "capuser0", "C0");
        AuthenticatedUser u1 = register("cap1@example.com", "capuser1", "U1");
        AuthenticatedUser u2 = register("cap2@example.com", "capuser2", "U2");
        AuthenticatedUser u3 = register("cap3@example.com", "capuser3", "U3");
        AuthenticatedUser u4 = register("cap4@example.com", "capuser4", "U4");
        AuthenticatedUser u5 = register("cap5@example.com", "capuser5", "U5");

        Long groupId = createGroup(creator.sessionCookie(), "Grupo 5");

        // Send all 5 invitations while only creator is in the group (no seat reservation!)
        Long inv1 = sendInvitation(creator.sessionCookie(), groupId, "capuser1");
        Long inv2 = sendInvitation(creator.sessionCookie(), groupId, "capuser2");
        Long inv3 = sendInvitation(creator.sessionCookie(), groupId, "capuser3");
        Long inv4 = sendInvitation(creator.sessionCookie(), groupId, "capuser4");
        Long inv5 = sendInvitation(creator.sessionCookie(), groupId, "capuser5");

        // u1, u2, u3 accept -> group has 4 members
        for (var pair : List.of(List.of(u1, inv1), List.of(u2, inv2), List.of(u3, inv3))) {
            AuthenticatedUser u = (AuthenticatedUser) pair.get(0);
            Long inv = (Long) pair.get(1);
            mockMvc.perform(
                            post("/api/v1/invitations/" + inv + "/accept")
                                    .cookie(u.sessionCookie())
                                    .with(csrf()))
                    .andExpect(status().isOk());
        }

        // u4 and u5 race for the 5th seat
        CountDownLatch gate = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        List<Integer> statuses = Collections.synchronizedList(new ArrayList<>());
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (var pair : List.of(List.of(u4, inv4), List.of(u5, inv5))) {
                AuthenticatedUser u = (AuthenticatedUser) pair.get(0);
                Long inv = (Long) pair.get(1);
                futures.add(
                        executor.submit(
                                () -> {
                                    gate.await();
                                    int statusCode =
                                            mockMvc.perform(
                                                            post("/api/v1/invitations/"
                                                                            + inv
                                                                            + "/accept")
                                                                    .cookie(u.sessionCookie())
                                                                    .with(csrf()))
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
        Integer memberCount =
                jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM group_memberships WHERE group_id = ?",
                        Integer.class,
                        groupId);
        assertThat(memberCount).isEqualTo(5);
    }
}
