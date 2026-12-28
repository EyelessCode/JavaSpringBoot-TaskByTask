package com.eyelesscode.task_by_task.group;

import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

/**
 * Port allowing the {@code group} module to coordinate task unassignment, schedule resets, and
 * assigned-task lookups across group lifecycle transitions without depending on {@code task}.
 */
public interface GroupTaskCollaborationPort {

    /**
     * Clears any residual task assignees and cancels all pending due/reminder jobs in a group that
     * just transitioned from {@code INDIVIDUAL} to {@code SHARED} ({@code SHG-REQ-05}).
     */
    void onConvertedToShared(Long groupId);

    /**
     * Unassigns all tasks in {@code groupId} assigned to {@code memberUserId}, cancels their
     * pending due/reminder jobs, and returns the unassigned tasks' {@code (id, title)} snapshots.
     */
    List<UnassignedTaskInfo> unassignMemberTasksAndCancelJobs(Long groupId, Long memberUserId);

    /**
     * Reverts a shared group back to {@code INDIVIDUAL} ({@code SHG-REQ-06} Option A): clears
     * {@code assigned_user_id} on all tasks and resynchronizes future due/reminder jobs for pending
     * tasks against the creator's {@code ZoneId}.
     */
    void onRevertedToIndividual(Long groupId, ZoneId creatorZone, Instant now);

    /** Returns assigned task titles grouped by {@code assignedUserId} for deletion notices. */
    Map<Long, List<String>> getAssignedTaskTitlesByUser(Long groupId);

    record UnassignedTaskInfo(Long taskId, String title) {}
}
