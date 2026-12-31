package com.eyelesscode.task_by_task.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.lenient;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.eyelesscode.task_by_task.group.Group;
import com.eyelesscode.task_by_task.group.GroupMembership;
import com.eyelesscode.task_by_task.group.GroupMembershipRepository;
import com.eyelesscode.task_by_task.group.GroupRepository;
import com.eyelesscode.task_by_task.shared.AbstractIntegrationTest;
import com.eyelesscode.task_by_task.shared.ratelimit.RateLimitService;
import com.eyelesscode.task_by_task.user.User;
import com.eyelesscode.task_by_task.user.UserRepository;
import jakarta.servlet.http.Cookie;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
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

class TaskAdvancedFiltersIntegrationTest extends AbstractIntegrationTest {

    // 2027-01-12 03:00:00Z == 2027-01-11 22:00:00 America/Bogota (UTC-5)
    private static final Instant T_NOW = Instant.parse("2027-01-12T03:00:00Z");

    @Autowired private WebApplicationContext context;
    @Autowired private SessionRepositoryFilter<? extends Session> sessionRepositoryFilter;
    @Autowired private UserRepository userRepository;
    @Autowired private GroupRepository groupRepository;
    @Autowired private GroupMembershipRepository groupMembershipRepository;
    @Autowired private RateLimitService rateLimitService;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private ObjectMapper objectMapper;

    @MockitoBean private Clock clock;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        lenient().when(clock.instant()).thenReturn(T_NOW);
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

