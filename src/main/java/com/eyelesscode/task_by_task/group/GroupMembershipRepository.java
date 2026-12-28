package com.eyelesscode.task_by_task.group;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface GroupMembershipRepository extends JpaRepository<GroupMembership, Long> {

    interface GroupMemberCountProjection {
        Long getGroupId();

        long getMemberCount();
    }

    List<GroupMembership> findByUserId(Long userId);

    Optional<GroupMembership> findByGroupIdAndUserId(Long groupId, Long userId);

    boolean existsByGroupIdAndUserId(Long groupId, Long userId);

    long countByGroupId(Long groupId);

    @Query(
            """
            SELECT m.group.id AS groupId, COUNT(m.id) AS memberCount
            FROM GroupMembership m
            WHERE m.group.id IN :groupIds
            GROUP BY m.group.id
            """)
    List<GroupMemberCountProjection> countMembersByGroupIdIn(
            @Param("groupIds") Collection<Long> groupIds);

    @Query(
            """
            SELECT m FROM GroupMembership m
            JOIN FETCH m.user u
            WHERE m.group.id = :groupId
            ORDER BY CASE WHEN m.role = 'CREATOR' THEN 0 ELSE 1 END ASC, m.joinedAt ASC, m.id ASC
            """)
    List<GroupMembership> findByGroupIdOrderByRoleAndJoinedAt(@Param("groupId") Long groupId);

    @Query(
            """
            SELECT m FROM GroupMembership m
            JOIN FETCH m.group g
            JOIN FETCH g.creator
            WHERE m.user.id = :userId
            ORDER BY g.id ASC
            """)
    List<GroupMembership> findByUserIdWithGroupOrderedByGroupId(@Param("userId") Long userId);
}
