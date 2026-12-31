package com.eyelesscode.task_by_task.task;

import com.eyelesscode.task_by_task.group.Group;
import com.eyelesscode.task_by_task.group.GroupAccessContext;
import com.eyelesscode.task_by_task.group.GroupAuthorizationService;
import com.eyelesscode.task_by_task.group.GroupMembershipRepository;
import com.eyelesscode.task_by_task.group.GroupRepository;
import com.eyelesscode.task_by_task.shared.error.BadRequestException;
import com.eyelesscode.task_by_task.shared.error.ResourceConflictException;
import com.eyelesscode.task_by_task.shared.error.ResourceNotFoundException;
import com.eyelesscode.task_by_task.shared.notification.CollaborationNotificationPort;
import com.eyelesscode.task_by_task.shared.pagination.KeysetCursor;
import com.eyelesscode.task_by_task.shared.pagination.KeysetCursorCodec;
import com.eyelesscode.task_by_task.shared.pagination.KeysetPage;
import com.eyelesscode.task_by_task.shared.pagination.SqlLikePattern;
import com.eyelesscode.task_by_task.shared.security.SecurityUtils;
import com.eyelesscode.task_by_task.shared.time.DateTimeProvider;
import com.eyelesscode.task_by_task.tag.Tag;
import com.eyelesscode.task_by_task.tag.TagMapper;
import com.eyelesscode.task_by_task.tag.TagRepository;
import com.eyelesscode.task_by_task.tag.TagService;
import com.eyelesscode.task_by_task.tag.dto.TagResponse;
import com.eyelesscode.task_by_task.task.dto.CreateTaskRequest;
import com.eyelesscode.task_by_task.task.dto.ReminderResponse;
import com.eyelesscode.task_by_task.task.dto.SubtaskResponse;
import com.eyelesscode.task_by_task.task.dto.TaskPatchValidator;
import com.eyelesscode.task_by_task.task.dto.TaskResponse;
import com.eyelesscode.task_by_task.task.dto.TaskTargetGroupRequest;
import com.eyelesscode.task_by_task.task.dto.UpdateTaskCompletionRequest;
import com.eyelesscode.task_by_task.task.dto.UpdateTaskRequest;
import com.eyelesscode.task_by_task.user.User;
import com.eyelesscode.task_by_task.user.UserRepository;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Application service for task creation, retrieval, and due-date schedule synchronization. */
@Service
public class TaskService {

    private static final int MIN_PAGE_LIMIT = 1;
    private static final int MAX_PAGE_LIMIT = 50;
    static final String SHARED_GROUP_MOVE_COPY_FORBIDDEN_MESSAGE =
            "Mover y copiar tareas con grupos compartidos no está disponible todavía";
    static final String TAG_FILTER_SINGLE_GROUP_MESSAGE =
            "El filtro por etiquetas solo está disponible cuando se selecciona exactamente un"
                    + " grupo.";
    static final String TAG_FILTER_FOREIGN_GROUP_MESSAGE =
            "Todas las etiquetas del filtro deben pertenecer al grupo seleccionado.";

    private final TaskRepository taskRepository;
    private final TaskTagRepository taskTagRepository;
    private final SubtaskRepository subtaskRepository;
    private final TaskReminderRepository taskReminderRepository;
    private final GroupRepository groupRepository;
    private final GroupAuthorizationService groupAuthorizationService;
    private final GroupMembershipRepository groupMembershipRepository;
    private final CollaborationNotificationPort collaborationNotificationPort;
    private final UserRepository userRepository;
    private final TagRepository tagRepository;
    private final TagService tagService;
    private final TaskScheduleSyncService taskScheduleSyncService;
    private final DateTimeProvider dateTimeProvider;
    private final KeysetCursorCodec keysetCursorCodec;

    public TaskService(
            TaskRepository taskRepository,
            TaskTagRepository taskTagRepository,
            SubtaskRepository subtaskRepository,
            TaskReminderRepository taskReminderRepository,
            GroupRepository groupRepository,
            GroupAuthorizationService groupAuthorizationService,
            GroupMembershipRepository groupMembershipRepository,
            CollaborationNotificationPort collaborationNotificationPort,
            UserRepository userRepository,
            TagRepository tagRepository,
            TagService tagService,
            TaskScheduleSyncService taskScheduleSyncService,
            DateTimeProvider dateTimeProvider,
            KeysetCursorCodec keysetCursorCodec) {
        this.taskRepository = taskRepository;
        this.taskTagRepository = taskTagRepository;
        this.subtaskRepository = subtaskRepository;
        this.taskReminderRepository = taskReminderRepository;
        this.groupRepository = groupRepository;
        this.groupAuthorizationService = groupAuthorizationService;
        this.groupMembershipRepository = groupMembershipRepository;
        this.collaborationNotificationPort = collaborationNotificationPort;
        this.userRepository = userRepository;
        this.tagRepository = tagRepository;
        this.tagService = tagService;
        this.taskScheduleSyncService = taskScheduleSyncService;
        this.dateTimeProvider = dateTimeProvider;
        this.keysetCursorCodec = keysetCursorCodec;
    }

