-- ============================================================================
-- V3__add_shared_groups_invitations.sql — Shared Group Invitations (RF-10) &
-- Notification Reference Metadata (RF-10, RF-30)
-- Target: PostgreSQL 15+ (Supabase "public" schema)
-- Policy: Strictly additive, non-destructive, FK-indexed, ddl-auto=validate compatible
-- ============================================================================

-- ----------------------------------------------------------------------------
-- 1. GROUP INVITATIONS (In-app 24h invitations, RF-10, Appendix B)
-- ----------------------------------------------------------------------------
CREATE TABLE group_invitations (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    group_id BIGINT NOT NULL REFERENCES groups(id) ON DELETE CASCADE,
    inviter_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    invitee_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    status VARCHAR(20) NOT NULL DEFAULT 'PENDING',
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    expires_at TIMESTAMPTZ NOT NULL,
    responded_at TIMESTAMPTZ NULL,
    CONSTRAINT chk_group_invitations_status CHECK (
        status IN ('PENDING', 'ACCEPTED', 'REJECTED', 'EXPIRED')
    ),
    CONSTRAINT chk_group_invitations_not_self CHECK (inviter_id <> invitee_id),
    CONSTRAINT chk_group_invitations_expires_after_created CHECK (expires_at > created_at)
);

-- Full FK indexes for fast JOINs and ON DELETE CASCADE on groups and users
CREATE INDEX idx_group_invitations_group_id ON group_invitations (group_id);
CREATE INDEX idx_group_invitations_inviter_id ON group_invitations (inviter_id);
CREATE INDEX idx_group_invitations_invitee_id ON group_invitations (invitee_id);

-- Enforce at most ONE active PENDING invitation per (group_id, invitee_id)
CREATE UNIQUE INDEX uq_group_invitations_pending
    ON group_invitations (group_id, invitee_id)
    WHERE status = 'PENDING';

-- Covering partial indexes for active PENDING invitation listings
CREATE INDEX idx_group_invitations_group_pending_order
    ON group_invitations (group_id, created_at DESC, id DESC)
    WHERE status = 'PENDING';

CREATE INDEX idx_group_invitations_invitee_pending_order
    ON group_invitations (invitee_id, created_at DESC, id DESC)
    WHERE status = 'PENDING';

-- ----------------------------------------------------------------------------
-- 2. NOTIFICATIONS ADDITIVE REFERENCE METADATA (INVITATION_RECEIVED, TASK_*, RF-30)
-- ----------------------------------------------------------------------------
ALTER TABLE notifications
    ADD COLUMN reference_id BIGINT NULL;
