-- Chunk 14: counterpart-confirmed group settlements and compensations. Additive only; V13-V15 history is unchanged.
--
-- A settlement proposal records that one party says an external payment happened. It changes no balance and reserves
-- nothing. Only the counterpart's confirmation appends one SETTLEMENT obligation event (inverse of the paid debt) and
-- one immutable receipt with its oldest-first lot allocations. A compensation is a separate two-party proposal against
-- a confirmed receipt; its confirmation appends one COMPENSATION event (same direction as the original debt) and
-- advances the receipt's compensation head. Receipts and confirmed compensations are never edited or deleted.
--
-- Parties: debtor = the party who paid, creditor = the party who received. In a business group the business entity
-- is one side (NULL member, business_entity_id set) and `direction` says who paid whom.

CREATE TABLE group_settlements (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    group_id BIGINT NOT NULL,
    position_id BIGINT NOT NULL,
    revision BIGINT NOT NULL,
    state VARCHAR(12) NOT NULL,
    position_revision BIGINT NOT NULL,
    business_entity_id BIGINT NULL,
    direction VARCHAR(24) NULL,
    debtor_membership_id BIGINT NULL,
    creditor_membership_id BIGINT NULL,
    proposer_membership_id BIGINT NOT NULL,
    represented_party VARCHAR(10) NOT NULL,
    amount DECIMAL(19,2) NOT NULL,
    transaction_date DATE NOT NULL,
    description VARCHAR(500) NULL,
    responded_by_membership_id BIGINT NULL,
    responded_at TIMESTAMP(6) NULL,
    invalidation_cause VARCHAR(24) NULL,
    created_at TIMESTAMP(6) NOT NULL,
    updated_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT uk_group_settlement_position UNIQUE (id, position_id),
    CONSTRAINT fk_group_settlement_position FOREIGN KEY (position_id, group_id) REFERENCES group_positions (id, group_id),
    CONSTRAINT fk_group_settlement_business FOREIGN KEY (business_entity_id, group_id)
        REFERENCES group_business_entities (id, group_id),
    CONSTRAINT fk_group_settlement_business_position FOREIGN KEY (position_id, business_entity_id)
        REFERENCES group_positions (id, business_entity_id),
    CONSTRAINT fk_group_settlement_debtor FOREIGN KEY (debtor_membership_id, group_id)
        REFERENCES group_memberships (id, group_id),
    CONSTRAINT fk_group_settlement_creditor FOREIGN KEY (creditor_membership_id, group_id)
        REFERENCES group_memberships (id, group_id),
    CONSTRAINT fk_group_settlement_proposer FOREIGN KEY (proposer_membership_id, group_id)
        REFERENCES group_memberships (id, group_id),
    CONSTRAINT fk_group_settlement_responder FOREIGN KEY (responded_by_membership_id, group_id)
        REFERENCES group_memberships (id, group_id),
    CONSTRAINT chk_group_settlement_amount CHECK (amount > 0),
    CONSTRAINT chk_group_settlement_revision CHECK (revision >= 0 AND position_revision >= 1),
    CONSTRAINT chk_group_settlement_parties CHECK (
        (business_entity_id IS NULL AND direction IS NULL AND represented_party = 'MEMBER'
            AND debtor_membership_id IS NOT NULL AND creditor_membership_id IS NOT NULL
            AND debtor_membership_id <> creditor_membership_id)
        OR (business_entity_id IS NOT NULL AND represented_party IN ('MEMBER', 'BUSINESS')
            AND ((direction = 'BUSINESS_TO_EMPLOYEE' AND debtor_membership_id IS NULL
                    AND creditor_membership_id IS NOT NULL)
                OR (direction = 'EMPLOYEE_TO_BUSINESS' AND debtor_membership_id IS NOT NULL
                    AND creditor_membership_id IS NULL)))),
    CONSTRAINT chk_group_settlement_state CHECK (
        (state = 'PENDING' AND responded_by_membership_id IS NULL AND responded_at IS NULL
            AND invalidation_cause IS NULL)
        OR (state IN ('CONFIRMED', 'REJECTED') AND responded_by_membership_id IS NOT NULL
            AND responded_by_membership_id <> proposer_membership_id AND responded_at IS NOT NULL
            AND invalidation_cause IS NULL)
        OR (state = 'CANCELLED' AND responded_by_membership_id = proposer_membership_id AND responded_at IS NOT NULL
            AND invalidation_cause IS NULL)
        OR (state = 'INVALIDATED' AND responded_by_membership_id IS NULL AND responded_at IS NOT NULL
            AND invalidation_cause IN ('EXPENSE_CHANGED', 'SETTLEMENT_CONFIRMED', 'COMPENSATION_CONFIRMED')))
);

