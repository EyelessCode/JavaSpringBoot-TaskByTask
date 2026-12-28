package com.eyelesscode.task_by_task.task;

import com.eyelesscode.task_by_task.group.GroupAccessContext;
import com.eyelesscode.task_by_task.group.GroupAuthorizationService;
import com.eyelesscode.task_by_task.shared.error.BadRequestException;
import com.eyelesscode.task_by_task.shared.error.ResourceNotFoundException;
import com.eyelesscode.task_by_task.shared.notification.CollaborationNotificationPort;
import com.eyelesscode.task_by_task.shared.security.SecurityUtils;
import com.eyelesscode.task_by_task.shared.time.DateTimeProvider;
import com.eyelesscode.task_by_task.task.dto.AddTaskReminderRequest;
import com.eyelesscode.task_by_task.task.dto.ReminderResponse;
import com.eyelesscode.task_by_task.task.dto.ReplaceTaskRemindersRequest;
import com.eyelesscode.task_by_task.user.User;
import com.eyelesscode.task_by_task.user.UserRepository;
import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Application service for managing pre-due task reminders ({@code RF-20}) with closed-role
 * authorization ({@code RF-09}), assignee-timezone scheduling ({@code ASN-REQ-03}), and
 * collaborative {@code TASK_UPDATED} notifications ({@code COL-REQ-02}).
 */
@Service
public class TaskReminderService {

    static final String REQUIRES_DUE_DATE_AND_TIME_MESSAGE =
            "Los recordatorios previos requieren que la tarea tenga fecha y hora de vencimiento.";
    static final String PAST_TRIGGER_MESSAGE =
            "No se puede configurar un recordatorio cuya hora de disparo ya pasó.";

    private final TaskRepository taskRepository;
    private final TaskReminderRepository taskReminderRepository;
    private final TaskReminderSchedulePort taskReminderSchedulePort;
    private final GroupAuthorizationService groupAuthorizationService;
    private final CollaborationNotificationPort collaborationNotificationPort;
    private final UserRepository userRepository;
    private final DateTimeProvider dateTimeProvider;

    public TaskReminderService(
            TaskRepository taskRepository,
            TaskReminderRepository taskReminderRepository,
            TaskReminderSchedulePort taskReminderSchedulePort,
            GroupAuthorizationService groupAuthorizationService,
            CollaborationNotificationPort collaborationNotificationPort,
            UserRepository userRepository,
            DateTimeProvider dateTimeProvider) {
        this.taskRepository = taskRepository;
        this.taskReminderRepository = taskReminderRepository;
        this.taskReminderSchedulePort = taskReminderSchedulePort;
        this.groupAuthorizationService = groupAuthorizationService;
        this.collaborationNotificationPort = collaborationNotificationPort;
        this.userRepository = userRepository;
        this.dateTimeProvider = dateTimeProvider;
    }

    public record AddReminderResult(ReminderResponse response, boolean created) {}

    @Transactional(readOnly = true)
    public List<ReminderResponse> listReminders(Long taskId) {
        Long userId = SecurityUtils.getCurrentUserId();
        Task task = loadTask(taskId);
        groupAuthorizationService.requireMember(task.getGroup().getId(), userId);
        if (task.getDueDate() == null || task.getDueTime() == null) {
            return List.of();
        }
        ZoneId viewerZone = loadUserZone(userId);
        return taskReminderRepository.findByTaskId(taskId).stream()
                .sorted(Comparator.comparingInt(r -> r.getOffset().sortOrder()))
                .map(
                        r ->
                                TaskReminderMapper.toResponse(
                                        r, task.getDueDate(), task.getDueTime(), viewerZone))
                .toList();
    }