    @Transactional
    public TaskResponse createTask(Long groupId, CreateTaskRequest request) {
        Long userId = SecurityUtils.getCurrentUserId();
        GroupAccessContext ctx =
                request.assignedUserId() != null
                        ? groupAuthorizationService.requireManagerOrCreatorForUpdate(
                                groupId, userId)
                        : groupAuthorizationService.requireManagerOrCreator(groupId, userId);
        Group group = ctx.group();

        dateTimeProvider.validateDueDateAndTime(request.dueDate(), request.dueTime());

        User assignee = null;
        if (request.assignedUserId() != null) {
            if (!ctx.isShared()) {
                throw new ResourceConflictException(
                        TaskAssigneeService.INDIVIDUAL_GROUP_ASSIGN_FORBIDDEN_MESSAGE);
            }
            assignee =
                    groupMembershipRepository
                            .findByGroupIdAndUserId(groupId, request.assignedUserId())
                            .orElseThrow(
                                    () ->
                                            new BadRequestException(
                                                    TaskAssigneeService
                                                            .ASSIGNEE_NOT_MEMBER_MESSAGE))
                            .getUser();
        }

        User user =
                userRepository
                        .findById(userId)
                        .orElseThrow(() -> new ResourceNotFoundException("Usuario no encontrado"));
        ZoneId userZone = dateTimeProvider.parseZoneId(user.getTimezone());
        Instant now = dateTimeProvider.now().truncatedTo(ChronoUnit.MICROS);

        List<ReminderOffset> deduplicatedOffsets = deduplicateAndSortOffsets(request.reminders());
        if (!deduplicatedOffsets.isEmpty()) {
            if (request.dueDate() == null || request.dueTime() == null) {
                throw new BadRequestException(
                        "Los recordatorios previos requieren que la tarea tenga fecha y hora de"
                                + " vencimiento.");
            }
            for (ReminderOffset offset : deduplicatedOffsets) {
                Instant triggerAt =
                        offset.calculateTriggerInstant(
                                request.dueDate(), request.dueTime(), userZone);
                if (!triggerAt.isAfter(now)) {
                    throw new BadRequestException(
                            "No se puede configurar un recordatorio cuya hora de disparo ya pasó.");
                }
            }
        }

        Task task =
                new Task(
                        group,
                        assignee,
                        request.title(),
                        request.description(),
                        false,
                        null,
                        request.dueDate(),
                        request.dueTime(),
                        now,
                        now);
        Task savedTask = taskRepository.save(task);

        List<Tag> resolvedTags =
                request.tags() != null && !request.tags().isEmpty()
                        ? tagService.resolveOrCreateTags(group, request.tags(), now)
                        : List.of();

        if (!resolvedTags.isEmpty()) {
            List<TaskTag> taskTags =
                    resolvedTags.stream().map(tag -> new TaskTag(savedTask, tag, now)).toList();
            taskTagRepository.saveAll(taskTags);
        }

        List<Subtask> savedSubtasks =
                request.subtasks() != null && !request.subtasks().isEmpty()
                        ? subtaskRepository.saveAll(
                                request.subtasks().stream()
                                        .map(
                                                title ->
                                                        new Subtask(
                                                                savedTask, title, false, now, now))
                                        .toList())
                        : List.of();

        List<TaskReminder> savedReminders =
                !deduplicatedOffsets.isEmpty()
                        ? taskReminderRepository.saveAll(
                                deduplicatedOffsets.stream()
                                        .map(offset -> new TaskReminder(savedTask, offset, now))
                                        .toList())
                        : List.of();

        ZoneId creatorZone = dateTimeProvider.parseZoneId(group.getCreator().getTimezone());
        taskScheduleSyncService.syncForGroupContext(savedTask, ctx.isShared(), creatorZone, now);

        if (assignee != null && !assignee.getId().equals(userId)) {
            collaborationNotificationPort.notifyTaskAssigned(
                    assignee.getId(),
                    groupId,
                    savedTask.getId(),
                    user.getDisplayName(),
                    savedTask.getTitle(),
                    group.getName());
        }

        List<TagResponse> tagResponses =
                resolvedTags.stream()
                        .sorted(Comparator.comparing(Tag::getName).thenComparing(Tag::getId))
                        .map(TagMapper::toResponse)
                        .toList();
        List<SubtaskResponse> subtaskResponses =
                savedSubtasks.stream().map(SubtaskMapper::toResponse).toList();
        List<ReminderResponse> reminderResponses =
                toReminderResponses(savedTask, savedReminders, userZone);

        return TaskMapper.toResponse(
                savedTask,
                tagResponses,
                subtaskResponses,
                reminderResponses,
                dateTimeProvider,
                userZone,
                now);
    }