-- Immutable receipt of a confirmed settlement: exactly one per settlement.
CREATE TABLE group_settlement_receipts (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    group_id BIGINT NOT NULL,
    position_id BIGINT NOT NULL,
    settlement_id BIGINT NOT NULL,
    business_entity_id BIGINT NULL,
    direction VARCHAR(24) NULL,
    debtor_membership_id BIGINT NULL,
    creditor_membership_id BIGINT NULL,
    amount DECIMAL(19,2) NOT NULL,
    transaction_date DATE NOT NULL,
    position_revision BIGINT NOT NULL,
    confirmed_by_membership_id BIGINT NOT NULL,
    confirmed_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT uk_group_settlement_receipt_settlement UNIQUE (settlement_id),
    CONSTRAINT uk_group_settlement_receipt_position UNIQUE (id, position_id),
    CONSTRAINT fk_group_settlement_receipt_settlement FOREIGN KEY (settlement_id, position_id)
        REFERENCES group_settlements (id, position_id),
    CONSTRAINT fk_group_settlement_receipt_position FOREIGN KEY (position_id, group_id)
        REFERENCES group_positions (id, group_id),
    CONSTRAINT fk_group_settlement_receipt_debtor FOREIGN KEY (debtor_membership_id, group_id)
        REFERENCES group_memberships (id, group_id),
    CONSTRAINT fk_group_settlement_receipt_creditor FOREIGN KEY (creditor_membership_id, group_id)
        REFERENCES group_memberships (id, group_id),
    CONSTRAINT fk_group_settlement_receipt_confirmer FOREIGN KEY (confirmed_by_membership_id, group_id)
        REFERENCES group_memberships (id, group_id),
    CONSTRAINT chk_group_settlement_receipt_amount CHECK (amount > 0),
    CONSTRAINT chk_group_settlement_receipt_parties CHECK (
        (business_entity_id IS NULL AND direction IS NULL AND debtor_membership_id IS NOT NULL
            AND creditor_membership_id IS NOT NULL)
        OR (business_entity_id IS NOT NULL
            AND ((direction = 'BUSINESS_TO_EMPLOYEE' AND debtor_membership_id IS NULL
                    AND creditor_membership_id IS NOT NULL)
                OR (direction = 'EMPLOYEE_TO_BUSINESS' AND debtor_membership_id IS NOT NULL
                    AND creditor_membership_id IS NULL))))
);

-- Mutable compensation head of a receipt (the receipt itself stays immutable). Starts at revision 0 / 0.00 and is
-- advanced by each confirmed compensation; the service keeps compensated_amount <= receipt amount under lock.
CREATE TABLE group_receipt_compensation_heads (
    receipt_id BIGINT NOT NULL PRIMARY KEY,
    group_id BIGINT NOT NULL,
    revision BIGINT NOT NULL,
    compensated_amount DECIMAL(19,2) NOT NULL,
    updated_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT fk_group_receipt_head_receipt FOREIGN KEY (receipt_id) REFERENCES group_settlement_receipts (id),
    CONSTRAINT fk_group_receipt_head_group FOREIGN KEY (group_id) REFERENCES expense_groups (id),
    CONSTRAINT chk_group_receipt_head CHECK (revision >= 0 AND compensated_amount >= 0)
);

