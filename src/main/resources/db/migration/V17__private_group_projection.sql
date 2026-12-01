-- Chunk 16: owner-private projections of group financial sources. Group records remain authoritative and never
-- contain private account/category IDs or private posting failures.

ALTER TABLE financial_transactions DROP CONSTRAINT chk_transaction_type;
ALTER TABLE financial_transactions ADD CONSTRAINT chk_transaction_type CHECK (
    type IN ('EXPENSE', 'INCOME', 'LEND', 'BORROW', 'TRANSFER', 'REPAYMENT_RECEIVED', 'REPAYMENT_MADE',
             'ON_BEHALF', 'DEBT_PAYMENT', 'GROUP_EXPENSE', 'GROUP_SETTLEMENT')
);

CREATE TABLE personal_group_party_mappings (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    group_id BIGINT NOT NULL,
    party_kind VARCHAR(10) NOT NULL,
    membership_id BIGINT NULL,
    business_entity_id BIGINT NULL,
    person_account_id BIGINT NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT uk_personal_group_party_member UNIQUE (user_id, group_id, party_kind, membership_id),
    CONSTRAINT uk_personal_group_party_business UNIQUE (user_id, group_id, party_kind, business_entity_id),
    CONSTRAINT uk_personal_group_party_account UNIQUE (user_id, group_id, person_account_id),
    CONSTRAINT uk_personal_group_mapping_id_owner UNIQUE (id, user_id),
    CONSTRAINT fk_personal_group_mapping_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT fk_personal_group_mapping_group FOREIGN KEY (group_id) REFERENCES expense_groups (id),
    CONSTRAINT fk_personal_group_mapping_member FOREIGN KEY (membership_id, group_id)
        REFERENCES group_memberships (id, group_id),
    CONSTRAINT fk_personal_group_mapping_business FOREIGN KEY (business_entity_id, group_id)
        REFERENCES group_business_entities (id, group_id),
    CONSTRAINT fk_personal_group_mapping_account FOREIGN KEY (person_account_id, user_id)
        REFERENCES accounts (id, user_id),
    CONSTRAINT chk_personal_group_mapping_party CHECK (
        (party_kind = 'MEMBER' AND membership_id IS NOT NULL AND business_entity_id IS NULL)
        OR (party_kind = 'BUSINESS' AND membership_id IS NULL AND business_entity_id IS NOT NULL)
    )
);
CREATE INDEX idx_personal_group_mapping_party ON personal_group_party_mappings (group_id, membership_id, business_entity_id);

-- One mutable revision head per owner/source. Snapshot and posting rows below are immutable.
CREATE TABLE personal_group_projection_heads (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    group_id BIGINT NOT NULL,
    source_kind VARCHAR(12) NOT NULL,
    source_id BIGINT NOT NULL,
    projection_revision BIGINT NOT NULL,
    accepted_source_revision BIGINT NOT NULL,
    state VARCHAR(20) NOT NULL,
    updated_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT uk_personal_group_projection_source UNIQUE (user_id, source_kind, source_id),
    CONSTRAINT uk_personal_group_projection_head_owner UNIQUE (id, user_id),
    CONSTRAINT fk_personal_group_projection_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT fk_personal_group_projection_group FOREIGN KEY (group_id) REFERENCES expense_groups (id),
    CONSTRAINT chk_personal_group_projection_source CHECK (source_kind IN ('EXPENSE', 'SETTLEMENT')),
    CONSTRAINT chk_personal_group_projection_revision CHECK (
        projection_revision >= 0 AND accepted_source_revision >= 0
    ),
    CONSTRAINT chk_personal_group_projection_state CHECK (
        state IN ('NOT_TRACKING', 'CURRENT', 'REVIEW_REQUIRED', 'AWAITING_ACCOUNT')
    )
);