    @Transactional(readOnly = true)
    public TaskResponse getTask(Long taskId) {
        Long userId = SecurityUtils.getCurrentUserId();
        Task task =
                taskRepository
                        .findByIdWithGroupAndCreator(taskId)
                        .orElseThrow(() -> new ResourceNotFoundException("Tarea no encontrada"));
        groupAuthorizationService.requireMember(task.getGroup().getId(), userId);

        ZoneId viewerZone = loadUserZone(userId);
        Instant now = dateTimeProvider.now().truncatedTo(ChronoUnit.MICROS);
        List<TagResponse> tags =
                taskTagRepository.findByTaskIdsOrderByTagNameAndId(List.of(task.getId())).stream()
                        .map(taskTag -> TagMapper.toResponse(taskTag.getTag()))
                        .toList();

        return toHydratedResponse(task, tags, viewerZone, now);
    }

    @Transactional
    public TaskResponse updateTask(Long taskId, UpdateTaskRequest request) {
        TaskPatchValidator.validate(request);

        Long userId = SecurityUtils.getCurrentUserId();
        Task task =
                taskRepository
                        .findByIdForUpdate(taskId)
                        .orElseThrow(() -> new ResourceNotFoundException("Tarea no encontrada"));
        GroupAccessContext ctx =
                groupAuthorizationService.requireManagerOrCreator(task.getGroup().getId(), userId);

        User actor =
                userRepository
                        .findById(userId)
                        .orElseThrow(() -> new ResourceNotFoundException("Usuario no encontrado"));
        ZoneId viewerZone = dateTimeProvider.parseZoneId(actor.getTimezone());
        ZoneId creatorZone =
                dateTimeProvider.parseZoneId(task.getGroup().getCreator().getTimezone());
        Instant now = dateTimeProvider.now().truncatedTo(ChronoUnit.MICROS);

        if (request.isEmptyPatch()) {
            List<TagResponse> existingTags =
                    taskTagRepository
                            .findByTaskIdsOrderByTagNameAndId(List.of(task.getId()))
                            .stream()
                            .map(taskTag -> TagMapper.toResponse(taskTag.getTag()))
                            .toList();
            return toHydratedResponse(task, existingTags, viewerZone, now);
        }

        LocalDate resultingDueDate;
        LocalTime resultingDueTime;
        if (request.dueDate().present()
                && request.dueDate().value() == null
                && !request.dueTime().present()) {
            resultingDueDate = null;
            resultingDueTime = null;
        } else {
            resultingDueDate =
                    request.dueDate().present() ? request.dueDate().value() : task.getDueDate();
            resultingDueTime =
                    request.dueTime().present() ? request.dueTime().value() : task.getDueTime();
        }
        dateTimeProvider.validateDueDateAndTime(resultingDueDate, resultingDueTime);

        boolean changed = false;
        if (request.title().present()
                && !Objects.equals(task.getTitle(), request.title().value())) {
            task.setTitle(request.title().value());
            changed = true;
        }
        if (request.description().present()
                && !Objects.equals(task.getDescription(), request.description().value())) {
            task.setDescription(request.description().value());
            changed = true;
        }
        boolean dueChanged =
                !Objects.equals(task.getDueDate(), resultingDueDate)
                        || !Objects.equals(task.getDueTime(), resultingDueTime);
        if (dueChanged) {
            task.setDueDate(resultingDueDate);
            task.setDueTime(resultingDueTime);
            changed = true;
        }

        List<TagResponse> tagResponses;
        if (request.tags().present()) {
            List<String> targetTagNames =
                    request.tags().value() != null ? request.tags().value() : List.of();
            List<Tag> resolvedTags =
                    targetTagNames.isEmpty()
                            ? List.of()
                            : tagService.resolveOrCreateTags(task.getGroup(), targetTagNames, now);

            List<TaskTag> existingTaskTags =
                    taskTagRepository.findByTaskIdsOrderByTagNameAndId(List.of(task.getId()));
            Set<Long> targetTagIds =
                    resolvedTags.stream().map(Tag::getId).collect(Collectors.toSet());
            Set<Long> existingTagIds =
                    existingTaskTags.stream()
                            .map(tt -> tt.getTag().getId())
                            .collect(Collectors.toSet());

            List<TaskTag> toRemove =
                    existingTaskTags.stream()
                            .filter(tt -> !targetTagIds.contains(tt.getTag().getId()))
                            .toList();
            if (!toRemove.isEmpty()) {
                taskTagRepository.deleteAllInBatch(toRemove);
                changed = true;
            }

            List<TaskTag> toInsert =
                    resolvedTags.stream()
                            .filter(tag -> !existingTagIds.contains(tag.getId()))
                            .map(tag -> new TaskTag(task, tag, now))
                            .toList();
            if (!toInsert.isEmpty()) {
                taskTagRepository.saveAll(toInsert);
                changed = true;
            }

            tagResponses =
                    resolvedTags.stream()
                            .sorted(Comparator.comparing(Tag::getName).thenComparing(Tag::getId))
                            .map(TagMapper::toResponse)
                            .toList();
        } else {
            tagResponses =
                    taskTagRepository
                            .findByTaskIdsOrderByTagNameAndId(List.of(task.getId()))
                            .stream()
                            .map(taskTag -> TagMapper.toResponse(taskTag.getTag()))
                            .toList();
        }

        if (changed) {
            task.setUpdatedAt(now);
            taskRepository.saveAndFlush(task);
        }

        if (dueChanged) {
            taskScheduleSyncService.syncForGroupContext(task, ctx.isShared(), creatorZone, now);
        }

        if (changed
                && task.getAssignedUser() != null
                && !task.getAssignedUser().getId().equals(userId)) {
            collaborationNotificationPort.notifyTaskUpdated(
                    task.getAssignedUser().getId(),
                    task.getGroup().getId(),
                    task.getId(),
                    actor.getDisplayName(),
                    task.getTitle(),
                    task.getGroup().getName());
        }

        return toHydratedResponse(task, tagResponses, viewerZone, now);
    }