-- Compensation proposals against a confirmed receipt. Parties are the original receipt's parties (debtor paid
-- creditor); a confirmed compensation undoes `amount` of that payment.
CREATE TABLE group_settlement_compensations (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    group_id BIGINT NOT NULL,
    position_id BIGINT NOT NULL,
    original_receipt_id BIGINT NOT NULL,
    receipt_revision BIGINT NOT NULL,
    revision BIGINT NOT NULL,
    state VARCHAR(12) NOT NULL,
    position_revision BIGINT NOT NULL,
    business_entity_id BIGINT NULL,
    direction VARCHAR(24) NULL,
    debtor_membership_id BIGINT NULL,
    creditor_membership_id BIGINT NULL,
    proposer_membership_id BIGINT NOT NULL,
    represented_party VARCHAR(10) NOT NULL,
    amount DECIMAL(19,2) NOT NULL,
    transaction_date DATE NOT NULL,
    reason VARCHAR(500) NOT NULL,
    responded_by_membership_id BIGINT NULL,
    responded_at TIMESTAMP(6) NULL,
    invalidation_cause VARCHAR(24) NULL,
    confirmed_position_revision BIGINT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    updated_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT uk_group_settlement_compensation_position UNIQUE (id, position_id),
    CONSTRAINT fk_group_compensation_receipt FOREIGN KEY (original_receipt_id, position_id)
        REFERENCES group_settlement_receipts (id, position_id),
    CONSTRAINT fk_group_compensation_position FOREIGN KEY (position_id, group_id)
        REFERENCES group_positions (id, group_id),
    CONSTRAINT fk_group_compensation_debtor FOREIGN KEY (debtor_membership_id, group_id)
        REFERENCES group_memberships (id, group_id),
    CONSTRAINT fk_group_compensation_creditor FOREIGN KEY (creditor_membership_id, group_id)
        REFERENCES group_memberships (id, group_id),
    CONSTRAINT fk_group_compensation_proposer FOREIGN KEY (proposer_membership_id, group_id)
        REFERENCES group_memberships (id, group_id),
    CONSTRAINT fk_group_compensation_responder FOREIGN KEY (responded_by_membership_id, group_id)
        REFERENCES group_memberships (id, group_id),
    CONSTRAINT chk_group_compensation_amount CHECK (amount > 0),
    CONSTRAINT chk_group_compensation_revision CHECK (revision >= 0 AND receipt_revision >= 0
        AND position_revision >= 1),
    CONSTRAINT chk_group_compensation_parties CHECK (
        (business_entity_id IS NULL AND direction IS NULL AND represented_party = 'MEMBER'
            AND debtor_membership_id IS NOT NULL AND creditor_membership_id IS NOT NULL)
        OR (business_entity_id IS NOT NULL AND represented_party IN ('MEMBER', 'BUSINESS')
            AND ((direction = 'BUSINESS_TO_EMPLOYEE' AND debtor_membership_id IS NULL
                    AND creditor_membership_id IS NOT NULL)
                OR (direction = 'EMPLOYEE_TO_BUSINESS' AND debtor_membership_id IS NOT NULL
                    AND creditor_membership_id IS NULL)))),
    CONSTRAINT chk_group_compensation_state CHECK (
        (state = 'PENDING' AND responded_by_membership_id IS NULL AND responded_at IS NULL
            AND invalidation_cause IS NULL AND confirmed_position_revision IS NULL)
        OR (state = 'CONFIRMED' AND responded_by_membership_id IS NOT NULL
            AND responded_by_membership_id <> proposer_membership_id AND responded_at IS NOT NULL
            AND invalidation_cause IS NULL AND confirmed_position_revision IS NOT NULL)
        OR (state = 'REJECTED' AND responded_by_membership_id IS NOT NULL
            AND responded_by_membership_id <> proposer_membership_id AND responded_at IS NOT NULL
            AND invalidation_cause IS NULL AND confirmed_position_revision IS NULL)
        OR (state = 'CANCELLED' AND responded_by_membership_id = proposer_membership_id AND responded_at IS NOT NULL
            AND invalidation_cause IS NULL AND confirmed_position_revision IS NULL)
        OR (state = 'INVALIDATED' AND responded_by_membership_id IS NULL AND responded_at IS NOT NULL
            AND invalidation_cause = 'COMPENSATION_CONFIRMED' AND confirmed_position_revision IS NULL))
);