-- Immutable owner-only source-to-posting provenance, including explicit zero-value consent. Component keys separate
-- the receipt from each compensation while all share one receipt projection head.
CREATE TABLE personal_group_projection_postings (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    projection_head_id BIGINT NOT NULL,
    source_kind VARCHAR(12) NOT NULL,
    source_id BIGINT NOT NULL,
    source_revision BIGINT NOT NULL,
    component_kind VARCHAR(16) NOT NULL,
    component_id BIGINT NOT NULL DEFAULT 0,
    projection_revision BIGINT NOT NULL,
    transaction_id BIGINT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT uk_personal_group_projection_component UNIQUE (
        user_id, source_kind, source_id, source_revision, component_kind, component_id
    ),
    CONSTRAINT fk_personal_group_posting_head FOREIGN KEY (projection_head_id, user_id)
        REFERENCES personal_group_projection_heads (id, user_id),
    CONSTRAINT fk_personal_group_posting_transaction FOREIGN KEY (transaction_id, user_id)
        REFERENCES financial_transactions (id, user_id),
    CONSTRAINT chk_personal_group_posting_source CHECK (source_kind IN ('EXPENSE', 'SETTLEMENT')),
    CONSTRAINT chk_personal_group_posting_revision CHECK (source_revision >= 0 AND projection_revision >= 0),
    CONSTRAINT chk_personal_group_posting_component CHECK (
        component_kind IN ('EXPENSE', 'SETTLEMENT', 'COMPENSATION', 'ACKNOWLEDGMENT')
    )
);
CREATE INDEX idx_personal_group_posting_transaction ON personal_group_projection_postings (user_id, transaction_id);

-- Immutable accepted financial snapshots used for exact net corrections and private reporting. They are never joined
-- into group totals. Only the snapshot matching the projection head's accepted source revision is current.
CREATE TABLE personal_group_projection_snapshots (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    projection_head_id BIGINT NOT NULL,
    source_revision BIGINT NOT NULL,
    projection_revision BIGINT NOT NULL,
    mode VARCHAR(30) NOT NULL,
    money_account_id BIGINT NULL,
    expense_category_id BIGINT NULL,
    expense_amount DECIMAL(19,2) NOT NULL,
    source_amount DECIMAL(19,2) NOT NULL,
    transaction_date DATE NOT NULL,
    party_accounts TEXT NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT uk_personal_group_snapshot_revision UNIQUE (projection_head_id, projection_revision),
    CONSTRAINT fk_personal_group_snapshot_head FOREIGN KEY (projection_head_id, user_id)
        REFERENCES personal_group_projection_heads (id, user_id),
    CONSTRAINT fk_personal_group_snapshot_money FOREIGN KEY (money_account_id, user_id)
        REFERENCES accounts (id, user_id),
    CONSTRAINT fk_personal_group_snapshot_category FOREIGN KEY (expense_category_id, user_id)
        REFERENCES categories (id, user_id),
    CONSTRAINT chk_personal_group_snapshot_amount CHECK (expense_amount >= 0 AND source_amount >= 0)
);

-- Current reportable personal expense component. Group source records are not included in generic EXPENSE transaction
-- totals and are surfaced here once, by owner and effective accepted snapshot.
CREATE TABLE personal_group_projection_expenses (
    projection_head_id BIGINT NOT NULL PRIMARY KEY,
    user_id BIGINT NOT NULL,
    snapshot_id BIGINT NOT NULL,
    category_id BIGINT NULL,
    amount DECIMAL(19,2) NOT NULL,
    expense_date DATE NOT NULL,
    CONSTRAINT fk_personal_group_projection_expense_head FOREIGN KEY (projection_head_id, user_id)
        REFERENCES personal_group_projection_heads (id, user_id),
    CONSTRAINT fk_personal_group_projection_expense_snapshot FOREIGN KEY (snapshot_id)
        REFERENCES personal_group_projection_snapshots (id),
    CONSTRAINT fk_personal_group_projection_expense_category FOREIGN KEY (category_id, user_id)
        REFERENCES categories (id, user_id),
    CONSTRAINT chk_personal_group_projection_expense_amount CHECK (amount >= 0)
);