    @Transactional
    public TaskResponse updateCompletion(Long taskId, UpdateTaskCompletionRequest request) {
        Long userId = SecurityUtils.getCurrentUserId();
        Task task =
                taskRepository
                        .findByIdForUpdate(taskId)
                        .orElseThrow(() -> new ResourceNotFoundException("Tarea no encontrada"));
        GroupAccessContext ctx =
                groupAuthorizationService.requireMember(task.getGroup().getId(), userId);
        Long assignedUserId =
                task.getAssignedUser() != null ? task.getAssignedUser().getId() : null;
        groupAuthorizationService.requireTaskCompletionPermission(ctx, assignedUserId, userId);

        ZoneId viewerZone = loadUserZone(userId);
        ZoneId creatorZone =
                dateTimeProvider.parseZoneId(task.getGroup().getCreator().getTimezone());
        Instant now = dateTimeProvider.now().truncatedTo(ChronoUnit.MICROS);
        boolean targetCompleted = request.completed();

        if (targetCompleted != task.isCompleted()) {
            task.setCompleted(targetCompleted);
            task.setCompletedAt(targetCompleted ? now : null);
            task.setUpdatedAt(now);
            taskRepository.saveAndFlush(task);
            subtaskRepository.updateCompletedByTaskId(task.getId(), targetCompleted, now);
            if (targetCompleted) {
                taskScheduleSyncService.cancelAllJobsForTask(task.getId());
            } else {
                taskScheduleSyncService.syncForGroupContext(task, ctx.isShared(), creatorZone, now);
            }

            if (assignedUserId != null && !assignedUserId.equals(userId)) {
                String actorName =
                        userRepository
                                .findById(userId)
                                .map(User::getDisplayName)
                                .orElse("Un miembro");
                collaborationNotificationPort.notifyTaskCompletionChanged(
                        assignedUserId,
                        task.getGroup().getId(),
                        task.getId(),
                        actorName,
                        task.getTitle(),
                        task.getGroup().getName(),
                        targetCompleted);
            }
        }

        List<TagResponse> tags =
                taskTagRepository.findByTaskIdsOrderByTagNameAndId(List.of(task.getId())).stream()
                        .map(taskTag -> TagMapper.toResponse(taskTag.getTag()))
                        .toList();

        return toHydratedResponse(task, tags, viewerZone, now);
    }

    @Transactional
    public void deleteTask(Long taskId) {
        Long userId = SecurityUtils.getCurrentUserId();
        Task task =
                taskRepository
                        .findByIdForUpdate(taskId)
                        .orElseThrow(() -> new ResourceNotFoundException("Tarea no encontrada"));
        groupAuthorizationService.requireManagerOrCreator(task.getGroup().getId(), userId);

        Long assignedUserId =
                task.getAssignedUser() != null ? task.getAssignedUser().getId() : null;
        Long groupId = task.getGroup().getId();
        String groupName = task.getGroup().getName();
        String taskTitle = task.getTitle();

        taskScheduleSyncService.cancelAllJobsForTask(task.getId());
        taskRepository.delete(task);
        taskRepository.flush();

        if (assignedUserId != null && !assignedUserId.equals(userId)) {
            String actorName =
                    userRepository.findById(userId).map(User::getDisplayName).orElse("Un miembro");
            collaborationNotificationPort.notifyTaskDeleted(
                    assignedUserId, groupId, actorName, taskTitle, groupName);
        }
    }

