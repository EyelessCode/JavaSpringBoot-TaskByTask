package com.eyelesscode.task_by_task.task;

import com.eyelesscode.task_by_task.group.Group;
import com.eyelesscode.task_by_task.group.GroupAccessContext;
import com.eyelesscode.task_by_task.group.GroupAuthorizationService;
import com.eyelesscode.task_by_task.group.GroupMembership;
import com.eyelesscode.task_by_task.group.GroupMembershipRepository;
import com.eyelesscode.task_by_task.shared.error.BadRequestException;
import com.eyelesscode.task_by_task.shared.error.FieldValidationException;
import com.eyelesscode.task_by_task.shared.error.ResourceConflictException;
import com.eyelesscode.task_by_task.shared.error.ResourceNotFoundException;
import com.eyelesscode.task_by_task.shared.error.ValidationErrorDetail;
import com.eyelesscode.task_by_task.shared.notification.CollaborationNotificationPort;
import com.eyelesscode.task_by_task.shared.security.SecurityUtils;
import com.eyelesscode.task_by_task.shared.time.DateTimeProvider;
import com.eyelesscode.task_by_task.tag.TagMapper;
import com.eyelesscode.task_by_task.tag.dto.TagResponse;
import com.eyelesscode.task_by_task.task.dto.ReminderResponse;
import com.eyelesscode.task_by_task.task.dto.SubtaskResponse;
import com.eyelesscode.task_by_task.task.dto.TaskResponse;
import com.eyelesscode.task_by_task.task.dto.UpdateTaskAssigneeRequest;
import com.eyelesscode.task_by_task.user.User;
import com.eyelesscode.task_by_task.user.UserRepository;
import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Application service for {@code PATCH /api/v1/tasks/{taskId}/assignee} ({@code RF-19}, {@code
 * ASN-REQ-01..05}) enforcing deadlock-free lock order {@code groups -> tasks}.
 */
@Service
public class TaskAssigneeService {

    static final String ASSIGNEE_REQUIRED_FIELD_MESSAGE =
            "Debe enviar el campo 'assignedUserId' (número entero o null para desasignar)";
    static final String INDIVIDUAL_GROUP_ASSIGN_FORBIDDEN_MESSAGE =
            "La asignación de tareas solo está disponible en grupos compartidos";
    static final String ASSIGNEE_NOT_MEMBER_MESSAGE =
            "El usuario asignado debe ser miembro actual del grupo";

    private final TaskRepository taskRepository;
    private final TaskTagRepository taskTagRepository;
    private final SubtaskRepository subtaskRepository;
    private final TaskReminderRepository taskReminderRepository;
    private final GroupAuthorizationService groupAuthorizationService;
    private final GroupMembershipRepository groupMembershipRepository;
    private final TaskScheduleSyncService taskScheduleSyncService;
    private final CollaborationNotificationPort collaborationNotificationPort;
    private final UserRepository userRepository;
    private final DateTimeProvider dateTimeProvider;

    public TaskAssigneeService(
            TaskRepository taskRepository,
            TaskTagRepository taskTagRepository,
            SubtaskRepository subtaskRepository,
            TaskReminderRepository taskReminderRepository,
            GroupAuthorizationService groupAuthorizationService,
            GroupMembershipRepository groupMembershipRepository,
            TaskScheduleSyncService taskScheduleSyncService,
            CollaborationNotificationPort collaborationNotificationPort,
            UserRepository userRepository,
            DateTimeProvider dateTimeProvider) {
        this.taskRepository = taskRepository;
        this.taskTagRepository = taskTagRepository;
        this.subtaskRepository = subtaskRepository;
        this.taskReminderRepository = taskReminderRepository;
        this.groupAuthorizationService = groupAuthorizationService;
        this.groupMembershipRepository = groupMembershipRepository;
        this.taskScheduleSyncService = taskScheduleSyncService;
        this.collaborationNotificationPort = collaborationNotificationPort;
        this.userRepository = userRepository;
        this.dateTimeProvider = dateTimeProvider;
    }

