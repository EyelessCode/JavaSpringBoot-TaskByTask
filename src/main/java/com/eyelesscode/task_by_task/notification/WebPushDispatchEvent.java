package com.eyelesscode.task_by_task.notification;

import java.time.Instant;
import java.util.List;

/**
 * Spring application event published inside TX1 to dispatch Web Push strictly {@code AFTER_COMMIT}.
 */
public record WebPushDispatchEvent(
        WebPushPayload payload,
        List<WebPushDeliveryDispatcher.SubscriptionSnapshot> subscriptions,
        Instant now) {}
