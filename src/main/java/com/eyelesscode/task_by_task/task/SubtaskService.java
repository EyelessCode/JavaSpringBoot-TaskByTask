package com.eyelesscode.task_by_task.task;

import com.eyelesscode.task_by_task.group.GroupAccessContext;
import com.eyelesscode.task_by_task.group.GroupAuthorizationService;
import com.eyelesscode.task_by_task.shared.error.ResourceConflictException;
import com.eyelesscode.task_by_task.shared.error.ResourceNotFoundException;
import com.eyelesscode.task_by_task.shared.notification.CollaborationNotificationPort;
import com.eyelesscode.task_by_task.shared.security.SecurityUtils;
import com.eyelesscode.task_by_task.shared.time.DateTimeProvider;
import com.eyelesscode.task_by_task.task.dto.CreateSubtaskRequest;
import com.eyelesscode.task_by_task.task.dto.SubtaskResponse;
import com.eyelesscode.task_by_task.task.dto.UpdateSubtaskCompletionRequest;
import com.eyelesscode.task_by_task.task.dto.UpdateSubtaskRequest;
import com.eyelesscode.task_by_task.user.User;
import com.eyelesscode.task_by_task.user.UserRepository;
import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Application service for single-level subtask CRUD, closed-role authorization ({@code RF-09}),
 * bidirectional parent-task completion sync ({@code RF-18}), and collaborative notifications
 * ({@code COL-REQ-02}).
 */
@Service
public class SubtaskService {

    private final TaskRepository taskRepository;
    private final SubtaskRepository subtaskRepository;
    private final GroupAuthorizationService groupAuthorizationService;
    private final CollaborationNotificationPort collaborationNotificationPort;
    private final UserRepository userRepository;
    private final TaskScheduleSyncService taskScheduleSyncService;
    private final DateTimeProvider dateTimeProvider;

    public SubtaskService(
            TaskRepository taskRepository,
            SubtaskRepository subtaskRepository,
            GroupAuthorizationService groupAuthorizationService,
            CollaborationNotificationPort collaborationNotificationPort,
            UserRepository userRepository,
            TaskScheduleSyncService taskScheduleSyncService,
            DateTimeProvider dateTimeProvider) {
        this.taskRepository = taskRepository;
        this.subtaskRepository = subtaskRepository;
        this.groupAuthorizationService = groupAuthorizationService;
        this.collaborationNotificationPort = collaborationNotificationPort;
        this.userRepository = userRepository;
        this.taskScheduleSyncService = taskScheduleSyncService;
        this.dateTimeProvider = dateTimeProvider;
    }

    @Transactional(readOnly = true)
    public List<SubtaskResponse> listSubtasks(Long taskId) {
        Long userId = SecurityUtils.getCurrentUserId();
        Task task = loadTask(taskId);
        groupAuthorizationService.requireMember(task.getGroup().getId(), userId);
        return subtaskRepository.findByTaskIdOrderByCreatedAtAscIdAsc(taskId).stream()
                .map(SubtaskMapper::toResponse)
                .toList();
    }

    @Transactional
    public SubtaskResponse createSubtask(Long taskId, CreateSubtaskRequest request) {
        Long userId = SecurityUtils.getCurrentUserId();
        Task task = loadTaskForUpdate(taskId);
        GroupAccessContext ctx =
                groupAuthorizationService.requireManagerOrCreator(task.getGroup().getId(), userId);

        if (subtaskRepository.countByTaskId(taskId) >= SubtaskTitleRules.MAX_SUBTASKS_PER_TASK) {
            throw new ResourceConflictException(SubtaskTitleRules.MAX_COUNT_MESSAGE);
        }

        Instant now = dateTimeProvider.now().truncatedTo(ChronoUnit.MICROS);
        Subtask saved =
                subtaskRepository.saveAndFlush(new Subtask(task, request.title(), false, now, now));

        boolean flippedParent = false;
        if (task.isCompleted()) {
            reopenParentTask(task, ctx.isShared(), now);
            flippedParent = true;
        }

        notifyAssigneeIfOther(task, userId, flippedParent, false);
        return SubtaskMapper.toResponse(saved);
    }

    @Transactional
    public SubtaskResponse updateSubtaskTitle(
            Long taskId, Long subtaskId, UpdateSubtaskRequest request) {
        Long userId = SecurityUtils.getCurrentUserId();
        Task task = loadTaskForUpdate(taskId);
        groupAuthorizationService.requireManagerOrCreator(task.getGroup().getId(), userId);
        Subtask subtask = loadAuthorizedSubtaskForTask(taskId, subtaskId, userId, false);

        if (Objects.equals(subtask.getTitle(), request.title())) {
            return SubtaskMapper.toResponse(subtask);
        }

        Instant now = dateTimeProvider.now().truncatedTo(ChronoUnit.MICROS);
        subtask.setTitle(request.title());
        subtask.setUpdatedAt(now);
        subtaskRepository.saveAndFlush(subtask);

        notifyAssigneeIfOther(task, userId, false, false);
        return SubtaskMapper.toResponse(subtask);
    }