    @Transactional
    public AddReminderResult addReminder(Long taskId, AddTaskReminderRequest request) {
        Long userId = SecurityUtils.getCurrentUserId();
        Task task = loadTaskForUpdate(taskId);
        GroupAccessContext ctx =
                groupAuthorizationService.requireManagerOrCreator(task.getGroup().getId(), userId);
        requireDueDateAndTime(task);

        User actor =
                userRepository
                        .findById(userId)
                        .orElseThrow(() -> new ResourceNotFoundException("Usuario no encontrado"));
        ZoneId actorZone = dateTimeProvider.parseZoneId(actor.getTimezone());
        ReminderOffset offset = request.offset();

        Optional<TaskReminder> existing =
                taskReminderRepository.findByTaskIdAndOffset(taskId, offset);
        if (existing.isPresent()) {
            return new AddReminderResult(
                    TaskReminderMapper.toResponse(
                            existing.get(), task.getDueDate(), task.getDueTime(), actorZone),
                    false);
        }

        Instant now = dateTimeProvider.now().truncatedTo(ChronoUnit.MICROS);
        Instant actorTriggerAt =
                offset.calculateTriggerInstant(task.getDueDate(), task.getDueTime(), actorZone);
        if (!actorTriggerAt.isAfter(now)) {
            throw new BadRequestException(PAST_TRIGGER_MESSAGE);
        }

        TaskReminder saved =
                taskReminderRepository.saveAndFlush(new TaskReminder(task, offset, now));
        scheduleReminderIfRecipientExists(task, ctx.isShared(), offset, now);
        notifyTaskUpdatedIfOther(task, userId, actor.getDisplayName());

        return new AddReminderResult(
                TaskReminderMapper.toResponse(
                        saved, task.getDueDate(), task.getDueTime(), actorZone),
                true);
    }

    @Transactional
    public List<ReminderResponse> replaceReminders(
            Long taskId, ReplaceTaskRemindersRequest request) {
        Long userId = SecurityUtils.getCurrentUserId();
        Task task = loadTaskForUpdate(taskId);
        GroupAccessContext ctx =
                groupAuthorizationService.requireManagerOrCreator(task.getGroup().getId(), userId);

        User actor =
                userRepository
                        .findById(userId)
                        .orElseThrow(() -> new ResourceNotFoundException("Usuario no encontrado"));
        ZoneId actorZone = dateTimeProvider.parseZoneId(actor.getTimezone());

        Set<ReminderOffset> requestedOffsets = new LinkedHashSet<>(request.offsets());
        if (requestedOffsets.isEmpty()) {
            List<TaskReminder> existing = taskReminderRepository.findByTaskId(taskId);
            taskReminderSchedulePort.cancelAllForTask(taskId);
            taskReminderRepository.deleteByTaskId(taskId);
            if (!existing.isEmpty()) {
                notifyTaskUpdatedIfOther(task, userId, actor.getDisplayName());
            }
            return List.of();
        }

        requireDueDateAndTime(task);
        Instant now = dateTimeProvider.now().truncatedTo(ChronoUnit.MICROS);

        List<TaskReminder> existingReminders = taskReminderRepository.findByTaskId(taskId);
        Map<ReminderOffset, TaskReminder> existingByOffset = new LinkedHashMap<>();
        for (TaskReminder reminder : existingReminders) {
            existingByOffset.put(reminder.getOffset(), reminder);
        }

        List<ReminderOffset> offsetsToAdd =
                requestedOffsets.stream()
                        .filter(offset -> !existingByOffset.containsKey(offset))
                        .sorted(Comparator.comparingInt(ReminderOffset::sortOrder))
                        .toList();

        for (ReminderOffset offset : offsetsToAdd) {
            Instant triggerAt =
                    offset.calculateTriggerInstant(task.getDueDate(), task.getDueTime(), actorZone);
            if (!triggerAt.isAfter(now)) {
                throw new BadRequestException(PAST_TRIGGER_MESSAGE);
            }
        }

        List<TaskReminder> toRemove =
                existingReminders.stream()
                        .filter(r -> !requestedOffsets.contains(r.getOffset()))
                        .toList();
        for (TaskReminder reminder : toRemove) {
            taskReminderSchedulePort.cancel(taskId, reminder.getOffset());
        }
        if (!toRemove.isEmpty()) {
            taskReminderRepository.deleteAllInBatch(toRemove);
            taskReminderRepository.flush();
        }

        List<TaskReminder> finalReminders = new ArrayList<>();
        for (TaskReminder reminder : existingReminders) {
            if (requestedOffsets.contains(reminder.getOffset())) {
                finalReminders.add(reminder);
            }
        }

        if (!offsetsToAdd.isEmpty()) {
            List<TaskReminder> newEntities =
                    offsetsToAdd.stream()
                            .map(offset -> new TaskReminder(task, offset, now))
                            .toList();
            List<TaskReminder> saved = taskReminderRepository.saveAllAndFlush(newEntities);
            finalReminders.addAll(saved);
            for (ReminderOffset offset : offsetsToAdd) {
                scheduleReminderIfRecipientExists(task, ctx.isShared(), offset, now);
            }
        }

        if (!toRemove.isEmpty() || !offsetsToAdd.isEmpty()) {
            notifyTaskUpdatedIfOther(task, userId, actor.getDisplayName());
        }

        return finalReminders.stream()
                .sorted(Comparator.comparingInt(r -> r.getOffset().sortOrder()))
                .map(
                        r ->
                                TaskReminderMapper.toResponse(
                                        r, task.getDueDate(), task.getDueTime(), actorZone))
                .toList();
    }