-- Durable private reconciliation inbox. CREATED in the same transaction as the group event/receipt, and never read
-- through group endpoints. Failed attempts retain a private error and can be retried by the owner.
CREATE TABLE personal_group_reconciliation_items (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    group_id BIGINT NOT NULL,
    source_kind VARCHAR(16) NOT NULL,
    source_id BIGINT NOT NULL,
    source_revision BIGINT NOT NULL,
    item_kind VARCHAR(24) NOT NULL,
    status VARCHAR(24) NOT NULL,
    private_error VARCHAR(500) NULL,
    created_at TIMESTAMP(6) NOT NULL,
    updated_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT uk_personal_group_reconciliation_source UNIQUE (
        user_id, source_kind, source_id, item_kind, source_revision
    ),
    CONSTRAINT fk_personal_group_reconciliation_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT fk_personal_group_reconciliation_group FOREIGN KEY (group_id) REFERENCES expense_groups (id),
    CONSTRAINT chk_personal_group_reconciliation_source CHECK (source_kind IN ('EXPENSE', 'SETTLEMENT', 'COMPENSATION')),
    CONSTRAINT chk_personal_group_reconciliation_kind CHECK (
        item_kind IN ('EXPENSE_REVISION', 'SETTLEMENT', 'COMPENSATION')
    ),
    CONSTRAINT chk_personal_group_reconciliation_status CHECK (
        status IN ('AVAILABLE', 'REVIEW_REQUIRED', 'AWAITING_ACCOUNT', 'ACCEPTED', 'SUPERSEDED')
    ),
    CONSTRAINT chk_personal_group_reconciliation_revision CHECK (source_revision >= 0)
);
CREATE INDEX idx_personal_group_reconciliation_owner ON personal_group_reconciliation_items (user_id, status, id);

-- Existing group history becomes owner-private review candidates only. No account mapping, acceptance, or financial
-- posting is inferred by the migration.
INSERT INTO personal_group_reconciliation_items
    (user_id, group_id, source_kind, source_id, source_revision, item_kind, status, created_at, updated_at)
SELECT DISTINCT m.user_id, e.group_id, 'EXPENSE', e.id, r.revision, 'EXPENSE_REVISION', 'AVAILABLE',
       CURRENT_TIMESTAMP(6), CURRENT_TIMESTAMP(6)
FROM group_expense_revisions r
JOIN group_expenses e ON e.id = r.expense_id
JOIN group_memberships m ON m.group_id = e.group_id
WHERE m.id = r.author_membership_id OR m.id = r.claimant_membership_id
   OR EXISTS (SELECT 1 FROM group_expense_allocations a
              WHERE a.expense_id = e.id AND a.revision = r.revision AND a.membership_id = m.id);

INSERT INTO personal_group_reconciliation_items
    (user_id, group_id, source_kind, source_id, source_revision, item_kind, status, created_at, updated_at)
SELECT DISTINCT m.user_id, r.group_id, 'SETTLEMENT', r.id, 0, 'SETTLEMENT', 'AVAILABLE',
       CURRENT_TIMESTAMP(6), CURRENT_TIMESTAMP(6)
FROM group_settlement_receipts r
JOIN group_memberships m ON m.group_id = r.group_id
WHERE m.id = r.debtor_membership_id OR m.id = r.creditor_membership_id;

INSERT INTO personal_group_reconciliation_items
    (user_id, group_id, source_kind, source_id, source_revision, item_kind, status, created_at, updated_at)
SELECT DISTINCT m.user_id, c.group_id, 'COMPENSATION', c.id, c.revision, 'COMPENSATION', 'AVAILABLE',
       CURRENT_TIMESTAMP(6), CURRENT_TIMESTAMP(6)
FROM group_settlement_compensations c
JOIN group_memberships m ON m.group_id = c.group_id
WHERE c.state = 'CONFIRMED'
  AND (m.id = c.debtor_membership_id OR m.id = c.creditor_membership_id);
