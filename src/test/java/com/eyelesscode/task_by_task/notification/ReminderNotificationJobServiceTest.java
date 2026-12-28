package com.eyelesscode.task_by_task.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.eyelesscode.task_by_task.group.Group;
import com.eyelesscode.task_by_task.shared.time.DateTimeProvider;
import com.eyelesscode.task_by_task.task.ReminderOffset;
import com.eyelesscode.task_by_task.task.Task;
import com.eyelesscode.task_by_task.task.TaskReminderRepository;
import com.eyelesscode.task_by_task.task.TaskRepository;
import com.eyelesscode.task_by_task.user.User;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.support.TransactionOperations;

class ReminderNotificationJobServiceTest {

    // 2027-01-10 14:45:00Z
    private static final Instant FIXED_NOW = Instant.parse("2027-01-10T14:45:00Z");

    private TaskRepository taskRepository;
    private TaskReminderRepository taskReminderRepository;
    private NotificationRepository notificationRepository;
    private PushSubscriptionRepository pushSubscriptionRepository;
    private NotificationContentFormatter contentFormatter;
    private TaskNotificationRecipientResolver recipientResolver;
    private WebPushDeliveryDispatcher webPushDeliveryDispatcher;
    private DateTimeProvider dateTimeProvider;
    private ReminderNotificationJobService jobService;

    @BeforeEach
    void setUp() {
        taskRepository = mock(TaskRepository.class);
        taskReminderRepository = mock(TaskReminderRepository.class);
        notificationRepository = mock(NotificationRepository.class);
        pushSubscriptionRepository = mock(PushSubscriptionRepository.class);
        contentFormatter = new NotificationContentFormatter();
        recipientResolver = mock(TaskNotificationRecipientResolver.class);
        webPushDeliveryDispatcher = mock(WebPushDeliveryDispatcher.class);
        dateTimeProvider = new DateTimeProvider(Clock.fixed(FIXED_NOW, ZoneOffset.UTC));

        jobService =
                new ReminderNotificationJobService(
                        taskRepository,
                        taskReminderRepository,
                        notificationRepository,
                        pushSubscriptionRepository,
                        contentFormatter,
                        recipientResolver,
                        webPushDeliveryDispatcher,
                        dateTimeProvider,
                        TransactionOperations.withoutTransaction());
    }

    private static User user(Long id, String timezone, String timeFormat) {
        User u =
                new User(
                        "u" + id + "@example.com",
                        "user" + id,
                        "User",
                        "hash",
                        timezone,
                        timeFormat,
                        FIXED_NOW,
                        FIXED_NOW);
        u.setId(id);
        return u;
    }

    private static Task task(
            Long id, User creator, boolean completed, LocalDate dueDate, LocalTime dueTime) {
        Group g = new Group(creator, "Trabajo", false, FIXED_NOW, FIXED_NOW);
        g.setId(5L);
        Task t =
                new Task(
                        g,
                        null,
                        "Enviar reporte",
                        null,
                        completed,
                        completed ? FIXED_NOW : null,
                        dueDate,
                        dueTime,
                        FIXED_NOW,
                        FIXED_NOW);
        t.setId(id);
        return t;
    }

    @Test
    @DisplayName(
            "REM-REQ-15: no-op en instancia malformada, tarea ausente, completada, sin fecha/hora,"
                    + " recordatorio borrado o sin destinatario")
    void noOpOnMalformedMissingCompletedNoDueTimeDeletedReminderOrNoRecipient() {
        assertThat(jobService.processReminderJob(null)).isEmpty();
        assertThat(jobService.processReminderJob("task-due-10")).isEmpty();
        assertThat(jobService.processReminderJob("task-reminder-abc-MINUTES_15")).isEmpty();
        assertThat(jobService.processReminderJob("task-reminder-0-MINUTES_15")).isEmpty();
        assertThat(jobService.processReminderJob("task-reminder-10-INVALID")).isEmpty();
        assertThat(jobService.processReminderJob("task-reminder-10-")).isEmpty();

        when(taskRepository.findByIdForDueNotification(10L)).thenReturn(Optional.empty());
        assertThat(jobService.processReminderJob("task-reminder-10-MINUTES_15")).isEmpty();

        User creator = user(1L, "UTC", "24H");
        when(taskRepository.findByIdForDueNotification(11L))
                .thenReturn(
                        Optional.of(
                                task(
                                        11L,
                                        creator,
                                        true,
                                        LocalDate.of(2027, 1, 10),
                                        LocalTime.of(15, 0))));
        assertThat(jobService.processReminderJob("task-reminder-11-MINUTES_15")).isEmpty();

        when(taskRepository.findByIdForDueNotification(12L))
                .thenReturn(
                        Optional.of(task(12L, creator, false, LocalDate.of(2027, 1, 10), null)));
        assertThat(jobService.processReminderJob("task-reminder-12-MINUTES_15")).isEmpty();

        Task valid = task(13L, creator, false, LocalDate.of(2027, 1, 10), LocalTime.of(15, 0));
        when(taskRepository.findByIdForDueNotification(13L)).thenReturn(Optional.of(valid));
        when(taskReminderRepository.existsByTaskIdAndOffset(13L, ReminderOffset.MINUTES_15))
                .thenReturn(false);
        assertThat(jobService.processReminderJob("task-reminder-13-MINUTES_15")).isEmpty();

        when(taskReminderRepository.existsByTaskIdAndOffset(13L, ReminderOffset.MINUTES_15))
                .thenReturn(true);
        when(recipientResolver.resolveRecipient(valid)).thenReturn(Optional.empty());
        assertThat(jobService.processReminderJob("task-reminder-13-MINUTES_15")).isEmpty();

        verify(notificationRepository, never()).saveAndFlush(any());
        verify(webPushDeliveryDispatcher, never()).dispatchAndCleanStale(any(), anyList(), any());
    }