    @Transactional
    public void deleteReminder(Long taskId, ReminderOffset offset) {
        Long userId = SecurityUtils.getCurrentUserId();
        Task task = loadTaskForUpdate(taskId);
        groupAuthorizationService.requireManagerOrCreator(task.getGroup().getId(), userId);

        TaskReminder reminder =
                taskReminderRepository
                        .findByTaskIdAndOffset(taskId, offset)
                        .orElseThrow(
                                () -> new ResourceNotFoundException("Recordatorio no encontrado"));

        taskReminderSchedulePort.cancel(taskId, offset);
        taskReminderRepository.delete(reminder);
        taskReminderRepository.flush();

        if (task.getAssignedUser() != null && !task.getAssignedUser().getId().equals(userId)) {
            String actorName =
                    userRepository.findById(userId).map(User::getDisplayName).orElse("Un miembro");
            notifyTaskUpdatedIfOther(task, userId, actorName);
        }
    }

    private void scheduleReminderIfRecipientExists(
            Task task, boolean isSharedGroup, ReminderOffset offset, Instant now) {
        if (task.isCompleted()) {
            return;
        }
        ZoneId recipientZone;
        if (isSharedGroup) {
            if (task.getAssignedUser() == null) {
                return;
            }
            recipientZone = dateTimeProvider.parseZoneId(task.getAssignedUser().getTimezone());
        } else {
            recipientZone =
                    dateTimeProvider.parseZoneId(task.getGroup().getCreator().getTimezone());
        }
        Instant triggerAt =
                offset.calculateTriggerInstant(task.getDueDate(), task.getDueTime(), recipientZone);
        if (triggerAt.isAfter(now)) {
            taskReminderSchedulePort.scheduleOrReschedule(task.getId(), offset, triggerAt);
        }
    }

    private void notifyTaskUpdatedIfOther(Task task, Long actorId, String actorName) {
        if (task.getAssignedUser() == null || task.getAssignedUser().getId().equals(actorId)) {
            return;
        }
        collaborationNotificationPort.notifyTaskUpdated(
                task.getAssignedUser().getId(),
                task.getGroup().getId(),
                task.getId(),
                actorName,
                task.getTitle(),
                task.getGroup().getName());
    }

    private void requireDueDateAndTime(Task task) {
        if (task.getDueDate() == null || task.getDueTime() == null) {
            throw new BadRequestException(REQUIRES_DUE_DATE_AND_TIME_MESSAGE);
        }
    }

    private ZoneId loadUserZone(Long userId) {
        User user =
                userRepository
                        .findById(userId)
                        .orElseThrow(() -> new ResourceNotFoundException("Usuario no encontrado"));
        return dateTimeProvider.parseZoneId(user.getTimezone());
    }

    private Task loadTask(Long taskId) {
        return taskRepository
                .findByIdWithGroupAndCreator(taskId)
                .orElseThrow(() -> new ResourceNotFoundException("Tarea no encontrada"));
    }

    private Task loadTaskForUpdate(Long taskId) {
        return taskRepository
                .findByIdForUpdate(taskId)
                .orElseThrow(() -> new ResourceNotFoundException("Tarea no encontrada"));
    }
}
