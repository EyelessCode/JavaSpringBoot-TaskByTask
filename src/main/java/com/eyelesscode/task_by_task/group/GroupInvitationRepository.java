package com.eyelesscode.task_by_task.group;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface GroupInvitationRepository extends JpaRepository<GroupInvitation, Long> {

    @Query(
            """
            SELECT i FROM GroupInvitation i
            JOIN FETCH i.group g
            JOIN FETCH i.inviter
            JOIN FETCH i.invitee
            WHERE i.id = :invitationId
            """)
    Optional<GroupInvitation> findByIdWithDetails(@Param("invitationId") Long invitationId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query(
            """
            SELECT i FROM GroupInvitation i
            JOIN FETCH i.group g
            JOIN FETCH i.inviter
            JOIN FETCH i.invitee
            WHERE i.id = :invitationId
            """)
    Optional<GroupInvitation> findByIdForUpdateWithDetails(
            @Param("invitationId") Long invitationId);

    @Query(
            """
            SELECT i FROM GroupInvitation i
            JOIN FETCH i.group g
            JOIN FETCH i.inviter
            JOIN FETCH i.invitee
            WHERE i.group.id = :groupId AND i.status = :status
            ORDER BY i.createdAt DESC, i.id DESC
            """)
    List<GroupInvitation> findByGroupIdAndStatusOrderByCreatedAtDescIdDesc(
            @Param("groupId") Long groupId, @Param("status") GroupInvitationStatus status);

    @Query(
            """
            SELECT i FROM GroupInvitation i
            JOIN FETCH i.group g
            JOIN FETCH i.inviter
            JOIN FETCH i.invitee
            WHERE i.invitee.id = :inviteeId AND i.status = :status
            ORDER BY i.createdAt DESC, i.id DESC
            """)
    List<GroupInvitation> findByInviteeIdAndStatusOrderByCreatedAtDescIdDesc(
            @Param("inviteeId") Long inviteeId, @Param("status") GroupInvitationStatus status);

    @Query(
            """
            SELECT i FROM GroupInvitation i
            JOIN FETCH i.group g
            JOIN FETCH i.inviter
            JOIN FETCH i.invitee
            WHERE i.group.id = :groupId AND i.invitee.id = :inviteeId AND i.status = 'PENDING'
            """)
    Optional<GroupInvitation> findPendingByGroupIdAndInviteeId(
            @Param("groupId") Long groupId, @Param("inviteeId") Long inviteeId);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
            """
            UPDATE GroupInvitation i
            SET i.status = 'EXPIRED', i.respondedAt = :now
            WHERE i.id = :invitationId AND i.status = 'PENDING' AND i.expiresAt <= :now
            """)
    int expireIfPendingAndDue(@Param("invitationId") Long invitationId, @Param("now") Instant now);
}