    @Transactional
    public void detachTagFromTask(Long taskId, Long tagId) {
        Long userId = SecurityUtils.getCurrentUserId();
        Task task =
                taskRepository
                        .findByIdWithGroupAndCreator(taskId)
                        .orElseThrow(() -> new ResourceNotFoundException("Tarea no encontrada"));
        groupAuthorizationService.requireManagerOrCreator(task.getGroup().getId(), userId);

        Tag tag =
                tagRepository
                        .findByIdWithGroupAndCreator(tagId)
                        .orElseThrow(() -> new ResourceNotFoundException("Etiqueta no encontrada"));
        groupAuthorizationService.requireManagerOrCreator(tag.getGroup().getId(), userId);

        TaskTag taskTag = taskTagRepository.findById(new TaskTagId(taskId, tagId)).orElse(null);
        if (taskTag == null || !tag.getGroup().getId().equals(task.getGroup().getId())) {
            throw new ResourceNotFoundException("La etiqueta no está asociada a esta tarea");
        }

        taskTagRepository.delete(taskTag);
        taskTagRepository.flush();

        if (task.getAssignedUser() != null && !task.getAssignedUser().getId().equals(userId)) {
            String actorName =
                    userRepository.findById(userId).map(User::getDisplayName).orElse("Un miembro");
            collaborationNotificationPort.notifyTaskUpdated(
                    task.getAssignedUser().getId(),
                    task.getGroup().getId(),
                    task.getId(),
                    actorName,
                    task.getTitle(),
                    task.getGroup().getName());
        }
    }

    @Transactional
    public TaskResponse moveTask(Long taskId, TaskTargetGroupRequest request) {
        Long userId = SecurityUtils.getCurrentUserId();
        Task task =
                taskRepository
                        .findByIdForUpdate(taskId)
                        .orElseThrow(() -> new ResourceNotFoundException("Tarea no encontrada"));
        GroupAccessContext sourceCtx =
                groupAuthorizationService.requireManagerOrCreator(task.getGroup().getId(), userId);
        GroupAccessContext targetCtx =
                groupAuthorizationService.requireManagerOrCreator(request.targetGroupId(), userId);

        if (sourceCtx.isShared() || targetCtx.isShared()) {
            throw new ResourceConflictException(SHARED_GROUP_MOVE_COPY_FORBIDDEN_MESSAGE);
        }

        Group targetGroup = targetCtx.group();
        ZoneId viewerZone = loadUserZone(userId);
        Instant now = dateTimeProvider.now().truncatedTo(ChronoUnit.MICROS);

        List<TaskTag> sourceTaskTags =
                taskTagRepository.findByTaskIdsOrderByTagNameAndId(List.of(task.getId()));

        if (targetGroup.getId().equals(task.getGroup().getId())) {
            List<TagResponse> existingTags =
                    sourceTaskTags.stream()
                            .map(taskTag -> TagMapper.toResponse(taskTag.getTag()))
                            .toList();
            return toHydratedResponse(task, existingTags, viewerZone, now);
        }

        List<String> tagNames = sourceTaskTags.stream().map(tt -> tt.getTag().getName()).toList();
        List<Tag> targetTags =
                tagNames.isEmpty()
                        ? List.of()
                        : tagService.resolveOrCreateTags(targetGroup, tagNames, now);

        if (!sourceTaskTags.isEmpty()) {
            taskTagRepository.deleteAllInBatch(sourceTaskTags);
            taskTagRepository.flush();
        }
        if (!targetTags.isEmpty()) {
            taskTagRepository.saveAll(
                    targetTags.stream().map(tag -> new TaskTag(task, tag, now)).toList());
        }

        task.setGroup(targetGroup);
        task.setUpdatedAt(now);
        taskRepository.save(task);

        List<TagResponse> tagResponses =
                targetTags.stream()
                        .sorted(Comparator.comparing(Tag::getName).thenComparing(Tag::getId))
                        .map(TagMapper::toResponse)
                        .toList();
        return toHydratedResponse(task, tagResponses, viewerZone, now);
    }