    private AuthenticatedUser register(String email, String username, String timezone)
            throws Exception {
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
                        email, username, username, timezone);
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
        groupMembershipRepository.saveAndFlush(new GroupMembership(group, user, role, T_NOW));
    }

    private JsonNode createTask(Cookie cookie, Long groupId, String json) throws Exception {
        MvcResult result =
                mockMvc.perform(
                                post("/api/v1/groups/" + groupId + "/tasks")
                                        .cookie(cookie)
                                        .with(csrf())
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(json))
                        .andExpect(status().isCreated())
                        .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    @Test
    @DisplayName(
            "EC-01..EC-04: filtros CREATED en ZoneId del usuario y DUE excluyendo NULL y"
                    + " aceptando fechas futuras")
    void shouldFilterByCreatedInUserZoneAndByDueExcludingNull() throws Exception {
        // User in America/Bogota (UTC-5): T_NOW is 2027-01-11 22:00 local time
        AuthenticatedUser user = register("df@example.com", "datefilter", "America/Bogota");

        // Task A created at 2027-01-12T03:00:00Z (2027-01-11 22:00 Bogota -> local Jan 11!)
        JsonNode taskA =
                createTask(
                        user.sessionCookie(),
                        user.personalGroupId(),
                        "{\"title\": \"Creada noche Bogota\", \"dueDate\": \"2027-01-20\"}");
        Long taskAId = taskA.get("id").asLong();

        // Task B created earlier: 2027-01-10T04:00:00Z (2027-01-09 23:00 Bogota -> local Jan 9)
        JsonNode taskB =
                createTask(
                        user.sessionCookie(),
                        user.personalGroupId(),
                        "{\"title\": \"Sin vencimiento\"}");
        jdbcTemplate.update(
                "UPDATE tasks SET created_at = '2027-01-10T04:00:00Z' WHERE id = ?",
                taskB.get("id").asLong());

        // Task C due on 2027-01-15 (middle)
        JsonNode taskC =
                createTask(
                        user.sessionCookie(),
                        user.personalGroupId(),
                        "{\"title\": \"Vence pronto\", \"dueDate\": \"2027-01-15\","
                                + " \"dueTime\": \"23:59:00\"}");
        Long taskCId = taskC.get("id").asLong();
        jdbcTemplate.update(
                "UPDATE tasks SET created_at = '2027-01-10T10:00:00Z' WHERE id = ?", taskCId);

        // CREATED = 2027-01-11 matches ONLY taskA in America/Bogota
        mockMvc.perform(
                        get("/api/v1/tasks")
                                .cookie(user.sessionCookie())
                                .param("dateField", "CREATED")
                                .param("dateFrom", "2027-01-11")
                                .param("dateTo", "2027-01-11"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].id").value(taskAId));

        // CREATED future date in userZone (2027-01-12 is tomorrow in Bogota even though UTC is Jan
        // 12!)
        mockMvc.perform(
                        get("/api/v1/tasks")
                                .cookie(user.sessionCookie())
                                .param("dateField", "CREATED")
                                .param("dateFrom", "2027-01-12"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(TaskDateFilter.FUTURE_CREATED_DATE_MESSAGE));

        // DUE range excludes taskB (dueDate IS NULL) and accepts future dates
        mockMvc.perform(
                        get("/api/v1/groups/" + user.personalGroupId() + "/tasks")
                                .cookie(user.sessionCookie())
                                .param("dateField", "DUE")
                                .param("dateFrom", "2027-01-14")
                                .param("dateTo", "2027-01-25"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(2))
                .andExpect(jsonPath("$.content[0].id").value(taskCId))
                .andExpect(jsonPath("$.content[1].id").value(taskAId));
    }

    @Test
    @DisplayName("EC-05 / EC-06: filtro tagIds con semántica OR y paginación Keyset sin duplicados")
    void shouldFilterByTagIdsWithOrSemanticsAndZeroKeysetDuplicates() throws Exception {
        AuthenticatedUser user = register("tf@example.com", "tagfilter", "UTC");

        JsonNode t1 =
                createTask(
                        user.sessionCookie(),
                        user.personalGroupId(),
                        "{\"title\": \"T1\", \"tags\": [\"alpha\", \"beta\"]}");
        JsonNode t2 =
                createTask(
                        user.sessionCookie(),
                        user.personalGroupId(),
                        "{\"title\": \"T2\", \"tags\": [\"alpha\"]}");
        JsonNode t3 =
                createTask(
                        user.sessionCookie(),
                        user.personalGroupId(),
                        "{\"title\": \"T3\", \"tags\": [\"beta\"]}");
        createTask(
                user.sessionCookie(),
                user.personalGroupId(),
                "{\"title\": \"T4\", \"tags\": [\"gamma\"]}");

        Long alphaId = t1.get("tags").get(0).get("id").asLong();
        Long betaId = t1.get("tags").get(1).get("id").asLong();

        // Paginate with limit=2 across OR [alpha, beta] -> must return T1, T2, T3 with ZERO
        // duplicates
        List<Long> collectedIds = new ArrayList<>();
        String cursor = null;
        do {
            var req =
                    get("/api/v1/tasks")
                            .cookie(user.sessionCookie())
                            .param("groupIds", String.valueOf(user.personalGroupId()))
                            .param("tagIds", alphaId + "," + betaId)
                            .param("limit", "2");
            if (cursor != null) {
                req.param("cursor", cursor);
            }
            MvcResult res = mockMvc.perform(req).andExpect(status().isOk()).andReturn();
            JsonNode page = objectMapper.readTree(res.getResponse().getContentAsString());
            for (JsonNode item : page.get("content")) {
                collectedIds.add(item.get("id").asLong());
            }
            cursor = page.get("hasNext").asBoolean() ? page.get("nextCursor").asString() : null;
        } while (cursor != null);

        Set<Long> uniqueIds = new HashSet<>(collectedIds);
        assertThat(collectedIds).hasSize(3).hasSameSizeAs(uniqueIds);
        assertThat(uniqueIds)
                .containsExactlyInAnyOrder(
                        t1.get("id").asLong(), t2.get("id").asLong(), t3.get("id").asLong());
    }

    @Test
    @DisplayName(
            "EC-07..EC-09: Vista de resultados vs Vista de grupos (incluyendo search en blanco)")
    void shouldApplyResultViewOnlyWithoutGroupIdsAndWithActiveSearchOrDateFilter()
            throws Exception {
        AuthenticatedUser creator = register("rv-c@example.com", "rvcreator", "UTC");
        AuthenticatedUser other = register("rv-o@example.com", "rvother", "UTC");
        Long sharedGroupId = createGroup(creator.sessionCookie(), "Equipo");
        addMember(sharedGroupId, other.userId(), "VISITOR");

        // Individual task matching "Demo"
        createTask(
                creator.sessionCookie(),
                creator.personalGroupId(),
                "{\"title\": \"Demo personal\"}");
        // Shared task assigned to creator matching "Demo"
        createTask(
                creator.sessionCookie(),
                sharedGroupId,
                "{\"title\": \"Demo mia\", \"assignedUserId\": " + creator.userId() + "}");
        // Shared task assigned to OTHER matching "Demo" (must be excluded in Result View!)
        createTask(
                creator.sessionCookie(),
                sharedGroupId,
                "{\"title\": \"Demo de otro\", \"assignedUserId\": " + other.userId() + "}");
        // Shared task unassigned matching "Demo" (must be excluded in Result View!)
        createTask(creator.sessionCookie(), sharedGroupId, "{\"title\": \"Demo sin asignar\"}");

        // Plain GET /tasks (no search, no dateField, blank search) -> Group View (all 4)
        mockMvc.perform(get("/api/v1/tasks").cookie(creator.sessionCookie()).param("search", "   "))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(4));

        // GET /tasks?search=demo (no groupIds) -> Result View (only 2: personal + assigned to me)
        mockMvc.perform(
                        get("/api/v1/tasks")
                                .cookie(creator.sessionCookie())
                                .param("search", "demo"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(2));

        // GET /tasks?groupIds=<shared>&search=demo -> Group View (all 3 in shared group)
        mockMvc.perform(
                        get("/api/v1/tasks")
                                .cookie(creator.sessionCookie())
                                .param("groupIds", String.valueOf(sharedGroupId))
                                .param("search", "demo"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(3));
    }

    @Test
    @DisplayName(
            "FLT-REQ-10: cadena estricta de precedencia de 7 pasos (fecha -> tag único -> grupo"
                    + " 404/403 -> tags 404/403/400 -> limit)")
    void shouldEnforceSevenStepPrecedenceChain() throws Exception {
        AuthenticatedUser owner = register("pr-o@example.com", "prowner", "UTC");
        AuthenticatedUser other = register("pr-x@example.com", "prother", "UTC");
        Long secondGroupId = createGroup(owner.sessionCookie(), "Segundo");

        Long ownerSecondTagId =
                createTask(
                                owner.sessionCookie(),
                                secondGroupId,
                                "{\"title\": \"Task 1\", \"tags\": [\"otra\"]}")
                        .get("tags")
                        .get(0)
                        .get("id")
                        .asLong();
        Long otherTagId =
                createTask(
                                other.sessionCookie(),
                                other.personalGroupId(),
                                "{\"title\": \"Task 2\", \"tags\": [\"ajena\"]}")
                        .get("tags")
                        .get(0)
                        .get("id")
                        .asLong();

        // Step 2 (date range 400) beats Step 5 (non-existent tag 404) & Step 6 (invalid limit 400)
        mockMvc.perform(
                        get("/api/v1/tasks")
                                .cookie(owner.sessionCookie())
                                .param("groupIds", String.valueOf(owner.personalGroupId()))
                                .param("dateField", "DUE")
                                .param("dateFrom", "2027-01-20")
                                .param("dateTo", "2027-01-10")
                                .param("tagIds", "999999")
                                .param("limit", "999"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(TaskDateFilter.INVALID_DATE_ORDER_MESSAGE));

        // Step 3 (tagIds single-group 400) beats Step 4 (non-existent group 404)
        mockMvc.perform(
                        get("/api/v1/tasks")
                                .cookie(owner.sessionCookie())
                                .param("groupIds", "999998,999999")
                                .param("tagIds", "1"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(TaskService.TAG_FILTER_SINGLE_GROUP_MESSAGE));

        // Step 3 with 0 groups -> 400
        mockMvc.perform(get("/api/v1/tasks").cookie(owner.sessionCookie()).param("tagIds", "1"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(TaskService.TAG_FILTER_SINGLE_GROUP_MESSAGE));

        // Step 5.1: non-existent tagId -> 404
        mockMvc.perform(
                        get("/api/v1/tasks")
                                .cookie(owner.sessionCookie())
                                .param("groupIds", String.valueOf(owner.personalGroupId()))
                                .param("tagIds", "999999"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value("Etiqueta no encontrada"));

        // Step 5.2: tagId from inaccessible group -> 403
        mockMvc.perform(
                        get("/api/v1/tasks")
                                .cookie(owner.sessionCookie())
                                .param("groupIds", String.valueOf(owner.personalGroupId()))
                                .param("tagIds", String.valueOf(otherTagId)))
                .andExpect(status().isForbidden());

        // Step 5.3: tagId from another accessible group -> 400
        mockMvc.perform(
                        get("/api/v1/tasks")
                                .cookie(owner.sessionCookie())
                                .param("groupIds", String.valueOf(owner.personalGroupId()))
                                .param("tagIds", String.valueOf(ownerSecondTagId)))
                .andExpect(status().isBadRequest())
                .andExpect(
                        jsonPath("$.detail").value(TaskService.TAG_FILTER_FOREIGN_GROUP_MESSAGE));

        // Step 6: invalid limit -> 400
        mockMvc.perform(
                        get("/api/v1/tasks")
                                .cookie(owner.sessionCookie())
                                .param("groupIds", String.valueOf(owner.personalGroupId()))
                                .param("limit", "51"))
                .andExpect(status().isBadRequest());
    }
}