-- Append-only audit of every proposal/compensation state change (proposal, confirmation, rejection, cancellation,
-- invalidation). The actor is NULL only for system invalidations.
CREATE TABLE group_settlement_transitions (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    group_id BIGINT NOT NULL,
    settlement_id BIGINT NULL,
    compensation_id BIGINT NULL,
    from_state VARCHAR(12) NULL,
    to_state VARCHAR(12) NOT NULL,
    revision BIGINT NOT NULL,
    actor_membership_id BIGINT NULL,
    cause VARCHAR(24) NULL,
    created_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT fk_group_settlement_transition_settlement FOREIGN KEY (settlement_id) REFERENCES group_settlements (id),
    CONSTRAINT fk_group_settlement_transition_compensation FOREIGN KEY (compensation_id)
        REFERENCES group_settlement_compensations (id),
    CONSTRAINT fk_group_settlement_transition_actor FOREIGN KEY (actor_membership_id, group_id)
        REFERENCES group_memberships (id, group_id),
    CONSTRAINT chk_group_settlement_transition_subject CHECK (
        (settlement_id IS NOT NULL AND compensation_id IS NULL)
        OR (settlement_id IS NULL AND compensation_id IS NOT NULL)),
    CONSTRAINT chk_group_settlement_transition_actor CHECK (
        (to_state = 'INVALIDATED' AND actor_membership_id IS NULL AND cause IS NOT NULL)
        OR (to_state <> 'INVALIDATED' AND actor_membership_id IS NOT NULL))
);

-- Events: settlement and compensation events have no expense source; they reference their receipt/compensation.
ALTER TABLE group_financial_events MODIFY expense_id BIGINT NULL;
ALTER TABLE group_financial_events MODIFY expense_revision BIGINT NULL;
ALTER TABLE group_financial_events ADD COLUMN settlement_receipt_id BIGINT NULL;
ALTER TABLE group_financial_events ADD COLUMN settlement_compensation_id BIGINT NULL;
ALTER TABLE group_financial_events ADD CONSTRAINT uk_group_financial_event_receipt UNIQUE (settlement_receipt_id);
ALTER TABLE group_financial_events ADD CONSTRAINT uk_group_financial_event_compensation
    UNIQUE (settlement_compensation_id);
ALTER TABLE group_financial_events ADD CONSTRAINT fk_group_financial_event_receipt
    FOREIGN KEY (settlement_receipt_id, position_id) REFERENCES group_settlement_receipts (id, position_id);
ALTER TABLE group_financial_events ADD CONSTRAINT fk_group_financial_event_compensation
    FOREIGN KEY (settlement_compensation_id, position_id) REFERENCES group_settlement_compensations (id, position_id);