    @Transactional
    public TaskResponse copyTask(Long taskId, TaskTargetGroupRequest request) {
        Long userId = SecurityUtils.getCurrentUserId();
        Task sourceTask =
                taskRepository
                        .findByIdForUpdate(taskId)
                        .orElseThrow(() -> new ResourceNotFoundException("Tarea no encontrada"));
        GroupAccessContext sourceCtx =
                groupAuthorizationService.requireManagerOrCreator(
                        sourceTask.getGroup().getId(), userId);
        GroupAccessContext targetCtx =
                groupAuthorizationService.requireManagerOrCreator(request.targetGroupId(), userId);

        if (sourceCtx.isShared() || targetCtx.isShared()) {
            throw new ResourceConflictException(SHARED_GROUP_MOVE_COPY_FORBIDDEN_MESSAGE);
        }

        Group targetGroup = targetCtx.group();
        ZoneId creatorZone =
                dateTimeProvider.parseZoneId(sourceTask.getGroup().getCreator().getTimezone());
        Instant now = dateTimeProvider.now().truncatedTo(ChronoUnit.MICROS);

        Task copiedTask =
                new Task(
                        targetGroup,
                        null,
                        sourceTask.getTitle(),
                        sourceTask.getDescription(),
                        sourceTask.isCompleted(),
                        sourceTask.getCompletedAt(),
                        sourceTask.getDueDate(),
                        sourceTask.getDueTime(),
                        now,
                        now);
        Task savedCopy = taskRepository.save(copiedTask);

        List<TaskTag> sourceTaskTags =
                taskTagRepository.findByTaskIdsOrderByTagNameAndId(List.of(sourceTask.getId()));
        List<String> tagNames = sourceTaskTags.stream().map(tt -> tt.getTag().getName()).toList();
        List<Tag> targetTags =
                tagNames.isEmpty()
                        ? List.of()
                        : tagService.resolveOrCreateTags(targetGroup, tagNames, now);

        if (!targetTags.isEmpty()) {
            taskTagRepository.saveAll(
                    targetTags.stream().map(tag -> new TaskTag(savedCopy, tag, now)).toList());
        }

        List<Subtask> sourceSubtasks =
                subtaskRepository.findByTaskIdOrderByCreatedAtAscIdAsc(sourceTask.getId());
        List<Subtask> copiedSubtasks =
                sourceSubtasks.isEmpty()
                        ? List.of()
                        : subtaskRepository.saveAll(
                                sourceSubtasks.stream()
                                        .map(
                                                s ->
                                                        new Subtask(
                                                                savedCopy,
                                                                s.getTitle(),
                                                                s.isCompleted(),
                                                                now,
                                                                now))
                                        .toList());

        List<TaskReminder> copiedReminders = List.of();
        if (sourceTask.getDueDate() != null && sourceTask.getDueTime() != null) {
            List<TaskReminder> sourceReminders =
                    taskReminderRepository.findByTaskId(sourceTask.getId());
            if (!sourceReminders.isEmpty()) {
                copiedReminders =
                        taskReminderRepository.saveAll(
                                sourceReminders.stream()
                                        .map(r -> new TaskReminder(savedCopy, r.getOffset(), now))
                                        .toList());
            }
        }

        taskScheduleSyncService.syncDueAndReminders(savedCopy, creatorZone, now);

        List<TagResponse> tagResponses =
                targetTags.stream()
                        .sorted(Comparator.comparing(Tag::getName).thenComparing(Tag::getId))
                        .map(TagMapper::toResponse)
                        .toList();
        List<SubtaskResponse> subtaskResponses =
                copiedSubtasks.stream().map(SubtaskMapper::toResponse).toList();
        List<ReminderResponse> reminderResponses =
                toReminderResponses(savedCopy, copiedReminders, creatorZone);
        return TaskMapper.toResponse(
                savedCopy,
                tagResponses,
                subtaskResponses,
                reminderResponses,
                dateTimeProvider,
                creatorZone,
                now);
    }

    @Transactional(readOnly = true)
    public KeysetPage<TaskResponse> listTasks(
            List<Long> groupIds,
            List<Long> tagIds,
            TaskStatusFilter status,
            String search,
            TaskDateField dateField,
            LocalDate dateFrom,
            LocalDate dateTo,
            String cursor,
            int limit) {
        Long userId = SecurityUtils.getCurrentUserId();
        User user =
                userRepository
                        .findById(userId)
                        .orElseThrow(() -> new ResourceNotFoundException("Usuario no encontrado"));
        ZoneId userZone = dateTimeProvider.parseZoneId(user.getTimezone());
        Instant now = dateTimeProvider.now().truncatedTo(ChronoUnit.MICROS);
        LocalDate todayInUserZone = LocalDate.ofInstant(now, userZone);

        // Step 2 (FLT-REQ-10 / FLT-REQ-04): date-range logical checks
        TaskDateFilter dateFilter =
                TaskDateFilter.resolve(dateField, dateFrom, dateTo, userZone, todayInUserZone)
                        .orElse(null);

        // Step 3 (FLT-REQ-10 / FLT-REQ-06): tagIds allowed only for exactly 1 distinct group
        List<Long> distinctGroupIds = deduplicateIds(groupIds);
        List<Long> distinctTagIds = deduplicateIds(tagIds);
        if (!distinctTagIds.isEmpty() && distinctGroupIds.size() != 1) {
            throw new BadRequestException(TAG_FILTER_SINGLE_GROUP_MESSAGE);
        }

        // Step 4 (FLT-REQ-10): group existence (404) then membership (403)
        if (!distinctGroupIds.isEmpty()) {
            List<Group> foundGroups = groupRepository.findAllByIdInWithCreator(distinctGroupIds);
            if (foundGroups.size() != distinctGroupIds.size()) {
                throw new ResourceNotFoundException(
                        GroupAuthorizationService.GROUP_NOT_FOUND_MESSAGE);
            }
            for (Long groupId : distinctGroupIds) {
                groupAuthorizationService.requireMember(groupId, userId);
            }
        }

        // Step 5 (FLT-REQ-10 / FLT-REQ-07): tagIds existence (404) -> accessible (403) -> owns
        // (400)
        if (!distinctTagIds.isEmpty()) {
            validateTagIdsForGroup(distinctTagIds, distinctGroupIds.getFirst(), userId);
        }

        // Step 6 (FLT-REQ-10): limit & cursor validation
        validateLimit(limit);
        return executeTaskListing(
                userId,
                userZone,
                now,
                distinctGroupIds,
                distinctTagIds,
                status,
                search,
                dateFilter,
                cursor,
                limit);
    }

