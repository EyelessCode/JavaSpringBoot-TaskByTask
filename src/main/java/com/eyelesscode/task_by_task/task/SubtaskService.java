package com.eyelesscode.task_by_task.task;

import com.eyelesscode.task_by_task.shared.error.ResourceConflictException;
import com.eyelesscode.task_by_task.shared.error.ResourceNotFoundException;
import com.eyelesscode.task_by_task.shared.security.SecurityUtils;
import com.eyelesscode.task_by_task.shared.time.DateTimeProvider;
import com.eyelesscode.task_by_task.task.dto.CreateSubtaskRequest;
import com.eyelesscode.task_by_task.task.dto.SubtaskResponse;
import com.eyelesscode.task_by_task.task.dto.UpdateSubtaskCompletionRequest;
import com.eyelesscode.task_by_task.task.dto.UpdateSubtaskRequest;
import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Application service for single-level subtask CRUD and bidirectional parent-task completion
 * synchronization (RF-18).
 */
@Service
public class SubtaskService {

    private final TaskRepository taskRepository;
    private final SubtaskRepository subtaskRepository;
    private final TaskScheduleSyncService taskScheduleSyncService;
    private final DateTimeProvider dateTimeProvider;

    public SubtaskService(
            TaskRepository taskRepository,
            SubtaskRepository subtaskRepository,
            TaskScheduleSyncService taskScheduleSyncService,
            DateTimeProvider dateTimeProvider) {
        this.taskRepository = taskRepository;
        this.subtaskRepository = subtaskRepository;
        this.taskScheduleSyncService = taskScheduleSyncService;
        this.dateTimeProvider = dateTimeProvider;
    }

    @Transactional(readOnly = true)
    public List<SubtaskResponse> listSubtasks(Long taskId) {
        Long userId = SecurityUtils.getCurrentUserId();
        loadOwnedTask(taskId, userId);
        return subtaskRepository.findByTaskIdOrderByCreatedAtAscIdAsc(taskId).stream()
                .map(SubtaskMapper::toResponse)
                .toList();
    }

    @Transactional
    public SubtaskResponse createSubtask(Long taskId, CreateSubtaskRequest request) {
        Long userId = SecurityUtils.getCurrentUserId();
        Task task = loadOwnedTaskForUpdate(taskId, userId);

        if (subtaskRepository.countByTaskId(taskId) >= SubtaskTitleRules.MAX_SUBTASKS_PER_TASK) {
            throw new ResourceConflictException(SubtaskTitleRules.MAX_COUNT_MESSAGE);
        }

        Instant now = dateTimeProvider.now().truncatedTo(ChronoUnit.MICROS);
        Subtask saved =
                subtaskRepository.saveAndFlush(new Subtask(task, request.title(), false, now, now));

        if (task.isCompleted()) {
            reopenParentTask(task, now);
        }

        return SubtaskMapper.toResponse(saved);
    }

    @Transactional
    public SubtaskResponse updateSubtaskTitle(
            Long taskId, Long subtaskId, UpdateSubtaskRequest request) {
        Long userId = SecurityUtils.getCurrentUserId();
        loadOwnedTaskForUpdate(taskId, userId);
        Subtask subtask = loadOwnedSubtaskForTask(taskId, subtaskId, userId);

        Instant now = dateTimeProvider.now().truncatedTo(ChronoUnit.MICROS);
        subtask.setTitle(request.title());
        subtask.setUpdatedAt(now);
        subtaskRepository.saveAndFlush(subtask);

        return SubtaskMapper.toResponse(subtask);
    }

    @Transactional
    public SubtaskResponse updateSubtaskCompletion(
            Long taskId, Long subtaskId, UpdateSubtaskCompletionRequest request) {
        Long userId = SecurityUtils.getCurrentUserId();
        Task task = loadOwnedTaskForUpdate(taskId, userId);
        Subtask subtask = loadOwnedSubtaskForTask(taskId, subtaskId, userId);

        boolean targetCompleted = request.completed();
        if (targetCompleted == subtask.isCompleted()) {
            return SubtaskMapper.toResponse(subtask);
        }

        Instant now = dateTimeProvider.now().truncatedTo(ChronoUnit.MICROS);
        subtask.setCompleted(targetCompleted);
        subtask.setUpdatedAt(now);
        subtaskRepository.saveAndFlush(subtask);

        if (targetCompleted) {
            if (!task.isCompleted()
                    && subtaskRepository.countByTaskIdAndCompletedFalse(taskId) == 0) {
                completeParentTask(task, now);
            }
        } else if (task.isCompleted()) {
            reopenParentTask(task, now);
        }

        return SubtaskMapper.toResponse(subtask);
    }

    @Transactional
    public void deleteSubtask(Long taskId, Long subtaskId) {
        Long userId = SecurityUtils.getCurrentUserId();
        Task task = loadOwnedTaskForUpdate(taskId, userId);
        Subtask subtask = loadOwnedSubtaskForTask(taskId, subtaskId, userId);

        subtaskRepository.delete(subtask);
        subtaskRepository.flush();

        long remaining = subtaskRepository.countByTaskId(taskId);
        if (remaining > 0
                && subtaskRepository.countByTaskIdAndCompletedFalse(taskId) == 0
                && !task.isCompleted()) {
            Instant now = dateTimeProvider.now().truncatedTo(ChronoUnit.MICROS);
            completeParentTask(task, now);
        }
    }

    private void completeParentTask(Task task, Instant now) {
        task.setCompleted(true);
        task.setCompletedAt(now);
        task.setUpdatedAt(now);
        taskRepository.saveAndFlush(task);
        taskScheduleSyncService.cancelAllJobsForTask(task.getId());
    }

    private void reopenParentTask(Task task, Instant now) {
        task.setCompleted(false);
        task.setCompletedAt(null);
        task.setUpdatedAt(now);
        taskRepository.saveAndFlush(task);
        ZoneId userZone = dateTimeProvider.parseZoneId(task.getGroup().getCreator().getTimezone());
        taskScheduleSyncService.syncDueAndReminders(task, userZone, now);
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

    private Subtask loadOwnedSubtaskForTask(Long taskId, Long subtaskId, Long userId) {
        Subtask subtask =
                subtaskRepository
                        .findByIdWithTaskGroupAndCreator(subtaskId)
                        .orElseThrow(() -> new ResourceNotFoundException("Subtarea no encontrada"));
        if (!subtask.getTask().getGroup().getCreator().getId().equals(userId)) {
            throw new AccessDeniedException("No tiene permisos para realizar esta acción");
        }
        if (!subtask.getTask().getId().equals(taskId)) {
            throw new ResourceNotFoundException("Subtarea no encontrada");
        }
        return subtask;
    }
}