ALTER TABLE group_financial_events DROP CONSTRAINT chk_group_financial_event_kind;
ALTER TABLE group_financial_events ADD CONSTRAINT chk_group_financial_event_kind CHECK (
    (event_type IN ('EXPENSE_SHARE', 'SHARE_ADJUSTMENT', 'BUSINESS_CLAIM', 'CLAIM_ADJUSTMENT')
        AND expense_id IS NOT NULL AND expense_revision IS NOT NULL
        AND settlement_receipt_id IS NULL AND settlement_compensation_id IS NULL
        AND ((event_type = 'EXPENSE_SHARE' AND allocation_id IS NOT NULL AND business_entity_id IS NULL
                AND debtor_membership_id IS NOT NULL AND creditor_membership_id IS NOT NULL)
            OR (event_type = 'SHARE_ADJUSTMENT' AND allocation_id IS NULL AND business_entity_id IS NULL
                AND debtor_membership_id IS NOT NULL AND creditor_membership_id IS NOT NULL)
            OR (event_type IN ('BUSINESS_CLAIM', 'CLAIM_ADJUSTMENT') AND allocation_id IS NULL
                AND business_entity_id IS NOT NULL
                AND ((debtor_membership_id IS NULL AND creditor_membership_id IS NOT NULL)
                    OR (debtor_membership_id IS NOT NULL AND creditor_membership_id IS NULL)))))
    OR (event_type IN ('SETTLEMENT', 'COMPENSATION') AND expense_id IS NULL AND expense_revision IS NULL
        AND allocation_id IS NULL
        AND ((event_type = 'SETTLEMENT' AND settlement_receipt_id IS NOT NULL AND settlement_compensation_id IS NULL)
            OR (event_type = 'COMPENSATION' AND settlement_receipt_id IS NULL
                AND settlement_compensation_id IS NOT NULL))
        AND ((business_entity_id IS NULL AND debtor_membership_id IS NOT NULL AND creditor_membership_id IS NOT NULL)
            OR (business_entity_id IS NOT NULL
                AND ((debtor_membership_id IS NULL AND creditor_membership_id IS NOT NULL)
                    OR (debtor_membership_id IS NOT NULL AND creditor_membership_id IS NULL))))));

-- Receipt allocations: SETTLED_LOT rows sum to the receipt amount, oldest lot first; NETTING_OFFSET rows record the
-- opposite-direction source events that had already reduced a settled lot (lot_event_id) before this receipt.
CREATE TABLE group_settlement_receipt_allocations (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    receipt_id BIGINT NOT NULL,
    line_number INT NOT NULL,
    allocation_kind VARCHAR(16) NOT NULL,
    source_event_id BIGINT NOT NULL,
    lot_event_id BIGINT NULL,
    expense_id BIGINT NULL,
    expense_revision BIGINT NULL,
    amount DECIMAL(19,2) NOT NULL,
    CONSTRAINT uk_group_receipt_allocation_line UNIQUE (receipt_id, line_number),
    CONSTRAINT fk_group_receipt_allocation_receipt FOREIGN KEY (receipt_id) REFERENCES group_settlement_receipts (id),
    CONSTRAINT fk_group_receipt_allocation_source FOREIGN KEY (source_event_id) REFERENCES group_financial_events (id),
    CONSTRAINT fk_group_receipt_allocation_lot FOREIGN KEY (lot_event_id) REFERENCES group_financial_events (id),
    CONSTRAINT chk_group_receipt_allocation_amount CHECK (amount > 0),
    CONSTRAINT chk_group_receipt_allocation_kind CHECK (
        (allocation_kind = 'SETTLED_LOT' AND lot_event_id IS NULL)
        OR (allocation_kind = 'NETTING_OFFSET' AND lot_event_id IS NOT NULL))
);

CREATE INDEX idx_group_settlement_list ON group_settlements (group_id, id);
CREATE INDEX idx_group_settlement_pending ON group_settlements (position_id, state, id);
CREATE INDEX idx_group_compensation_pending ON group_settlement_compensations (original_receipt_id, state, id);
CREATE INDEX idx_group_compensation_group ON group_settlement_compensations (group_id, id);
CREATE INDEX idx_group_settlement_receipt_group ON group_settlement_receipts (group_id, id);