    @Transactional(readOnly = true)
    public KeysetPage<TaskResponse> listGroupTasks(
            Long groupId,
            List<Long> tagIds,
            TaskStatusFilter status,
            String search,
            TaskDateField dateField,
            LocalDate dateFrom,
            LocalDate dateTo,
            String cursor,
            int limit) {
        Long userId = SecurityUtils.getCurrentUserId();
        User user =
                userRepository
                        .findById(userId)
                        .orElseThrow(() -> new ResourceNotFoundException("Usuario no encontrado"));
        ZoneId userZone = dateTimeProvider.parseZoneId(user.getTimezone());
        Instant now = dateTimeProvider.now().truncatedTo(ChronoUnit.MICROS);
        LocalDate todayInUserZone = LocalDate.ofInstant(now, userZone);

        // Step 2 (FLT-REQ-10 / FLT-REQ-04): date-range logical checks
        TaskDateFilter dateFilter =
                TaskDateFilter.resolve(dateField, dateFrom, dateTo, userZone, todayInUserZone)
                        .orElse(null);

        // Step 4 (FLT-REQ-10): group existence (404) then membership (403)
        groupAuthorizationService.requireMember(groupId, userId);

        // Step 5 (FLT-REQ-10 / FLT-REQ-07): tagIds validation
        List<Long> distinctTagIds = deduplicateIds(tagIds);
        if (!distinctTagIds.isEmpty()) {
            validateTagIdsForGroup(distinctTagIds, groupId, userId);
        }

        // Step 6 (FLT-REQ-10): limit & cursor validation
        validateLimit(limit);
        return executeTaskListing(
                userId,
                userZone,
                now,
                List.of(groupId),
                distinctTagIds,
                status,
                search,
                dateFilter,
                cursor,
                limit);
    }

    private void validateTagIdsForGroup(
            List<Long> distinctTagIds, Long selectedGroupId, Long userId) {
        List<Tag> foundTags = tagRepository.findAllByIdInWithGroup(distinctTagIds);
        if (foundTags.size() != distinctTagIds.size()) {
            throw new ResourceNotFoundException("Etiqueta no encontrada");
        }
        Set<Long> memberGroupIds =
                groupMembershipRepository.findByUserId(userId).stream()
                        .map(m -> m.getGroup().getId())
                        .collect(Collectors.toSet());
        for (Tag tag : foundTags) {
            if (!memberGroupIds.contains(tag.getGroup().getId())) {
                throw new org.springframework.security.access.AccessDeniedException(
                        GroupAuthorizationService.ACCESS_DENIED_MESSAGE);
            }
        }
        for (Tag tag : foundTags) {
            if (!tag.getGroup().getId().equals(selectedGroupId)) {
                throw new BadRequestException(TAG_FILTER_FOREIGN_GROUP_MESSAGE);
            }
        }
    }

    private static List<Long> deduplicateIds(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        return ids.stream().filter(Objects::nonNull).distinct().toList();
    }