    @Transactional
    public TaskResponse updateAssignee(Long taskId, UpdateTaskAssigneeRequest request) {
        if (request == null || !request.assignedUserId().present()) {
            throw new FieldValidationException(
                    List.of(
                            new ValidationErrorDetail(
                                    "assignedUserId", ASSIGNEE_REQUIRED_FIELD_MESSAGE)));
        }

        Long actorId = SecurityUtils.getCurrentUserId();
        Task unlocked =
                taskRepository
                        .findByIdWithGroupAndCreator(taskId)
                        .orElseThrow(() -> new ResourceNotFoundException("Tarea no encontrada"));

        // Strict deadlock-free lock order: groups -> tasks
        Long groupId = unlocked.getGroup().getId();
        GroupAccessContext ctx =
                groupAuthorizationService.requireManagerOrCreatorForUpdate(groupId, actorId);
        Group group = ctx.group();

        Task task =
                taskRepository
                        .findByIdForUpdate(taskId)
                        .orElseThrow(() -> new ResourceNotFoundException("Tarea no encontrada"));

        if (!ctx.isShared()) {
            throw new ResourceConflictException(INDIVIDUAL_GROUP_ASSIGN_FORBIDDEN_MESSAGE);
        }

        Long targetUserId = request.assignedUserId().value();
        User targetUser = null;
        if (targetUserId != null) {
            GroupMembership membership =
                    groupMembershipRepository
                            .findByGroupIdAndUserId(groupId, targetUserId)
                            .orElseThrow(
                                    () -> new BadRequestException(ASSIGNEE_NOT_MEMBER_MESSAGE));
            targetUser = membership.getUser();
        }

        User actor =
                userRepository
                        .findById(actorId)
                        .orElseThrow(() -> new ResourceNotFoundException("Usuario no encontrado"));
        ZoneId viewerZone = dateTimeProvider.parseZoneId(actor.getTimezone());
        ZoneId creatorZone = dateTimeProvider.parseZoneId(group.getCreator().getTimezone());
        Instant now = dateTimeProvider.now().truncatedTo(ChronoUnit.MICROS);

        Long previousAssigneeId =
                task.getAssignedUser() != null ? task.getAssignedUser().getId() : null;
        if (!Objects.equals(previousAssigneeId, targetUserId)) {
            task.setAssignedUser(targetUser);
            task.setUpdatedAt(now);
            taskRepository.saveAndFlush(task);

            taskScheduleSyncService.syncForGroupContext(task, true, creatorZone, now);

            if (previousAssigneeId != null && !previousAssigneeId.equals(actorId)) {
                collaborationNotificationPort.notifyTaskUnassigned(
                        previousAssigneeId, groupId, taskId, task.getTitle(), group.getName());
            }
            if (targetUserId != null && !targetUserId.equals(actorId)) {
                collaborationNotificationPort.notifyTaskAssigned(
                        targetUserId,
                        groupId,
                        taskId,
                        actor.getDisplayName(),
                        task.getTitle(),
                        group.getName());
            }
        }

        return hydrateTask(task, viewerZone, now);
    }

    private TaskResponse hydrateTask(Task task, ZoneId viewerZone, Instant now) {
        List<TagResponse> tags =
                taskTagRepository.findByTaskIdsOrderByTagNameAndId(List.of(task.getId())).stream()
                        .map(tt -> TagMapper.toResponse(tt.getTag()))
                        .toList();
        List<SubtaskResponse> subtasks =
                subtaskRepository.findByTaskIdOrderByCreatedAtAscIdAsc(task.getId()).stream()
                        .map(SubtaskMapper::toResponse)
                        .toList();
        List<ReminderResponse> reminders =
                task.getDueDate() != null && task.getDueTime() != null
                        ? taskReminderRepository.findByTaskId(task.getId()).stream()
                                .sorted(Comparator.comparingInt(r -> r.getOffset().sortOrder()))
                                .map(
                                        r ->
                                                TaskReminderMapper.toResponse(
                                                        r,
                                                        task.getDueDate(),
                                                        task.getDueTime(),
                                                        viewerZone))
                                .toList()
                        : List.of();
        return TaskMapper.toResponse(
                task, tags, subtasks, reminders, dateTimeProvider, viewerZone, now);
    }
}
