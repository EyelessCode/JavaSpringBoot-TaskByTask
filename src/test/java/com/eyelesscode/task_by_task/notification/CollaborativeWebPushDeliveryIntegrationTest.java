package com.eyelesscode.task_by_task.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.lenient;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.eyelesscode.task_by_task.shared.AbstractIntegrationTest;
import com.eyelesscode.task_by_task.shared.ratelimit.RateLimitService;
import com.eyelesscode.task_by_task.user.User;
import com.eyelesscode.task_by_task.user.UserRepository;
import com.sun.net.httpserver.HttpServer;
import jakarta.servlet.http.Cookie;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.session.Session;
import org.springframework.session.web.http.SessionRepositoryFilter;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.ObjectMapper;

class CollaborativeWebPushDeliveryIntegrationTest extends AbstractIntegrationTest {

    private static final Instant FIXED_NOW = Instant.parse("2027-01-10T12:00:00Z");

    private static String vapidPublicKeyBase64Url;
    private static String vapidPrivateKeyBase64Url;
    private static KeyPair clientKeyPair;
    private static byte[] clientPublicBytes;
    private static String clientP256dh;
    private static byte[] clientAuthBytes;
    private static String clientAuth;

    private static HttpServer server;
    private static String baseUrl;
    private static final List<byte[]> RECEIVED_BODIES = new CopyOnWriteArrayList<>();

    static {
        try {
            KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC");
            kpg.initialize(new ECGenParameterSpec("secp256r1"));

            KeyPair vapidKp = kpg.generateKeyPair();
            byte[] vapidRawPub =
                    WebPushCryptoUtils.encodeUncompressedPublicKey(
                            (ECPublicKey) vapidKp.getPublic());
            vapidPublicKeyBase64Url = WebPushCryptoUtils.encodeBase64UrlNoPadding(vapidRawPub);
            vapidPrivateKeyBase64Url =
                    WebPushCryptoUtils.encodeBase64UrlNoPadding(
                            WebPushCryptoUtils.encodePrivateKeyScalar(
                                    (ECPrivateKey) vapidKp.getPrivate()));

            clientKeyPair = kpg.generateKeyPair();
            clientPublicBytes =
                    WebPushCryptoUtils.encodeUncompressedPublicKey(
                            (ECPublicKey) clientKeyPair.getPublic());
            clientP256dh = WebPushCryptoUtils.encodeBase64UrlNoPadding(clientPublicBytes);
            clientAuthBytes = new byte[16];
            new SecureRandom().nextBytes(clientAuthBytes);
            clientAuth = WebPushCryptoUtils.encodeBase64UrlNoPadding(clientAuthBytes);
        } catch (Exception ex) {
            throw new ExceptionInInitializerError(ex);
        }
    }

    @DynamicPropertySource
    static void registerVapidProperties(DynamicPropertyRegistry registry) {
        registry.add("app.web-push.enabled", () -> "true");
        registry.add("app.web-push.vapid.public-key", () -> vapidPublicKeyBase64Url);
        registry.add("app.web-push.vapid.private-key", () -> vapidPrivateKeyBase64Url);
        registry.add("app.web-push.vapid.subject", () -> "mailto:push@taskbytask.app");
    }

    @Autowired private WebApplicationContext context;
    @Autowired private SessionRepositoryFilter<? extends Session> sessionRepositoryFilter;
    @Autowired private UserRepository userRepository;
    @Autowired private NotificationRepository notificationRepository;
    @Autowired private PushSubscriptionRepository pushSubscriptionRepository;
    @Autowired private RateLimitService rateLimitService;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private ObjectMapper objectMapper;

    @MockitoBean private Clock clock;

    private MockMvc mockMvc;