    @Transactional
    public SubtaskResponse updateSubtaskCompletion(
            Long taskId, Long subtaskId, UpdateSubtaskCompletionRequest request) {
        Long userId = SecurityUtils.getCurrentUserId();
        Task task = loadTaskForUpdate(taskId);
        GroupAccessContext ctx =
                groupAuthorizationService.requireMember(task.getGroup().getId(), userId);
        Long assignedUserId =
                task.getAssignedUser() != null ? task.getAssignedUser().getId() : null;
        groupAuthorizationService.requireTaskCompletionPermission(ctx, assignedUserId, userId);

        Subtask subtask = loadAuthorizedSubtaskForTask(taskId, subtaskId, userId, true);

        boolean targetCompleted = request.completed();
        if (targetCompleted == subtask.isCompleted()) {
            return SubtaskMapper.toResponse(subtask);
        }

        Instant now = dateTimeProvider.now().truncatedTo(ChronoUnit.MICROS);
        subtask.setCompleted(targetCompleted);
        subtask.setUpdatedAt(now);
        subtaskRepository.saveAndFlush(subtask);

        boolean flippedParent = false;
        boolean parentNowCompleted = task.isCompleted();
        if (targetCompleted) {
            if (!task.isCompleted()
                    && subtaskRepository.countByTaskIdAndCompletedFalse(taskId) == 0) {
                completeParentTask(task, now);
                flippedParent = true;
                parentNowCompleted = true;
            }
        } else if (task.isCompleted()) {
            reopenParentTask(task, ctx.isShared(), now);
            flippedParent = true;
            parentNowCompleted = false;
        }

        notifyAssigneeIfOther(task, userId, flippedParent, parentNowCompleted);
        return SubtaskMapper.toResponse(subtask);
    }

    @Transactional
    public void deleteSubtask(Long taskId, Long subtaskId) {
        Long userId = SecurityUtils.getCurrentUserId();
        Task task = loadTaskForUpdate(taskId);
        groupAuthorizationService.requireManagerOrCreator(task.getGroup().getId(), userId);
        Subtask subtask = loadAuthorizedSubtaskForTask(taskId, subtaskId, userId, false);

        subtaskRepository.delete(subtask);
        subtaskRepository.flush();

        boolean flippedParent = false;
        long remaining = subtaskRepository.countByTaskId(taskId);
        if (remaining > 0
                && subtaskRepository.countByTaskIdAndCompletedFalse(taskId) == 0
                && !task.isCompleted()) {
            Instant now = dateTimeProvider.now().truncatedTo(ChronoUnit.MICROS);
            completeParentTask(task, now);
            flippedParent = true;
        }

        notifyAssigneeIfOther(task, userId, flippedParent, true);
    }

    private void completeParentTask(Task task, Instant now) {
        task.setCompleted(true);
        task.setCompletedAt(now);
        task.setUpdatedAt(now);
        taskRepository.saveAndFlush(task);
        taskScheduleSyncService.cancelAllJobsForTask(task.getId());
    }

    private void reopenParentTask(Task task, boolean isSharedGroup, Instant now) {
        task.setCompleted(false);
        task.setCompletedAt(null);
        task.setUpdatedAt(now);
        taskRepository.saveAndFlush(task);
        ZoneId creatorZone =
                dateTimeProvider.parseZoneId(task.getGroup().getCreator().getTimezone());
        taskScheduleSyncService.syncForGroupContext(task, isSharedGroup, creatorZone, now);
    }

    private void notifyAssigneeIfOther(
            Task task, Long actorId, boolean parentFlipped, boolean parentCompleted) {
        if (task.getAssignedUser() == null || task.getAssignedUser().getId().equals(actorId)) {
            return;
        }
        String actorName =
                userRepository.findById(actorId).map(User::getDisplayName).orElse("Un miembro");
        if (parentFlipped) {
            collaborationNotificationPort.notifyTaskCompletionChanged(
                    task.getAssignedUser().getId(),
                    task.getGroup().getId(),
                    task.getId(),
                    actorName,
                    task.getTitle(),
                    task.getGroup().getName(),
                    parentCompleted);
        } else {
            collaborationNotificationPort.notifyTaskUpdated(
                    task.getAssignedUser().getId(),
                    task.getGroup().getId(),
                    task.getId(),
                    actorName,
                    task.getTitle(),
                    task.getGroup().getName());
        }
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

    private Subtask loadAuthorizedSubtaskForTask(
            Long taskId, Long subtaskId, Long userId, boolean completionCheck) {
        Subtask subtask =
                subtaskRepository
                        .findByIdWithTaskGroupAndCreator(subtaskId)
                        .orElseThrow(() -> new ResourceNotFoundException("Subtarea no encontrada"));
        GroupAccessContext subGroupCtx =
                groupAuthorizationService.requireMember(
                        subtask.getTask().getGroup().getId(), userId);
        if (completionCheck) {
            Long subAssigneeId =
                    subtask.getTask().getAssignedUser() != null
                            ? subtask.getTask().getAssignedUser().getId()
                            : null;
            groupAuthorizationService.requireTaskCompletionPermission(
                    subGroupCtx, subAssigneeId, userId);
        } else if (!subGroupCtx.role().canManageTasksAndTags()) {
            throw new AccessDeniedException(GroupAuthorizationService.ACCESS_DENIED_MESSAGE);
        }
        if (!subtask.getTask().getId().equals(taskId)) {
            throw new ResourceNotFoundException("Subtarea no encontrada");
        }
        return subtask;
    }
}
