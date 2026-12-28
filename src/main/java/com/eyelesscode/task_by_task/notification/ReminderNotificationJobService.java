package com.eyelesscode.task_by_task.notification;

import com.eyelesscode.task_by_task.shared.time.DateTimeProvider;
import com.eyelesscode.task_by_task.task.ReminderOffset;
import com.eyelesscode.task_by_task.task.Task;
import com.eyelesscode.task_by_task.task.TaskReminderRepository;
import com.eyelesscode.task_by_task.task.TaskReminderSchedulePort;
import com.eyelesscode.task_by_task.task.TaskRepository;
import com.eyelesscode.task_by_task.user.User;
import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Orchestrates pre-due task reminder jobs ({@code RF-20}, {@code REM-REQ-14..20}) with strict
 * transaction isolation (TX1 DB -> non-TX HTTP Web Push -> TX2 stale cleanup).
 */
@Service
public class ReminderNotificationJobService {

    private static final Logger log = LoggerFactory.getLogger(ReminderNotificationJobService.class);

    private final TaskRepository taskRepository;
    private final TaskReminderRepository taskReminderRepository;
    private final NotificationRepository notificationRepository;
    private final PushSubscriptionRepository pushSubscriptionRepository;
    private final NotificationContentFormatter contentFormatter;
    private final TaskNotificationRecipientResolver recipientResolver;
    private final WebPushDeliveryDispatcher webPushDeliveryDispatcher;
    private final DateTimeProvider dateTimeProvider;
    private final TransactionOperations transactionOperations;

    @Autowired
    public ReminderNotificationJobService(
            TaskRepository taskRepository,
            TaskReminderRepository taskReminderRepository,
            NotificationRepository notificationRepository,
            PushSubscriptionRepository pushSubscriptionRepository,
            NotificationContentFormatter contentFormatter,
            TaskNotificationRecipientResolver recipientResolver,
            WebPushDeliveryDispatcher webPushDeliveryDispatcher,
            DateTimeProvider dateTimeProvider,
            PlatformTransactionManager transactionManager) {
        this(
                taskRepository,
                taskReminderRepository,
                notificationRepository,
                pushSubscriptionRepository,
                contentFormatter,
                recipientResolver,
                webPushDeliveryDispatcher,
                dateTimeProvider,
                new TransactionTemplate(transactionManager));
    }

    ReminderNotificationJobService(
            TaskRepository taskRepository,
            TaskReminderRepository taskReminderRepository,
            NotificationRepository notificationRepository,
            PushSubscriptionRepository pushSubscriptionRepository,
            NotificationContentFormatter contentFormatter,
            TaskNotificationRecipientResolver recipientResolver,
            WebPushDeliveryDispatcher webPushDeliveryDispatcher,
            DateTimeProvider dateTimeProvider,
            TransactionOperations transactionOperations) {
        this.taskRepository = Objects.requireNonNull(taskRepository);
        this.taskReminderRepository = Objects.requireNonNull(taskReminderRepository);
        this.notificationRepository = Objects.requireNonNull(notificationRepository);
        this.pushSubscriptionRepository = Objects.requireNonNull(pushSubscriptionRepository);
        this.contentFormatter = Objects.requireNonNull(contentFormatter);
        this.recipientResolver = Objects.requireNonNull(recipientResolver);
        this.webPushDeliveryDispatcher = Objects.requireNonNull(webPushDeliveryDispatcher);
        this.dateTimeProvider = Objects.requireNonNull(dateTimeProvider);
        this.transactionOperations = Objects.requireNonNull(transactionOperations);
    }

    record ParsedReminderInstance(Long taskId, ReminderOffset offset) {}

    private sealed interface TxOutcome {
        record NoOp() implements TxOutcome {}

        record Reschedule(Instant nextExecutionTime) implements TxOutcome {}

        record Dispatched(
                WebPushPayload payload,
                List<WebPushDeliveryDispatcher.SubscriptionSnapshot> subscriptions,
                Instant now)
                implements TxOutcome {}
    }

    public Optional<Instant> processReminderJob(String taskInstanceId) {
        ParsedReminderInstance parsed = parseInstanceId(taskInstanceId);
        if (parsed == null) {
            log.warn(
                    "Identificador de instancia de recordatorio inválido '{}'; se descarta el job"
                            + " (REM-REQ-15).",
                    taskInstanceId);
            return Optional.empty();
        }

        TxOutcome outcome =
                transactionOperations.execute(
                        status -> executeTx1(parsed.taskId(), parsed.offset()));
        if (outcome == null || outcome instanceof TxOutcome.NoOp) {
            return Optional.empty();
        }
        if (outcome instanceof TxOutcome.Reschedule(Instant nextExecutionTime)) {
            log.debug(
                    "Recordatorio {}/{} pospuesto; se reprograma job para {}.",
                    parsed.taskId(),
                    parsed.offset(),
                    nextExecutionTime);
            return Optional.of(nextExecutionTime);
        }

        TxOutcome.Dispatched dispatched = (TxOutcome.Dispatched) outcome;
        webPushDeliveryDispatcher.dispatchAndCleanStale(
                dispatched.payload(), dispatched.subscriptions(), dispatched.now());
        return Optional.empty();
    }

