package com.eyelesscode.task_by_task.task;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.eyelesscode.task_by_task.shared.time.DateTimeProvider;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class TaskScheduleSyncServiceTest {

    private static final ZoneId ZONE = ZoneId.of("America/Bogota");
    private static final Instant NOW = Instant.parse("2027-03-10T15:00:00Z"); // 10:00 Bogota
    private static final Long TASK_ID = 42L;

    @Mock private TaskDueSchedulePort taskDueSchedulePort;
    @Mock private TaskReminderSchedulePort taskReminderSchedulePort;
    @Mock private TaskReminderRepository taskReminderRepository;

    private TaskScheduleSyncService service;

    @BeforeEach
    void setUp() {
        DateTimeProvider dateTimeProvider = new DateTimeProvider(Clock.fixed(NOW, ZoneOffset.UTC));
        service =
                new TaskScheduleSyncService(
                        taskDueSchedulePort,
                        taskReminderSchedulePort,
                        taskReminderRepository,
                        dateTimeProvider);
    }

    private static Task task(boolean completed, LocalDate dueDate, LocalTime dueTime) {
        Task task =
                new Task(
                        null,
                        null,
                        "Tarea",
                        null,
                        completed,
                        completed ? NOW : null,
                        dueDate,
                        dueTime,
                        NOW,
                        NOW);
        task.setId(TASK_ID);
        return task;
    }

    @Test
    @DisplayName("Tarea completada: cancela vencimiento y todos los recordatorios sin borrarlos")
    void shouldCancelEverythingWhenTaskIsCompleted() {
        Task task = task(true, LocalDate.of(2027, 3, 11), LocalTime.of(18, 0));

        service.syncDueAndReminders(task, ZONE, NOW);

        verify(taskDueSchedulePort).cancel(TASK_ID);
        verify(taskReminderSchedulePort).cancelAllForTask(TASK_ID);
        verify(taskReminderSchedulePort, never()).scheduleOrReschedule(anyLong(), any(), any());
        verify(taskReminderRepository, never()).deleteByTaskId(anyLong());
    }

    @Test
    @DisplayName(
            "REM-REQ-10: tarea sin fecha cancela vencimiento, recordatorios y depura"
                    + " task_reminders")
    void shouldPurgeRemindersWhenTaskHasNoDueDate() {
        Task task = task(false, null, null);

        service.syncDueAndReminders(task, ZONE, NOW);

        verify(taskDueSchedulePort).cancel(TASK_ID);
        verify(taskReminderSchedulePort).cancelAllForTask(TASK_ID);
        verify(taskReminderRepository).deleteByTaskId(TASK_ID);
        verify(taskDueSchedulePort, never()).scheduleOrReschedule(anyLong(), any());
    }

    @Test
    @DisplayName(
            "TSK-REQ-11 + REM-REQ-10: tarea solo-fecha hoy post-09:00 programa vencimiento ahora y"
                    + " depura recordatorios")
    void shouldScheduleDueNowAndPurgeRemindersForDateOnlyTodayAfterNineAm() {
        Task task = task(false, LocalDate.of(2027, 3, 10), null);

        service.syncDueAndReminders(task, ZONE, NOW);

        verify(taskDueSchedulePort).scheduleOrReschedule(TASK_ID, NOW);
        verify(taskReminderSchedulePort).cancelAllForTask(TASK_ID);
        verify(taskReminderRepository).deleteByTaskId(TASK_ID);
    }

    @Test
    @DisplayName("Tarea solo-fecha futura programa vencimiento a las 09:00 locales")
    void shouldScheduleDueAtNineAmForFutureDateOnly() {
        Task task = task(false, LocalDate.of(2027, 3, 12), null);

        service.syncDueAndReminders(task, ZONE, NOW);

        verify(taskDueSchedulePort)
                .scheduleOrReschedule(
                        TASK_ID,
                        ZonedDateTime.of(LocalDate.of(2027, 3, 12), LocalTime.of(9, 0), ZONE)
                                .toInstant());
    }

    @Test
    @DisplayName("Tarea vencida (born overdue) cancela el job de vencimiento")
    void shouldCancelDueJobWhenTaskIsOverdue() {
        Task task = task(false, LocalDate.of(2027, 3, 9), LocalTime.of(8, 0));
        when(taskReminderRepository.findByTaskId(TASK_ID)).thenReturn(List.of());

        service.syncDueAndReminders(task, ZONE, NOW);

        verify(taskDueSchedulePort).cancel(TASK_ID);
        verify(taskDueSchedulePort, never()).scheduleOrReschedule(anyLong(), any());
    }

    @Test
    @DisplayName(
            "REM-REQ-11: tarea pendiente con fecha+hora programa recordatorios futuros y cancela"
                    + " los pasados")
    void shouldScheduleFutureRemindersAndCancelPastOnes() {
        LocalDate dueDate = LocalDate.of(2027, 3, 10);
        LocalTime dueTime = LocalTime.of(12, 0); // 17:00Z; now 15:00Z
        Task task = task(false, dueDate, dueTime);
        when(taskReminderRepository.findByTaskId(TASK_ID))
                .thenReturn(
                        List.of(
                                new TaskReminder(task, ReminderOffset.MINUTES_15, NOW),
                                new TaskReminder(task, ReminderOffset.HOURS_1, NOW),
                                new TaskReminder(task, ReminderOffset.HOURS_6, NOW),
                                new TaskReminder(task, ReminderOffset.DAYS_1, NOW)));

        service.syncDueAndReminders(task, ZONE, NOW);

        Instant dueInstant = ZonedDateTime.of(dueDate, dueTime, ZONE).toInstant();
        verify(taskDueSchedulePort).scheduleOrReschedule(TASK_ID, dueInstant);
        verify(taskReminderSchedulePort)
                .scheduleOrReschedule(
                        TASK_ID,
                        ReminderOffset.MINUTES_15,
                        ReminderOffset.MINUTES_15.calculateTriggerInstant(dueDate, dueTime, ZONE));
        verify(taskReminderSchedulePort)
                .scheduleOrReschedule(
                        TASK_ID,
                        ReminderOffset.HOURS_1,
                        ReminderOffset.HOURS_1.calculateTriggerInstant(dueDate, dueTime, ZONE));
        verify(taskReminderSchedulePort).cancel(TASK_ID, ReminderOffset.HOURS_6);
        verify(taskReminderSchedulePort).cancel(TASK_ID, ReminderOffset.DAYS_1);
        verify(taskReminderSchedulePort, never()).cancelAllForTask(anyLong());
        verify(taskReminderRepository, never()).deleteByTaskId(anyLong());
    }

    @Test
    @DisplayName("Un recordatorio cuyo disparo es exactamente ahora se cancela (no es futuro)")
    void shouldCancelReminderTriggeringExactlyNow() {
        LocalDate dueDate = LocalDate.of(2027, 3, 10);
        LocalTime dueTime = LocalTime.of(10, 15); // 15:15Z -> MINUTES_15 = 15:00Z = NOW
        Task task = task(false, dueDate, dueTime);
        when(taskReminderRepository.findByTaskId(TASK_ID))
                .thenReturn(List.of(new TaskReminder(task, ReminderOffset.MINUTES_15, NOW)));

        service.syncDueAndReminders(task, ZONE, NOW);

        verify(taskReminderSchedulePort).cancel(TASK_ID, ReminderOffset.MINUTES_15);
        verify(taskReminderSchedulePort, never()).scheduleOrReschedule(anyLong(), any(), any());
    }

    @Test
    @DisplayName(
            "REM-REQ-10: tarea completada sin fecha u hora cancela jobs y depura task_reminders")
    void shouldPurgeRemindersWhenCompletedTaskLacksDueDateOrDueTime() {
        service.syncDueAndReminders(task(true, null, null), ZONE, NOW);
        verify(taskDueSchedulePort).cancel(TASK_ID);
        verify(taskReminderSchedulePort).cancelAllForTask(TASK_ID);
        verify(taskReminderRepository).deleteByTaskId(TASK_ID);

        service.syncDueAndReminders(task(true, LocalDate.of(2027, 3, 11), null), ZONE, NOW);
        verify(taskDueSchedulePort, org.mockito.Mockito.times(2)).cancel(TASK_ID);
        verify(taskReminderSchedulePort, org.mockito.Mockito.times(2)).cancelAllForTask(TASK_ID);
        verify(taskReminderRepository, org.mockito.Mockito.times(2)).deleteByTaskId(TASK_ID);
    }

    @Test
    @DisplayName("cancelAllJobsForTask cancela vencimiento y todos los recordatorios")
    void shouldCancelAllJobsForTask() {
        service.cancelAllJobsForTask(TASK_ID);

        InOrder order = inOrder(taskDueSchedulePort, taskReminderSchedulePort);
        order.verify(taskDueSchedulePort).cancel(TASK_ID);
        order.verify(taskReminderSchedulePort).cancelAllForTask(TASK_ID);
        verifyNoInteractions(taskReminderRepository);
    }

    @Test
    @DisplayName("instanceId de recordatorio sigue el formato task-reminder-{taskId}-{offset}")
    void shouldBuildReminderInstanceId() {
        org.assertj.core.api.Assertions.assertThat(
                        TaskReminderSchedulePort.instanceId(42L, ReminderOffset.DAYS_1))
                .isEqualTo("task-reminder-42-DAYS_1");
        org.assertj.core.api.Assertions.assertThat(TaskReminderSchedulePort.TASK_NAME)
                .isEqualTo("task-reminder-notification");
    }
}
