package com.eyelesscode.task_by_task.notification;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Shared best-effort Web Push delivery dispatcher executed outside DB transactions, followed by an
 * isolated TX2 cleanup of stale {@code 404}/{@code 410} subscriptions ({@code NTF-REQ-17/18},
 * {@code REM-REQ-19/20}).
 */
@Component
public class WebPushDeliveryDispatcher {

    private static final Logger log = LoggerFactory.getLogger(WebPushDeliveryDispatcher.class);

    public record SubscriptionSnapshot(Long id, String endpoint, String p256dh, String auth) {}

    private final VapidConfigurationState vapidConfigurationState;
    private final WebPushEncryptionService encryptionService;
    private final WebPushTransport webPushTransport;
    private final PushSubscriptionRepository pushSubscriptionRepository;
    private final TransactionOperations transactionOperations;

    @Autowired
    public WebPushDeliveryDispatcher(
            VapidConfigurationState vapidConfigurationState,
            WebPushEncryptionService encryptionService,
            WebPushTransport webPushTransport,
            PushSubscriptionRepository pushSubscriptionRepository,
            PlatformTransactionManager transactionManager) {
        this(
                vapidConfigurationState,
                encryptionService,
                webPushTransport,
                pushSubscriptionRepository,
                requiresNewTemplate(transactionManager));
    }

    private static TransactionTemplate requiresNewTemplate(
            PlatformTransactionManager transactionManager) {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return template;
    }

    public WebPushDeliveryDispatcher(
            VapidConfigurationState vapidConfigurationState,
            WebPushEncryptionService encryptionService,
            WebPushTransport webPushTransport,
            PushSubscriptionRepository pushSubscriptionRepository,
            TransactionOperations transactionOperations) {
        this.vapidConfigurationState = Objects.requireNonNull(vapidConfigurationState);
        this.encryptionService = Objects.requireNonNull(encryptionService);
        this.webPushTransport = Objects.requireNonNull(webPushTransport);
        this.pushSubscriptionRepository = Objects.requireNonNull(pushSubscriptionRepository);
        this.transactionOperations = Objects.requireNonNull(transactionOperations);
    }

    public void dispatchAndCleanStale(
            WebPushPayload payload, List<SubscriptionSnapshot> subscriptions, Instant now) {
        Objects.requireNonNull(payload, "payload must not be null");
        Objects.requireNonNull(subscriptions, "subscriptions must not be null");
        Objects.requireNonNull(now, "now must not be null");

        if (!vapidConfigurationState.isActive()) {
            log.debug(
                    "Notificación in-app {} persistida; envío Web Push omitido (VAPID inactivo).",
                    payload.notificationId());
            return;
        }
        if (subscriptions.isEmpty()) {
            log.debug(
                    "Notificación in-app {} persistida; el destinatario no tiene suscripciones"
                            + " push activas.",
                    payload.notificationId());
            return;
        }

        List<Long> staleSubscriptionIds = new ArrayList<>();
        for (SubscriptionSnapshot sub : subscriptions) {
            try {
                byte[] encryptedBody =
                        encryptionService.serializeAndEncrypt(payload, sub.p256dh(), sub.auth());
                String vapidHeader =
                        encryptionService.createVapidAuthorizationHeader(
                                sub.endpoint(), vapidConfigurationState, now);
                WebPushTransport.DeliveryResult result =
                        webPushTransport.send(sub.endpoint(), encryptedBody, vapidHeader);

                if (result.outcome() == WebPushTransport.DeliveryOutcome.GONE_404_OR_410) {
                    log.info(
                            "Suscripción push id={} reportó HTTP {}; marcada para eliminación"
                                    + " automática.",
                            sub.id(),
                            result.statusCode());
                    staleSubscriptionIds.add(sub.id());
                } else if (result.outcome() == WebPushTransport.DeliveryOutcome.TRANSIENT_ERROR) {
                    log.warn(
                            "Fallo transitorio al enviar Web Push a suscripción id={} (status={},"
                                    + " detalle={}); se conserva la notificación in-app.",
                            sub.id(),
                            result.statusCode(),
                            result.diagnosticMessage());
                }
            } catch (Exception ex) {
                log.warn(
                        "Error al preparar o enviar Web Push para suscripción id={} ({}); se"
                                + " continúa con las demás suscripciones.",
                        sub.id(),
                        ex.getClass().getSimpleName());
            }
        }

        if (!staleSubscriptionIds.isEmpty()) {
            try {
                transactionOperations.executeWithoutResult(
                        status -> pushSubscriptionRepository.deleteAllByIdIn(staleSubscriptionIds));
            } catch (Exception ex) {
                log.warn(
                        "No se pudieron limpiar suscripciones push expiradas {} ({}).",
                        staleSubscriptionIds,
                        ex.getClass().getSimpleName());
            }
        }
    }
}
