package com.eyelesscode.task_by_task.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.lenient;

import com.eyelesscode.task_by_task.group.Group;
import com.eyelesscode.task_by_task.group.GroupRepository;
import com.eyelesscode.task_by_task.shared.AbstractIntegrationTest;
import com.eyelesscode.task_by_task.task.ReminderOffset;
import com.eyelesscode.task_by_task.task.Task;
import com.eyelesscode.task_by_task.task.TaskReminder;
import com.eyelesscode.task_by_task.task.TaskReminderRepository;
import com.eyelesscode.task_by_task.task.TaskRepository;
import com.eyelesscode.task_by_task.user.User;
import com.eyelesscode.task_by_task.user.UserRepository;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.ObjectMapper;

class ReminderNotificationDeliveryIntegrationTest extends AbstractIntegrationTest {

    // 2027-01-10 14:45:00 America/Bogota (UTC-5) == 19:45:00Z
    private static final Instant FIXED_NOW = Instant.parse("2027-01-10T19:45:00Z");

    private static String vapidPublicKeyBase64Url;
    private static String vapidPrivateKeyBase64Url;
    private static byte[] vapidRawPublicBytes;

    private static KeyPair clientKeyPair;
    private static byte[] clientPublicBytes;
    private static String clientP256dh;
    private static byte[] clientAuthBytes;
    private static String clientAuth;

    private static HttpServer server;
    private static String baseUrl;
    private static final AtomicReference<byte[]> LAST_ENCRYPTED_BODY = new AtomicReference<>();
    private static final AtomicReference<String> LAST_AUTH_HEADER = new AtomicReference<>();

    static {
        try {
            KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC");
            kpg.initialize(new ECGenParameterSpec("secp256r1"));

            KeyPair vapidKp = kpg.generateKeyPair();
            vapidRawPublicBytes =
                    WebPushCryptoUtils.encodeUncompressedPublicKey(
                            (ECPublicKey) vapidKp.getPublic());
            vapidPublicKeyBase64Url =
                    WebPushCryptoUtils.encodeBase64UrlNoPadding(vapidRawPublicBytes);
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

    @Autowired private ReminderNotificationJobService reminderNotificationJobService;
    @Autowired private UserRepository userRepository;
    @Autowired private GroupRepository groupRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private TaskReminderRepository taskReminderRepository;
    @Autowired private NotificationRepository notificationRepository;
    @Autowired private PushSubscriptionRepository pushSubscriptionRepository;
    @Autowired private ObjectMapper objectMapper;

    @MockitoBean private Clock clock;

    @BeforeAll
    static void startHttpServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();

        server.createContext(
                "/push/201",
                exchange -> {
                    LAST_AUTH_HEADER.set(exchange.getRequestHeaders().getFirst("Authorization"));
                    LAST_ENCRYPTED_BODY.set(exchange.getRequestBody().readAllBytes());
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
                "/push/404",
                exchange -> {
                    exchange.getRequestBody().readAllBytes();
                    exchange.sendResponseHeaders(404, -1);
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
    static void stopHttpServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @BeforeEach
    void setUp() {
        lenient().when(clock.instant()).thenReturn(FIXED_NOW);
        lenient().when(clock.getZone()).thenReturn(ZoneOffset.UTC);
        LAST_ENCRYPTED_BODY.set(null);
        LAST_AUTH_HEADER.set(null);
        userRepository.deleteAll();
    }

    @Test
    @DisplayName(
            "REM-REQ-18/19/20: persiste TASK_REMINDER, entrega Web Push RFC 8291/VAPID, limpia"
                    + " 404/410 y tolera 500")
    void deliversEncryptedReminderPushCleansUp404And410AndSurvives500() throws Exception {
        User user =
                userRepository.save(
                        new User(
                                "rem-push@example.com",
                                "rempush",
                                "Rem Push",
                                "hash",
                                "America/Bogota",
                                "12H",
                                FIXED_NOW,
                                FIXED_NOW));
        Group group = groupRepository.save(new Group(user, "Personal", true, FIXED_NOW, FIXED_NOW));
        Task task =
                taskRepository.save(
                        new Task(
                                group,
                                null,
                                "Pagar internet",
                                null,
                                false,
                                null,
                                LocalDate.of(2027, 1, 10),
                                LocalTime.of(15, 0),
                                FIXED_NOW,
                                FIXED_NOW));
        taskReminderRepository.save(new TaskReminder(task, ReminderOffset.MINUTES_15, FIXED_NOW));

        PushSubscription subOk =
                pushSubscriptionRepository.save(
                        new PushSubscription(
                                user, baseUrl + "/push/201", clientP256dh, clientAuth, FIXED_NOW));
        PushSubscription sub410 =
                pushSubscriptionRepository.save(
                        new PushSubscription(
                                user, baseUrl + "/push/410", clientP256dh, clientAuth, FIXED_NOW));
        PushSubscription sub404 =
                pushSubscriptionRepository.save(
                        new PushSubscription(
                                user, baseUrl + "/push/404", clientP256dh, clientAuth, FIXED_NOW));
        PushSubscription sub500 =
                pushSubscriptionRepository.save(
                        new PushSubscription(
                                user, baseUrl + "/push/500", clientP256dh, clientAuth, FIXED_NOW));

        Optional<Instant> result =
                reminderNotificationJobService.processReminderJob(
                        "task-reminder-" + task.getId() + "-MINUTES_15");
        assertThat(result).isEmpty();

        List<Notification> notifications =
                notificationRepository.findFirstPage(user.getId(), false, PageRequest.of(0, 10));
        assertThat(notifications).hasSize(1);
        Notification saved = notifications.getFirst();
        assertThat(saved.getEventType()).isEqualTo(NotificationEventType.TASK_REMINDER);
        assertThat(saved.getContent())
                .isEqualTo(
                        "Recordatorio (15 minutos antes): la tarea \"Pagar internet\" del grupo"
                                + " \"Personal\" vence el 10/01/2027 a las 3:00 PM.");

        assertThat(pushSubscriptionRepository.findById(subOk.getId())).isPresent();
        assertThat(pushSubscriptionRepository.findById(sub500.getId())).isPresent();
        assertThat(pushSubscriptionRepository.findById(sub410.getId())).isEmpty();
        assertThat(pushSubscriptionRepository.findById(sub404.getId())).isEmpty();

        assertThat(LAST_ENCRYPTED_BODY.get()).isNotNull();
        WebPushPayload decrypted = decryptClientPayload(LAST_ENCRYPTED_BODY.get());
        assertThat(decrypted.notificationId()).isEqualTo(saved.getId());
        assertThat(decrypted.eventType()).isEqualTo("TASK_REMINDER");
        assertThat(decrypted.title()).isEqualTo("Recordatorio de tarea");
        assertThat(decrypted.body()).isEqualTo(saved.getContent());
        assertThat(decrypted.taskId()).isEqualTo(task.getId());
        assertThat(decrypted.groupId()).isEqualTo(group.getId());

        String authHeader = LAST_AUTH_HEADER.get();
        assertThat(authHeader).startsWith("vapid t=");
        String jwt = authHeader.substring("vapid t=".length(), authHeader.indexOf(", k="));
        String[] parts = jwt.split("\\.");
        Signature verifier =
                Signature.getInstance("SHA256withPLAIN-ECDSA", WebPushCryptoUtils.bcProvider());
        verifier.initVerify(WebPushCryptoUtils.toEcPublicKey(vapidRawPublicBytes));
        verifier.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
        assertThat(verifier.verify(WebPushCryptoUtils.decodeBase64UrlOrStandard(parts[2])))
                .isTrue();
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