    private KeysetPage<TaskResponse> executeTaskListing(
            Long userId,
            ZoneId userZone,
            Instant now,
            List<Long> distinctGroupIds,
            List<Long> distinctTagIds,
            TaskStatusFilter status,
            String search,
            TaskDateFilter dateFilter,
            String cursor,
            int limit) {
        TaskStatusFilter effectiveStatus = status != null ? status : TaskStatusFilter.PENDING;
        KeysetCursor.TaskCursor decodedCursor =
                cursor != null ? keysetCursorCodec.decodeTaskCursor(cursor) : null;
        if (decodedCursor != null) {
            boolean incompatible =
                    (effectiveStatus == TaskStatusFilter.PENDING && decodedCursor.completed())
                            || (effectiveStatus == TaskStatusFilter.COMPLETED
                                    && !decodedCursor.completed());
            if (incompatible) {
                throw new BadRequestException("El cursor de paginación proporcionado no es válido");
            }
        }

        String searchPattern =
                (search != null && !search.isBlank())
                        ? SqlLikePattern.containsIgnoreCase(search.trim())
                        : null;
        boolean resultView =
                distinctGroupIds.isEmpty() && (searchPattern != null || dateFilter != null);

        TaskListFilter filter =
                new TaskListFilter(
                        userId,
                        distinctGroupIds,
                        distinctTagIds,
                        effectiveStatus,
                        searchPattern,
                        dateFilter,
                        resultView,
                        decodedCursor,
                        limit);

        List<Task> rows = taskRepository.findTasksByKeyset(filter);

        boolean hasNext = rows.size() > limit;
        List<Task> pageTasks = hasNext ? rows.subList(0, limit) : rows;

        List<Long> pageTaskIds = pageTasks.stream().map(Task::getId).toList();

        Map<Long, List<TagResponse>> tagsByTaskId =
                pageTasks.isEmpty()
                        ? Map.of()
                        : taskTagRepository.findByTaskIdsOrderByTagNameAndId(pageTaskIds).stream()
                                .collect(
                                        Collectors.groupingBy(
                                                tt -> tt.getTask().getId(),
                                                Collectors.mapping(
                                                        tt -> TagMapper.toResponse(tt.getTag()),
                                                        Collectors.toList())));

        Map<Long, List<SubtaskResponse>> subtasksByTaskId =
                pageTasks.isEmpty()
                        ? Map.of()
                        : subtaskRepository
                                .findByTaskIdInOrderByCreatedAtAscIdAsc(pageTaskIds)
                                .stream()
                                .collect(
                                        Collectors.groupingBy(
                                                s -> s.getTask().getId(),
                                                Collectors.mapping(
                                                        SubtaskMapper::toResponse,
                                                        Collectors.toList())));

        Map<Long, List<TaskReminder>> remindersByTaskId =
                pageTasks.isEmpty()
                        ? Map.of()
                        : taskReminderRepository.findByTaskIdIn(pageTaskIds).stream()
                                .collect(Collectors.groupingBy(r -> r.getTask().getId()));

        List<TaskResponse> responses =
                pageTasks.stream()
                        .map(
                                task ->
                                        TaskMapper.toResponse(
                                                task,
                                                tagsByTaskId.getOrDefault(task.getId(), List.of()),
                                                subtasksByTaskId.getOrDefault(
                                                        task.getId(), List.of()),
                                                toReminderResponses(
                                                        task,
                                                        remindersByTaskId.getOrDefault(
                                                                task.getId(), List.of()),
                                                        userZone),
                                                dateTimeProvider,
                                                userZone,
                                                now))
                        .toList();

        String nextCursor = null;
        if (hasNext) {
            Task last = pageTasks.get(limit - 1);
            nextCursor =
                    keysetCursorCodec.encodeTaskCursor(
                            last.isCompleted(),
                            last.getDueDate(),
                            last.getDueTime(),
                            last.getCreatedAt(),
                            last.getId());
        }

        return new KeysetPage<>(responses, nextCursor, hasNext, responses.size());
    }

    private static void validateLimit(int limit) {
        if (limit < MIN_PAGE_LIMIT || limit > MAX_PAGE_LIMIT) {
            throw new BadRequestException("El límite de paginación debe estar entre 1 y 50");
        }
    }

    private ZoneId loadUserZone(Long userId) {
        User user =
                userRepository
                        .findById(userId)
                        .orElseThrow(() -> new ResourceNotFoundException("Usuario no encontrado"));
        return dateTimeProvider.parseZoneId(user.getTimezone());
    }

    private TaskResponse toHydratedResponse(
            Task task, List<TagResponse> tags, ZoneId userZone, Instant now) {
        List<SubtaskResponse> subtasks =
                subtaskRepository.findByTaskIdOrderByCreatedAtAscIdAsc(task.getId()).stream()
                        .map(SubtaskMapper::toResponse)
                        .toList();
        List<ReminderResponse> reminders =
                task.getDueDate() != null && task.getDueTime() != null
                        ? toReminderResponses(
                                task, taskReminderRepository.findByTaskId(task.getId()), userZone)
                        : List.of();
        return TaskMapper.toResponse(
                task, tags, subtasks, reminders, dateTimeProvider, userZone, now);
    }

    private static List<ReminderResponse> toReminderResponses(
            Task task, List<TaskReminder> reminders, ZoneId userZone) {
        if (reminders.isEmpty() || task.getDueDate() == null || task.getDueTime() == null) {
            return List.of();
        }
        return reminders.stream()
                .sorted(Comparator.comparingInt(r -> r.getOffset().sortOrder()))
                .map(
                        r ->
                                TaskReminderMapper.toResponse(
                                        r, task.getDueDate(), task.getDueTime(), userZone))
                .toList();
    }

    private static List<ReminderOffset> deduplicateAndSortOffsets(List<ReminderOffset> rawOffsets) {
        if (rawOffsets == null || rawOffsets.isEmpty()) {
            return List.of();
        }
        return new LinkedHashSet<>(rawOffsets)
                .stream().sorted(Comparator.comparingInt(ReminderOffset::sortOrder)).toList();
    }
}
