-- ============================================================================
-- V2__add_subtasks_and_reminders.sql — Subtasks (RF-18) & Pre-Due Reminders (RF-20)
-- Target: PostgreSQL 15+ (Supabase "public" schema)
-- Policy: Strictly additive, non-destructive, FK-indexed, ddl-auto=validate compatible
-- ============================================================================

-- ----------------------------------------------------------------------------
-- 1. SUBTASKS (Single-level checklist per task, RF-18, Appendix B)
-- ----------------------------------------------------------------------------
CREATE TABLE subtasks (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    task_id BIGINT NOT NULL REFERENCES tasks(id) ON DELETE CASCADE,
    title VARCHAR(50) NOT NULL,
    completed BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT chk_subtasks_title_len CHECK (char_length(TRIM(title)) >= 1 AND char_length(TRIM(title)) <= 50)
);

-- Leading task_id indexes the FK (fast JOINs & ON DELETE CASCADE) and covers deterministic ordering
CREATE INDEX idx_subtasks_task_order ON subtasks (task_id, created_at ASC, id ASC);

-- ----------------------------------------------------------------------------
-- 2. TASK REMINDERS (Up to 5 fixed non-customizable offsets, RF-20, Appendix B)
-- ----------------------------------------------------------------------------
CREATE TABLE task_reminders (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    task_id BIGINT NOT NULL REFERENCES tasks(id) ON DELETE CASCADE,
    reminder_offset VARCHAR(20) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT chk_task_reminders_offset CHECK (
        reminder_offset IN ('MINUTES_15', 'MINUTES_30', 'HOURS_1', 'HOURS_6', 'DAYS_1')
    ),
    -- Leading task_id indexes the FK and enforces uniqueness (at most 5 rows per task)
    CONSTRAINT uq_task_reminders_task_offset UNIQUE (task_id, reminder_offset)
);
