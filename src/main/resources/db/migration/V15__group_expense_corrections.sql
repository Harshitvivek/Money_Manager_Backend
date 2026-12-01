-- Chunk 13: author corrections and reversals of group expenses. Additive only; V13/V14 history is unchanged.
--
-- A correction or reversal appends a new group_expense_revisions row (change_kind CORRECTED/REVERSED, already allowed
-- by V13) and, per affected pair or claim, one adjustment event carrying the difference between the new and the
-- previous obligation of that expense. A negative difference is recorded in the opposite direction (the former
-- creditor now owes the former debtor), so a correction after a payment becomes a legitimate reverse obligation
-- instead of a clamped or rewritten balance.
--
-- SHARE_ADJUSTMENT: shared pair, both members set, no allocation (the delta is not one allocation row).
-- CLAIM_ADJUSTMENT: business claim, the business entity on exactly one side, no allocation.

ALTER TABLE group_financial_events DROP CONSTRAINT chk_group_financial_event_kind;
ALTER TABLE group_financial_events ADD CONSTRAINT chk_group_financial_event_kind CHECK (
    (event_type = 'EXPENSE_SHARE' AND allocation_id IS NOT NULL AND business_entity_id IS NULL
        AND debtor_membership_id IS NOT NULL AND creditor_membership_id IS NOT NULL)
    OR (event_type = 'SHARE_ADJUSTMENT' AND allocation_id IS NULL AND business_entity_id IS NULL
        AND debtor_membership_id IS NOT NULL AND creditor_membership_id IS NOT NULL)
    OR (event_type IN ('BUSINESS_CLAIM', 'CLAIM_ADJUSTMENT') AND allocation_id IS NULL
        AND business_entity_id IS NOT NULL
        AND ((debtor_membership_id IS NULL AND creditor_membership_id IS NOT NULL)
            OR (debtor_membership_id IS NOT NULL AND creditor_membership_id IS NULL))));

-- One event per (expense revision, type, position). The V13 key on the debtor cannot hold for adjustments, where the
-- payer is the debtor on several pairs of the same revision. The new key is added first so the expense-revision
-- foreign key keeps a usable index while the old one is dropped.
ALTER TABLE group_financial_events ADD CONSTRAINT uk_group_financial_event_position_source
    UNIQUE (expense_id, expense_revision, event_type, position_id);
ALTER TABLE group_financial_events DROP CONSTRAINT uk_group_financial_event_source;

-- A revision's change kind and status must agree; the reason is mandatory for corrections and reversals.
ALTER TABLE group_expense_revisions ADD CONSTRAINT chk_group_expense_revision_change CHECK (
    (change_kind = 'CREATED' AND status = 'POSTED' AND revision = 0)
    OR (change_kind = 'CORRECTED' AND status = 'POSTED' AND revision > 0 AND reason IS NOT NULL)
    OR (change_kind = 'REVERSED' AND status = 'REVERSED' AND revision > 0 AND reason IS NOT NULL));
