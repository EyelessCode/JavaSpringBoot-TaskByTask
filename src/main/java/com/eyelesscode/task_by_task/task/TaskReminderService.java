package com.eyelesscode.task_by_task.task;

import com.eyelesscode.task_by_task.shared.error.BadRequestException;
import com.eyelesscode.task_by_task.shared.error.ResourceNotFoundException;
import com.eyelesscode.task_by_task.shared.security.SecurityUtils;
import com.eyelesscode.task_by_task.shared.time.DateTimeProvider;
import com.eyelesscode.task_by_task.task.dto.AddTaskReminderRequest;
import com.eyelesscode.task_by_task.task.dto.ReminderResponse;
import com.eyelesscode.task_by_task.task.dto.ReplaceTaskRemindersRequest;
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
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Application service for managing pre-due task reminders (RF-20). */
@Service
public class TaskReminderService {

    static final String REQUIRES_DUE_DATE_AND_TIME_MESSAGE =
            "Los recordatorios previos requieren que la tarea tenga fecha y hora de vencimiento.";
    static final String PAST_TRIGGER_MESSAGE =
            "No se puede configurar un recordatorio cuya hora de disparo ya pasó.";

    private final TaskRepository taskRepository;
    private final TaskReminderRepository taskReminderRepository;
    private final TaskReminderSchedulePort taskReminderSchedulePort;
    private final DateTimeProvider dateTimeProvider;

    public TaskReminderService(
            TaskRepository taskRepository,
            TaskReminderRepository taskReminderRepository,
            TaskReminderSchedulePort taskReminderSchedulePort,
            DateTimeProvider dateTimeProvider) {
        this.taskRepository = taskRepository;
        this.taskReminderRepository = taskReminderRepository;
        this.taskReminderSchedulePort = taskReminderSchedulePort;
        this.dateTimeProvider = dateTimeProvider;
    }

    public record AddReminderResult(ReminderResponse response, boolean created) {}

    @Transactional(readOnly = true)
    public List<ReminderResponse> listReminders(Long taskId) {
        Long userId = SecurityUtils.getCurrentUserId();
        Task task = loadOwnedTask(taskId, userId);
        if (task.getDueDate() == null || task.getDueTime() == null) {
            return List.of();
        }
        ZoneId userZone = dateTimeProvider.parseZoneId(task.getGroup().getCreator().getTimezone());
        return taskReminderRepository.findByTaskId(taskId).stream()
                .sorted(Comparator.comparingInt(r -> r.getOffset().sortOrder()))
                .map(
                        r ->
                                TaskReminderMapper.toResponse(
                                        r, task.getDueDate(), task.getDueTime(), userZone))
                .toList();
    }

    @Transactional
    public AddReminderResult addReminder(Long taskId, AddTaskReminderRequest request) {
        Long userId = SecurityUtils.getCurrentUserId();
        Task task = loadOwnedTaskForUpdate(taskId, userId);
        requireDueDateAndTime(task);

        ZoneId userZone = dateTimeProvider.parseZoneId(task.getGroup().getCreator().getTimezone());
        ReminderOffset offset = request.offset();

        Optional<TaskReminder> existing =
                taskReminderRepository.findByTaskIdAndOffset(taskId, offset);
        if (existing.isPresent()) {
            return new AddReminderResult(
                    TaskReminderMapper.toResponse(
                            existing.get(), task.getDueDate(), task.getDueTime(), userZone),
                    false);
        }

        Instant now = dateTimeProvider.now().truncatedTo(ChronoUnit.MICROS);
        Instant triggerAt =
                offset.calculateTriggerInstant(task.getDueDate(), task.getDueTime(), userZone);
        if (!triggerAt.isAfter(now)) {
            throw new BadRequestException(PAST_TRIGGER_MESSAGE);
        }

        TaskReminder saved =
                taskReminderRepository.saveAndFlush(new TaskReminder(task, offset, now));
        if (!task.isCompleted()) {
            taskReminderSchedulePort.scheduleOrReschedule(taskId, offset, triggerAt);
        }

        return new AddReminderResult(
                TaskReminderMapper.toResponse(
                        saved, task.getDueDate(), task.getDueTime(), userZone),
                true);
    }

    @Transactional
    public List<ReminderResponse> replaceReminders(
            Long taskId, ReplaceTaskRemindersRequest request) {
        Long userId = SecurityUtils.getCurrentUserId();
        Task task = loadOwnedTaskForUpdate(taskId, userId);

        Set<ReminderOffset> requestedOffsets = new LinkedHashSet<>(request.offsets());
        if (requestedOffsets.isEmpty()) {
            taskReminderSchedulePort.cancelAllForTask(taskId);
            taskReminderRepository.deleteByTaskId(taskId);
            return List.of();
        }

        requireDueDateAndTime(task);
        ZoneId userZone = dateTimeProvider.parseZoneId(task.getGroup().getCreator().getTimezone());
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

        // Validate only newly added offsets before mutating anything (EC-09 preserves existing
        // past reminders).
        Map<ReminderOffset, Instant> triggerByNewOffset = new LinkedHashMap<>();
        for (ReminderOffset offset : offsetsToAdd) {
            Instant triggerAt =
                    offset.calculateTriggerInstant(task.getDueDate(), task.getDueTime(), userZone);
            if (!triggerAt.isAfter(now)) {
                throw new BadRequestException(PAST_TRIGGER_MESSAGE);
            }
            triggerByNewOffset.put(offset, triggerAt);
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
            if (!task.isCompleted()) {
                for (ReminderOffset offset : offsetsToAdd) {
                    taskReminderSchedulePort.scheduleOrReschedule(
                            taskId, offset, triggerByNewOffset.get(offset));
                }
            }
        }

        return finalReminders.stream()
                .sorted(Comparator.comparingInt(r -> r.getOffset().sortOrder()))
                .map(
                        r ->
                                TaskReminderMapper.toResponse(
                                        r, task.getDueDate(), task.getDueTime(), userZone))
                .toList();
    }

    @Transactional
    public void deleteReminder(Long taskId, ReminderOffset offset) {
        Long userId = SecurityUtils.getCurrentUserId();
        loadOwnedTaskForUpdate(taskId, userId);

        TaskReminder reminder =
                taskReminderRepository
                        .findByTaskIdAndOffset(taskId, offset)
                        .orElseThrow(
                                () -> new ResourceNotFoundException("Recordatorio no encontrado"));

        taskReminderSchedulePort.cancel(taskId, offset);
        taskReminderRepository.delete(reminder);
        taskReminderRepository.flush();
    }

    private void requireDueDateAndTime(Task task) {
        if (task.getDueDate() == null || task.getDueTime() == null) {
            throw new BadRequestException(REQUIRES_DUE_DATE_AND_TIME_MESSAGE);
        }
    }

    private Task loadOwnedTask(Long taskId, Long userId) {
        Task task =
                taskRepository
                        .findByIdWithGroupAndCreator(taskId)
                        .orElseThrow(() -> new ResourceNotFoundException("Tarea no encontrada"));
        if (!task.getGroup().getCreator().getId().equals(userId)) {
            throw new AccessDeniedException("No tiene permisos para realizar esta acción");
        }
        return task;
    }

    private Task loadOwnedTaskForUpdate(Long taskId, Long userId) {
        Task task =
                taskRepository
                        .findByIdForUpdate(taskId)
                        .orElseThrow(() -> new ResourceNotFoundException("Tarea no encontrada"));
        if (!task.getGroup().getCreator().getId().equals(userId)) {
            throw new AccessDeniedException("No tiene permisos para realizar esta acción");
        }
        return task;
    }
}
