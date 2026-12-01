-- Business expenses and employee claims. Each BUSINESS_EXPENSES group gets one stable business entity (never a member
-- or a personal account). A business expense is posted by its claimant (always the author): business spend increases
-- and one BUSINESS_CLAIM event records that the business entity owes the claimant. No split or allocation exists for
-- business expenses. V13 objects are extended additively; nothing is deleted and no personal ledger is referenced.
CREATE TABLE group_business_entities (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    group_id BIGINT NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT uk_group_business_entity_group UNIQUE (group_id),
    CONSTRAINT uk_group_business_entity_id_group UNIQUE (id, group_id),
    CONSTRAINT fk_group_business_entity_group FOREIGN KEY (group_id) REFERENCES expense_groups (id)
);

-- Existing business groups receive their entity now; new ones receive it on creation.
INSERT INTO group_business_entities (group_id, created_at)
SELECT id, created_at FROM expense_groups WHERE group_type = 'BUSINESS_EXPENSES';

-- Expense heads: a SHARED expense keeps its split; a BUSINESS expense has no split, names its entity and a claimant
-- who must be the author.
ALTER TABLE group_expenses DROP CONSTRAINT chk_group_expense_split;
ALTER TABLE group_expenses MODIFY split_method VARCHAR(10) NULL;
ALTER TABLE group_expenses ADD COLUMN expense_kind VARCHAR(10) NOT NULL DEFAULT 'SHARED';
ALTER TABLE group_expenses ADD COLUMN business_entity_id BIGINT NULL;
ALTER TABLE group_expenses ADD COLUMN claimant_membership_id BIGINT NULL;
ALTER TABLE group_expenses ADD CONSTRAINT fk_group_expense_business
    FOREIGN KEY (business_entity_id, group_id) REFERENCES group_business_entities (id, group_id);
ALTER TABLE group_expenses ADD CONSTRAINT fk_group_expense_claimant
    FOREIGN KEY (claimant_membership_id, group_id) REFERENCES group_memberships (id, group_id);
ALTER TABLE group_expenses ADD CONSTRAINT chk_group_expense_kind CHECK (
    (expense_kind = 'SHARED' AND split_method IN ('EQUAL', 'EXACT', 'PERCENT')
        AND business_entity_id IS NULL AND claimant_membership_id IS NULL)
    OR (expense_kind = 'BUSINESS' AND split_method IS NULL AND business_entity_id IS NOT NULL
        AND claimant_membership_id IS NOT NULL AND claimant_membership_id = author_membership_id));

-- Revision snapshots carry the same kind/entity/claimant so business history is self-describing.
ALTER TABLE group_expense_revisions DROP CONSTRAINT chk_group_expense_revision_split;
ALTER TABLE group_expense_revisions MODIFY split_method VARCHAR(10) NULL;
ALTER TABLE group_expense_revisions ADD COLUMN expense_kind VARCHAR(10) NOT NULL DEFAULT 'SHARED';
ALTER TABLE group_expense_revisions ADD COLUMN business_entity_id BIGINT NULL;
ALTER TABLE group_expense_revisions ADD COLUMN claimant_membership_id BIGINT NULL;
ALTER TABLE group_expense_revisions ADD CONSTRAINT uk_group_expense_revision_business
    UNIQUE (expense_id, revision, business_entity_id);
ALTER TABLE group_expense_revisions ADD CONSTRAINT fk_group_expense_revision_business
    FOREIGN KEY (business_entity_id, group_id) REFERENCES group_business_entities (id, group_id);
ALTER TABLE group_expense_revisions ADD CONSTRAINT fk_group_expense_revision_claimant
    FOREIGN KEY (claimant_membership_id, group_id) REFERENCES group_memberships (id, group_id);
ALTER TABLE group_expense_revisions ADD CONSTRAINT chk_group_expense_revision_kind_parties CHECK (
    (expense_kind = 'SHARED' AND split_method IN ('EQUAL', 'EXACT', 'PERCENT')
        AND business_entity_id IS NULL AND claimant_membership_id IS NULL)
    OR (expense_kind = 'BUSINESS' AND split_method IS NULL AND business_entity_id IS NOT NULL
        AND claimant_membership_id IS NOT NULL AND claimant_membership_id = author_membership_id));