    private TxOutcome executeTx1(Long taskId, ReminderOffset offset) {
        Optional<Task> taskOpt = taskRepository.findByIdForDueNotification(taskId);
        if (taskOpt.isEmpty()) {
            log.debug("Tarea {} no existe al ejecutar recordatorio {}; no-op.", taskId, offset);
            return new TxOutcome.NoOp();
        }

        Task task = taskOpt.get();
        if (task.isCompleted() || task.getDueDate() == null || task.getDueTime() == null) {
            log.debug(
                    "Tarea {} completada o sin fecha/hora al ejecutar recordatorio {}; no-op.",
                    taskId,
                    offset);
            return new TxOutcome.NoOp();
        }

        if (!taskReminderRepository.existsByTaskIdAndOffset(taskId, offset)) {
            log.debug("Recordatorio {}/{} ya no está configurado; no-op.", taskId, offset);
            return new TxOutcome.NoOp();
        }

        Optional<User> recipientOpt = recipientResolver.resolveRecipient(task);
        if (recipientOpt.isEmpty()) {
            log.debug(
                    "Tarea {} sin destinatario resoluble para recordatorio {}; no-op.",
                    taskId,
                    offset);
            return new TxOutcome.NoOp();
        }

        User recipient = recipientOpt.get();
        ZoneId recipientZone = dateTimeProvider.parseZoneId(recipient.getTimezone());
        Instant now = dateTimeProvider.now().truncatedTo(ChronoUnit.MICROS);

        Instant dueInstant =
                dateTimeProvider.calculateDueInstant(
                        task.getDueDate(), task.getDueTime(), recipientZone);
        if (!now.isBefore(dueInstant)) {
            log.debug(
                    "Recordatorio {}/{} alcanzó o superó el vencimiento ({} >= {}); no-op"
                            + " (REM-REQ-15).",
                    taskId,
                    offset,
                    now,
                    dueInstant);
            return new TxOutcome.NoOp();
        }

        Instant triggerInstant =
                offset.calculateTriggerInstant(task.getDueDate(), task.getDueTime(), recipientZone);
        if (triggerInstant.isAfter(now.plusSeconds(1))) {
            return new TxOutcome.Reschedule(triggerInstant);
        }

        String content =
                contentFormatter.formatTaskReminderContent(
                        task.getTitle(),
                        task.getGroup().getName(),
                        task.getDueDate(),
                        task.getDueTime(),
                        offset,
                        recipient.getTimeFormat());

        Notification savedNotification =
                notificationRepository.saveAndFlush(
                        new Notification(
                                recipient,
                                NotificationEventType.TASK_REMINDER,
                                content,
                                false,
                                now));

        WebPushPayload payload =
                new WebPushPayload(
                        savedNotification.getId(),
                        NotificationEventType.TASK_REMINDER.name(),
                        NotificationContentFormatter.REMINDER_PUSH_NOTIFICATION_TITLE,
                        content,
                        task.getId(),
                        task.getGroup().getId(),
                        task.getId(),
                        now);

        List<WebPushDeliveryDispatcher.SubscriptionSnapshot> snapshots =
                pushSubscriptionRepository.findAllByUserId(recipient.getId()).stream()
                        .map(
                                sub ->
                                        new WebPushDeliveryDispatcher.SubscriptionSnapshot(
                                                sub.getId(),
                                                sub.getEndpoint(),
                                                sub.getP256dh(),
                                                sub.getAuth()))
                        .toList();

        return new TxOutcome.Dispatched(payload, snapshots, now);
    }

    static ParsedReminderInstance parseInstanceId(String taskInstanceId) {
        if (taskInstanceId == null
                || !taskInstanceId.startsWith(TaskReminderSchedulePort.INSTANCE_PREFIX)) {
            return null;
        }
        String remainder =
                taskInstanceId.substring(TaskReminderSchedulePort.INSTANCE_PREFIX.length());
        int dashIndex = remainder.indexOf('-');
        if (dashIndex <= 0 || dashIndex >= remainder.length() - 1) {
            return null;
        }
        String idPart = remainder.substring(0, dashIndex);
        String offsetPart = remainder.substring(dashIndex + 1);
        long taskId;
        try {
            taskId = Long.parseLong(idPart);
            if (taskId <= 0) {
                return null;
            }
        } catch (NumberFormatException ex) {
            return null;
        }
        ReminderOffset offset;
        try {
            offset = ReminderOffset.valueOf(offsetPart);
        } catch (IllegalArgumentException ex) {
            return null;
        }
        return new ParsedReminderInstance(taskId, offset);
    }
}
