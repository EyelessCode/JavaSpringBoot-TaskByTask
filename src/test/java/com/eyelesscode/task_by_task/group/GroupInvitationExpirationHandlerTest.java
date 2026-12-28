package com.eyelesscode.task_by_task.group;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.eyelesscode.task_by_task.shared.notification.CollaborationNotificationPort;
import com.eyelesscode.task_by_task.shared.security.SecurityUtils;
import com.eyelesscode.task_by_task.shared.time.DateTimeProvider;
import com.eyelesscode.task_by_task.user.User;
import com.eyelesscode.task_by_task.user.UserRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

class GroupInvitationExpirationHandlerTest {

    private static final Instant NOW = Instant.parse("2027-01-10T12:00:00Z");

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName(
            "INV-REQ-06: invitación con expiresAt dentro de (now, now + 1s] se reprograma y NO se"
                    + " descarta")
    void reschedulesWhenExpiresAtIsWithinOneSecondFuture() {
        GroupInvitationRepository invitationRepo = mock(GroupInvitationRepository.class);
        GroupInvitationSchedulePort schedulePort = mock(GroupInvitationSchedulePort.class);
        CollaborationNotificationPort notifPort = mock(CollaborationNotificationPort.class);
        DateTimeProvider dateTimeProvider = new DateTimeProvider(Clock.fixed(NOW, ZoneOffset.UTC));

        GroupInvitationExpirationHandler handler =
                new GroupInvitationExpirationHandler(
                        invitationRepo, schedulePort, notifPort, dateTimeProvider);

        User creator = new User("c@e.com", "c", "C", "h", "UTC", "24H", NOW, NOW);
        creator.setId(1L);
        User invitee = new User("i@e.com", "i", "I", "h", "UTC", "24H", NOW, NOW);
        invitee.setId(2L);
        Group group = new Group(creator, "G", false, NOW, NOW);
        group.setId(3L);
        Instant almostDue = NOW.plusMillis(500);
        GroupInvitation invitation =
                new GroupInvitation(
                        group,
                        creator,
                        invitee,
                        GroupInvitationStatus.PENDING,
                        NOW,
                        almostDue,
                        null);
        invitation.setId(42L);

        when(invitationRepo.findByIdWithDetails(42L)).thenReturn(Optional.of(invitation));

        Optional<Instant> rescheduled = handler.processExpirationJob("group-invitation-expire-42");

        assertThat(rescheduled).contains(almostDue);
        verify(invitationRepo, never()).expireIfPendingAndDue(anyLong(), any());
        verify(notifPort, never())
                .notifyInvitationExpired(anyLong(), anyLong(), anyLong(), any(), any());
    }

    @Test
    @DisplayName(
            "INV-REQ-01 / INV-REQ-07: reinvitar tras expiración concurrente (expireInvitationIfDue"
                    + " == false) no arroja falso 409")
    void allowsReinviteWhenOverduePendingInvitationWasConcurrentlyExpired() {
        GroupAuthorizationService authService = mock(GroupAuthorizationService.class);
        GroupMembershipRepository membershipRepo = mock(GroupMembershipRepository.class);
        GroupInvitationRepository invitationRepo = mock(GroupInvitationRepository.class);
        GroupInvitationSchedulePort schedulePort = mock(GroupInvitationSchedulePort.class);
        GroupInvitationExpirationHandler expirationHandler =
                mock(GroupInvitationExpirationHandler.class);
        GroupTaskCollaborationPort taskCollabPort = mock(GroupTaskCollaborationPort.class);
        CollaborationNotificationPort notifPort = mock(CollaborationNotificationPort.class);
        UserRepository userRepo = mock(UserRepository.class);
        DateTimeProvider dateTimeProvider = new DateTimeProvider(Clock.fixed(NOW, ZoneOffset.UTC));

        GroupInvitationService service =
                new GroupInvitationService(
                        authService,
                        membershipRepo,
                        invitationRepo,
                        schedulePort,
                        expirationHandler,
                        taskCollabPort,
                        notifPort,
                        userRepo,
                        dateTimeProvider);

        SecurityContextHolder.getContext()
                .setAuthentication(
                        new UsernamePasswordAuthenticationToken(
                                1L, null, List.of(new SimpleGrantedAuthority("ROLE_USER"))));
        assertThat(SecurityUtils.getCurrentUserId()).isEqualTo(1L);

        User creator = new User("c@e.com", "c", "C", "h", "UTC", "24H", NOW, NOW);
        creator.setId(1L);
        User invitee = new User("i@e.com", "i", "I", "h", "UTC", "24H", NOW, NOW);
        invitee.setId(2L);
        Group group = new Group(creator, "G", false, NOW, NOW);
        group.setId(3L);
        GroupInvitation overdue =
                new GroupInvitation(
                        group,
                        creator,
                        invitee,
                        GroupInvitationStatus.PENDING,
                        NOW.minusSeconds(90_000),
                        NOW.minusSeconds(10),
                        null);
        overdue.setId(10L);

        when(authService.requireCreatorForUpdate(3L, 1L))
                .thenReturn(new GroupAccessContext(group, GroupRole.CREATOR, 1));
        when(userRepo.findByEmailIgnoreCase("i@e.com")).thenReturn(Optional.of(invitee));
        when(membershipRepo.existsByGroupIdAndUserId(3L, 2L)).thenReturn(false);
        when(invitationRepo.findPendingByGroupIdAndInviteeId(3L, 2L))
                .thenReturn(Optional.of(overdue));
        // Simulates another thread winning the conditional expiration UPDATE
        when(expirationHandler.expireInvitationIfDue(overdue, NOW)).thenReturn(false);
        when(invitationRepo.saveAndFlush(any(GroupInvitation.class)))
                .thenAnswer(
                        inv -> {
                            GroupInvitation saved = inv.getArgument(0);
                            saved.setId(11L);
                            return saved;
                        });

        var response =
                service.createInvitation(
                        3L,
                        new com.eyelesscode.task_by_task.group.dto.CreateGroupInvitationRequest(
                                "i@e.com"));

        assertThat(response.id()).isEqualTo(11L);
        assertThat(response.status()).isEqualTo(GroupInvitationStatus.PENDING);
        verify(expirationHandler).expireInvitationIfDue(overdue, NOW);
        verify(schedulePort).scheduleOrReschedule(11L, NOW.plusSeconds(86_400));
    }
}
