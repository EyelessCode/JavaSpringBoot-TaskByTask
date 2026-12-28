package com.eyelesscode.task_by_task.task;

import com.eyelesscode.task_by_task.group.GroupTaskCollaborationPort;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * Adapter implementing {@link GroupTaskCollaborationPort} inside the {@code task} module so {@code
 * group} stays free of circular dependencies.
 */
@Component
public class TaskGroupCollaborationAdapter implements GroupTaskCollaborationPort {

    private final TaskRepository taskRepository;
    private final TaskScheduleSyncService taskScheduleSyncService;

    public TaskGroupCollaborationAdapter(
            TaskRepository taskRepository, TaskScheduleSyncService taskScheduleSyncService) {
        this.taskRepository = taskRepository;
        this.taskScheduleSyncService = taskScheduleSyncService;
    }

    @Override
    public void onConvertedToShared(Long groupId) {
        List<Task> tasks = taskRepository.findByGroupIdForUpdateOrderByIdAsc(groupId);
        for (Task task : tasks) {
            if (task.getAssignedUser() != null) {
                task.setAssignedUser(null);
            }
            taskScheduleSyncService.cancelAllJobsForTask(task.getId());
        }
        if (!tasks.isEmpty()) {
            taskRepository.saveAllAndFlush(tasks);
        }
    }

    @Override
    public List<UnassignedTaskInfo> unassignMemberTasksAndCancelJobs(
            Long groupId, Long memberUserId) {
        List<Task> tasks =
                taskRepository.findByGroupIdAndAssignedUserIdForUpdateOrderByIdAsc(
                        groupId, memberUserId);
        List<UnassignedTaskInfo> unassigned = new ArrayList<>(tasks.size());
        for (Task task : tasks) {
            task.setAssignedUser(null);
            taskScheduleSyncService.cancelAllJobsForTask(task.getId());
            unassigned.add(new UnassignedTaskInfo(task.getId(), task.getTitle()));
        }
        if (!tasks.isEmpty()) {
            taskRepository.saveAllAndFlush(tasks);
        }
        return unassigned;
    }

    @Override
    public void onRevertedToIndividual(Long groupId, ZoneId creatorZone, Instant now) {
        List<Task> tasks = taskRepository.findByGroupIdForUpdateOrderByIdAsc(groupId);
        for (Task task : tasks) {
            if (task.getAssignedUser() != null) {
                task.setAssignedUser(null);
            }
            taskScheduleSyncService.syncDueAndReminders(task, creatorZone, now);
        }
        if (!tasks.isEmpty()) {
            taskRepository.saveAllAndFlush(tasks);
        }
    }

    @Override
    public Map<Long, List<String>> getAssignedTaskTitlesByUser(Long groupId) {
        List<TaskRepository.AssignedTaskTitleProjection> assignedTasks =
                taskRepository.findAssignedTaskTitlesByGroupIdOrderByIdAsc(groupId);
        Map<Long, List<String>> byUser = new LinkedHashMap<>();
        for (TaskRepository.AssignedTaskTitleProjection task : assignedTasks) {
            byUser.computeIfAbsent(task.getAssignedUserId(), k -> new ArrayList<>())
                    .add(task.getTitle());
        }
        return byUser;
    }
}