    @Test
    @DisplayName("EC-13: no-op cuando now >= dueInstant (ejecución tardía post-vencimiento)")
    void noOpWhenNowIsAtOrAfterDueInstant() {
        User creator = user(1L, "UTC", "24H");
        Task dueNow = task(20L, creator, false, LocalDate.of(2027, 1, 10), LocalTime.of(14, 45));
        when(taskRepository.findByIdForDueNotification(20L)).thenReturn(Optional.of(dueNow));
        when(taskReminderRepository.existsByTaskIdAndOffset(20L, ReminderOffset.MINUTES_15))
                .thenReturn(true);
        when(recipientResolver.resolveRecipient(dueNow)).thenReturn(Optional.of(creator));

        assertThat(jobService.processReminderJob("task-reminder-20-MINUTES_15")).isEmpty();

        Task overdue = task(21L, creator, false, LocalDate.of(2027, 1, 10), LocalTime.of(14, 30));
        when(taskRepository.findByIdForDueNotification(21L)).thenReturn(Optional.of(overdue));
        when(taskReminderRepository.existsByTaskIdAndOffset(21L, ReminderOffset.MINUTES_15))
                .thenReturn(true);
        when(recipientResolver.resolveRecipient(overdue)).thenReturn(Optional.of(creator));

        assertThat(jobService.processReminderJob("task-reminder-21-MINUTES_15")).isEmpty();

        verify(notificationRepository, never()).saveAndFlush(any());
        verify(webPushDeliveryDispatcher, never()).dispatchAndCleanStale(any(), anyList(), any());
    }

    @Test
    @DisplayName("REM-REQ-17: reprograma cuando triggerAt > now + 1s sin persistir ni enviar push")
    void reschedulesWhenTriggerIsStillInTheFuture() {
        User creator = user(1L, "UTC", "24H");
        Task postponed = task(30L, creator, false, LocalDate.of(2027, 1, 10), LocalTime.of(18, 0));
        when(taskRepository.findByIdForDueNotification(30L)).thenReturn(Optional.of(postponed));
        when(taskReminderRepository.existsByTaskIdAndOffset(30L, ReminderOffset.MINUTES_15))
                .thenReturn(true);
        when(recipientResolver.resolveRecipient(postponed)).thenReturn(Optional.of(creator));

        Optional<Instant> rescheduled =
                jobService.processReminderJob("task-reminder-30-MINUTES_15");

        assertThat(rescheduled).contains(Instant.parse("2027-01-10T17:45:00Z"));
        verify(notificationRepository, never()).saveAndFlush(any());
        verify(webPushDeliveryDispatcher, never()).dispatchAndCleanStale(any(), anyList(), any());
    }

    @Test
    @DisplayName("REM-REQ-18: persiste TASK_REMINDER en TX1 y despacha Web Push fuera de TX")
    void persistsTaskReminderNotificationAndDispatchesPush() {
        User creator = user(1L, "UTC", "12H");
        Task dueSoon = task(40L, creator, false, LocalDate.of(2027, 1, 10), LocalTime.of(15, 0));
        when(taskRepository.findByIdForDueNotification(40L)).thenReturn(Optional.of(dueSoon));
        when(taskReminderRepository.existsByTaskIdAndOffset(40L, ReminderOffset.MINUTES_15))
                .thenReturn(true);
        when(recipientResolver.resolveRecipient(dueSoon)).thenReturn(Optional.of(creator));
        when(notificationRepository.saveAndFlush(any(Notification.class)))
                .thenAnswer(
                        inv -> {
                            Notification n = inv.getArgument(0);
                            n.setId(99L);
                            return n;
                        });
        PushSubscription sub =
                new PushSubscription(
                        creator, "https://push.example/1", "p256dh", "auth", FIXED_NOW);
        sub.setId(7L);
        when(pushSubscriptionRepository.findAllByUserId(1L)).thenReturn(List.of(sub));

        Optional<Instant> result = jobService.processReminderJob("task-reminder-40-MINUTES_15");

        assertThat(result).isEmpty();

        ArgumentCaptor<Notification> notifCaptor = ArgumentCaptor.forClass(Notification.class);
        verify(notificationRepository).saveAndFlush(notifCaptor.capture());
        assertThat(notifCaptor.getValue().getEventType())
                .isEqualTo(NotificationEventType.TASK_REMINDER);
        assertThat(notifCaptor.getValue().getContent())
                .isEqualTo(
                        "Recordatorio (15 minutos antes): la tarea \"Enviar reporte\" del grupo"
                                + " \"Trabajo\" vence el 10/01/2027 a las 3:00 PM.");

        ArgumentCaptor<WebPushPayload> payloadCaptor =
                ArgumentCaptor.forClass(WebPushPayload.class);
        verify(webPushDeliveryDispatcher)
                .dispatchAndCleanStale(payloadCaptor.capture(), anyList(), any(Instant.class));
        assertThat(payloadCaptor.getValue().eventType()).isEqualTo("TASK_REMINDER");
        assertThat(payloadCaptor.getValue().title()).isEqualTo("Recordatorio de tarea");
        assertThat(payloadCaptor.getValue().notificationId()).isEqualTo(99L);
    }
}
