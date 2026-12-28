package com.eyelesscode.task_by_task.notification;

import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Listens for {@link WebPushDispatchEvent} and delivers best-effort Web Push strictly after the
 * originating business transaction commits ({@code COL-REQ-05}, {@code RF-27}).
 */
@Component
public class WebPushAfterCommitListener {

    private final WebPushDeliveryDispatcher webPushDeliveryDispatcher;

    public WebPushAfterCommitListener(WebPushDeliveryDispatcher webPushDeliveryDispatcher) {
        this.webPushDeliveryDispatcher = webPushDeliveryDispatcher;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onWebPushDispatch(WebPushDispatchEvent event) {
        webPushDeliveryDispatcher.dispatchAndCleanStale(
                event.payload(), event.subscriptions(), event.now());
    }
}