-- Positions: SHARED_PAIR keeps its canonical member pair; BUSINESS_CLAIM is one row per (business entity, employee).
ALTER TABLE group_positions DROP CONSTRAINT chk_group_position_kind;
ALTER TABLE group_positions DROP CONSTRAINT chk_group_position_order;
ALTER TABLE group_positions MODIFY lower_membership_id BIGINT NULL;
ALTER TABLE group_positions MODIFY higher_membership_id BIGINT NULL;
ALTER TABLE group_positions ADD COLUMN business_entity_id BIGINT NULL;
ALTER TABLE group_positions ADD COLUMN employee_membership_id BIGINT NULL;
ALTER TABLE group_positions ADD CONSTRAINT uk_group_position_claim
    UNIQUE (group_id, business_entity_id, employee_membership_id);
ALTER TABLE group_positions ADD CONSTRAINT uk_group_position_business UNIQUE (id, business_entity_id);
ALTER TABLE group_positions ADD CONSTRAINT fk_group_position_business
    FOREIGN KEY (business_entity_id, group_id) REFERENCES group_business_entities (id, group_id);
ALTER TABLE group_positions ADD CONSTRAINT fk_group_position_employee
    FOREIGN KEY (employee_membership_id, group_id) REFERENCES group_memberships (id, group_id);
ALTER TABLE group_positions ADD CONSTRAINT chk_group_position_kind_parties CHECK (
    (kind = 'SHARED_PAIR' AND lower_membership_id IS NOT NULL AND higher_membership_id IS NOT NULL
        AND lower_membership_id < higher_membership_id
        AND business_entity_id IS NULL AND employee_membership_id IS NULL)
    OR (kind = 'BUSINESS_CLAIM' AND lower_membership_id IS NULL AND higher_membership_id IS NULL
        AND business_entity_id IS NOT NULL AND employee_membership_id IS NOT NULL));

-- Events: a BUSINESS_CLAIM has the business entity on exactly one side (a NULL member). Creation always makes the
-- business the debtor; the opposite direction is reserved for later appended adjustments. It must sit on a position
-- and expense revision of the same business entity, at most once per expense revision.
ALTER TABLE group_financial_events DROP CONSTRAINT chk_group_financial_event_type;
ALTER TABLE group_financial_events MODIFY debtor_membership_id BIGINT NULL;
ALTER TABLE group_financial_events MODIFY creditor_membership_id BIGINT NULL;
ALTER TABLE group_financial_events ADD COLUMN business_entity_id BIGINT NULL;
ALTER TABLE group_financial_events ADD CONSTRAINT uk_group_financial_event_business_source
    UNIQUE (expense_id, expense_revision, event_type, business_entity_id);
ALTER TABLE group_financial_events ADD CONSTRAINT fk_group_financial_event_business_position
    FOREIGN KEY (position_id, business_entity_id) REFERENCES group_positions (id, business_entity_id);
ALTER TABLE group_financial_events ADD CONSTRAINT fk_group_financial_event_business_revision
    FOREIGN KEY (expense_id, expense_revision, business_entity_id)
    REFERENCES group_expense_revisions (expense_id, revision, business_entity_id);
ALTER TABLE group_financial_events ADD CONSTRAINT chk_group_financial_event_kind CHECK (
    (event_type = 'EXPENSE_SHARE' AND allocation_id IS NOT NULL AND business_entity_id IS NULL
        AND debtor_membership_id IS NOT NULL AND creditor_membership_id IS NOT NULL)
    OR (event_type = 'BUSINESS_CLAIM' AND allocation_id IS NULL AND business_entity_id IS NOT NULL
        AND ((debtor_membership_id IS NULL AND creditor_membership_id IS NOT NULL)
            OR (debtor_membership_id IS NOT NULL AND creditor_membership_id IS NULL))));

CREATE INDEX idx_group_position_employee ON group_positions (group_id, employee_membership_id);
