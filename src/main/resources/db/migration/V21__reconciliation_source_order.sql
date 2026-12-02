CREATE INDEX idx_personal_group_reconciliation_source_revision
    ON personal_group_reconciliation_items (user_id, source_kind, source_id, source_revision, id);