    @BeforeAll
    static void startServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        server.createContext(
                "/push/201",
                exchange -> {
                    RECEIVED_BODIES.add(exchange.getRequestBody().readAllBytes());
                    exchange.sendResponseHeaders(201, -1);
                    exchange.close();
                });
        server.createContext(
                "/push/410",
                exchange -> {
                    exchange.getRequestBody().readAllBytes();
                    exchange.sendResponseHeaders(410, -1);
                    exchange.close();
                });
        server.createContext(
                "/push/500",
                exchange -> {
                    exchange.getRequestBody().readAllBytes();
                    exchange.sendResponseHeaders(500, -1);
                    exchange.close();
                });
        server.start();
    }

    @AfterAll
    static void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @BeforeEach
    void setUp() {
        lenient().when(clock.instant()).thenReturn(FIXED_NOW);
        lenient().when(clock.getZone()).thenReturn(ZoneOffset.UTC);
        mockMvc =
                MockMvcBuilders.webAppContextSetup(context)
                        .addFilters(sessionRepositoryFilter)
                        .apply(springSecurity())
                        .build();
        RECEIVED_BODIES.clear();
        rateLimitService.clear();
        jdbcTemplate.execute("DELETE FROM scheduled_tasks");
        jdbcTemplate.execute("DELETE FROM SPRING_SESSION");
        userRepository.deleteAll();
    }

    private record AuthenticatedUser(Long userId, Cookie sessionCookie) {}

    private AuthenticatedUser register(String email, String username, String displayName)
            throws Exception {
        MvcResult result =
                mockMvc.perform(
                                post("/api/v1/auth/register")
                                        .with(csrf())
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(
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
                                                        email, username, displayName)))
                        .andExpect(status().isCreated())
                        .andReturn();
        rateLimitService.clear();
        Long userId =
                objectMapper
                        .readTree(result.getResponse().getContentAsString())
                        .get("user")
                        .get("id")
                        .asLong();
        return new AuthenticatedUser(userId, result.getResponse().getCookie("SESSION"));
    }

    @Test
    @DisplayName(
            "COL-REQ-05 / EC-13: Web Push AFTER_COMMIT RFC 8291 para INVITATION_RECEIVED y"
                    + " TASK_ASSIGNED, limpieza TX2 410 y tolerancia a 500")
    void deliversCollaborativeWebPushAfterCommitAndCleans410WhileSurviving500() throws Exception {
        AuthenticatedUser creator = register("cp-c@example.com", "cpcreator", "Ana");
        AuthenticatedUser invitee = register("cp-i@example.com", "cpinvitee", "Luis");
        User inviteeEntity = userRepository.findById(invitee.userId()).orElseThrow();

        PushSubscription subOk =
                pushSubscriptionRepository.save(
                        new PushSubscription(
                                inviteeEntity,
                                baseUrl + "/push/201",
                                clientP256dh,
                                clientAuth,
                                FIXED_NOW));
        PushSubscription sub410 =
                pushSubscriptionRepository.save(
                        new PushSubscription(
                                inviteeEntity,
                                baseUrl + "/push/410",
                                clientP256dh,
                                clientAuth,
                                FIXED_NOW));
        PushSubscription sub500 =
                pushSubscriptionRepository.save(
                        new PushSubscription(
                                inviteeEntity,
                                baseUrl + "/push/500",
                                clientP256dh,
                                clientAuth,
                                FIXED_NOW));

        MvcResult groupRes =
                mockMvc.perform(
                                post("/api/v1/groups")
                                        .cookie(creator.sessionCookie())
                                        .with(csrf())
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content("{\"name\": \"Equipo Push\"}"))
                        .andExpect(status().isCreated())
                        .andReturn();
        Long groupId =
                objectMapper
                        .readTree(groupRes.getResponse().getContentAsString())
                        .get("id")
                        .asLong();

        // 1. Invite -> commits, delivers INVITATION_RECEIVED push (taskId=null, referenceId=invId),
        // cleans 410, survives 500
        MvcResult invRes =
                mockMvc.perform(
                                post("/api/v1/groups/" + groupId + "/invitations")
                                        .cookie(creator.sessionCookie())
                                        .with(csrf())
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content("{\"identifier\": \"cpinvitee\"}"))
                        .andExpect(status().isCreated())
                        .andReturn();
        Long invId =
                objectMapper.readTree(invRes.getResponse().getContentAsString()).get("id").asLong();

        assertThat(pushSubscriptionRepository.findById(subOk.getId())).isPresent();
        assertThat(pushSubscriptionRepository.findById(sub500.getId())).isPresent();
        assertThat(pushSubscriptionRepository.findById(sub410.getId())).isEmpty();

        assertThat(RECEIVED_BODIES).hasSize(1);
        WebPushPayload invPayload = decryptClientPayload(RECEIVED_BODIES.getFirst());
        assertThat(invPayload.eventType()).isEqualTo("INVITATION_RECEIVED");
        assertThat(invPayload.title()).isEqualTo("Invitación a grupo");
        assertThat(invPayload.taskId()).isNull();
        assertThat(invPayload.groupId()).isEqualTo(groupId);
        assertThat(invPayload.referenceId()).isEqualTo(invId);

        // 2. Accept invitation & create assigned task -> delivers TASK_ASSIGNED push
        RECEIVED_BODIES.clear();
        mockMvc.perform(
                        post("/api/v1/invitations/" + invId + "/accept")
                                .cookie(invitee.sessionCookie())
                                .with(csrf()))
                .andExpect(status().isOk());

        MvcResult taskRes =
                mockMvc.perform(
                                post("/api/v1/groups/" + groupId + "/tasks")
                                        .cookie(creator.sessionCookie())
                                        .with(csrf())
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(
                                                String.format(
                                                        "{\"title\": \"Preparar demo\","
                                                                + " \"assignedUserId\": %d}",
                                                        invitee.userId())))
                        .andExpect(status().isCreated())
                        .andReturn();
        Long taskId =
                objectMapper
                        .readTree(taskRes.getResponse().getContentAsString())
                        .get("id")
                        .asLong();

        assertThat(RECEIVED_BODIES).hasSize(1);
        WebPushPayload taskPayload = decryptClientPayload(RECEIVED_BODIES.getFirst());
        assertThat(taskPayload.eventType()).isEqualTo("TASK_ASSIGNED");
        assertThat(taskPayload.title()).isEqualTo("Nueva tarea asignada");
        assertThat(taskPayload.taskId()).isEqualTo(taskId);
        assertThat(taskPayload.groupId()).isEqualTo(groupId);
        assertThat(taskPayload.referenceId()).isEqualTo(taskId);

        // Verify in-app notifications persisted verbatim
        List<Notification> stored =
                notificationRepository.findFirstPage(
                        invitee.userId(), false, PageRequest.of(0, 10));
        assertThat(stored)
                .extracting(Notification::getEventType)
                .containsExactlyInAnyOrder(
                        NotificationEventType.INVITATION_RECEIVED,
                        NotificationEventType.TASK_ASSIGNED);
    }

    private WebPushPayload decryptClientPayload(byte[] encrypted) throws Exception {
        ByteBuffer buf = ByteBuffer.wrap(encrypted);
        byte[] salt = new byte[16];
        buf.get(salt);
        buf.getInt();
        int idlen = Byte.toUnsignedInt(buf.get());
        byte[] asPublicBytes = new byte[idlen];
        buf.get(asPublicBytes);
        byte[] ciphertextAndTag = new byte[buf.remaining()];
        buf.get(ciphertextAndTag);

        KeyAgreement ka = KeyAgreement.getInstance("ECDH");
        ka.init(clientKeyPair.getPrivate());
        ka.doPhase(WebPushCryptoUtils.toEcPublicKey(asPublicBytes), true);
        byte[] ecdhSecret = ka.generateSecret();

        byte[] prkKey = WebPushEncryptionService.hmacSha256(clientAuthBytes, ecdhSecret);
        byte[] infoPrefix = "WebPush: info\0".getBytes(StandardCharsets.US_ASCII);
        byte[] keyInfo =
                ByteBuffer.allocate(
                                infoPrefix.length + clientPublicBytes.length + asPublicBytes.length)
                        .put(infoPrefix)
                        .put(clientPublicBytes)
                        .put(asPublicBytes)
                        .array();
        byte[] ikm = WebPushEncryptionService.hkdfExpand(prkKey, keyInfo, 32);
        byte[] prk = WebPushEncryptionService.hmacSha256(salt, ikm);
        byte[] cek =
                WebPushEncryptionService.hkdfExpand(
                        prk,
                        "Content-Encoding: aes128gcm\0".getBytes(StandardCharsets.US_ASCII),
                        16);
        byte[] nonce =
                WebPushEncryptionService.hkdfExpand(
                        prk, "Content-Encoding: nonce\0".getBytes(StandardCharsets.US_ASCII), 12);

        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(
                Cipher.DECRYPT_MODE,
                new SecretKeySpec(cek, "AES"),
                new GCMParameterSpec(128, nonce));
        byte[] padded = cipher.doFinal(ciphertextAndTag);
        return objectMapper.readValue(
                Arrays.copyOf(padded, padded.length - 1), WebPushPayload.class);
    }
}
