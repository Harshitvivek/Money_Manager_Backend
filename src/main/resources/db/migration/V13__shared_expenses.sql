-- Shared group expenses: a mutable expense head, immutable revision snapshots with exact allocations, canonical
-- member-pair positions and append-only signed obligation events. Event sums are authoritative; no balance column
-- exists. Composite (id, group_id) foreign keys keep every row inside one group. Nothing is backfilled and the
-- application never deletes these rows. Personal ledgers are not referenced.
CREATE TABLE group_expenses (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    group_id BIGINT NOT NULL,
    author_membership_id BIGINT NOT NULL,
    status VARCHAR(10) NOT NULL,
    revision BIGINT NOT NULL,
    amount DECIMAL(19,2) NOT NULL,
    transaction_date DATE NOT NULL,
    description VARCHAR(500) NOT NULL,
    group_category_id BIGINT NULL,
    split_method VARCHAR(10) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    updated_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT uk_group_expense_id_group UNIQUE (id, group_id),
    CONSTRAINT fk_group_expense_group FOREIGN KEY (group_id) REFERENCES expense_groups (id),
    CONSTRAINT fk_group_expense_author FOREIGN KEY (author_membership_id, group_id)
        REFERENCES group_memberships (id, group_id),
    CONSTRAINT fk_group_expense_category FOREIGN KEY (group_category_id, group_id)
        REFERENCES group_categories (id, group_id),
    CONSTRAINT chk_group_expense_status CHECK (status IN ('POSTED', 'REVERSED')),
    CONSTRAINT chk_group_expense_amount CHECK (amount > 0),
    CONSTRAINT chk_group_expense_split CHECK (split_method IN ('EQUAL', 'EXACT', 'PERCENT')),
    CONSTRAINT chk_group_expense_revision CHECK (revision >= 0)
);

-- One immutable snapshot per expense revision (0 = creation). The category name is copied so history keeps the name
-- as it was recorded.
CREATE TABLE group_expense_revisions (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    expense_id BIGINT NOT NULL,
    group_id BIGINT NOT NULL,
    revision BIGINT NOT NULL,
    change_kind VARCHAR(10) NOT NULL,
    status VARCHAR(10) NOT NULL,
    author_membership_id BIGINT NOT NULL,
    actor_membership_id BIGINT NOT NULL,
    amount DECIMAL(19,2) NOT NULL,
    transaction_date DATE NOT NULL,
    description VARCHAR(500) NOT NULL,
    group_category_id BIGINT NULL,
    category_name VARCHAR(100) NULL,
    split_method VARCHAR(10) NOT NULL,
    reason VARCHAR(500) NULL,
    created_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT uk_group_expense_revision UNIQUE (expense_id, revision),
    CONSTRAINT fk_group_expense_revision_expense FOREIGN KEY (expense_id, group_id)
        REFERENCES group_expenses (id, group_id),
    CONSTRAINT fk_group_expense_revision_author FOREIGN KEY (author_membership_id, group_id)
        REFERENCES group_memberships (id, group_id),
    CONSTRAINT fk_group_expense_revision_actor FOREIGN KEY (actor_membership_id, group_id)
        REFERENCES group_memberships (id, group_id),
    CONSTRAINT fk_group_expense_revision_category FOREIGN KEY (group_category_id, group_id)
        REFERENCES group_categories (id, group_id),
    CONSTRAINT chk_group_expense_revision_kind CHECK (change_kind IN ('CREATED', 'CORRECTED', 'REVERSED')),
    CONSTRAINT chk_group_expense_revision_status CHECK (status IN ('POSTED', 'REVERSED')),
    CONSTRAINT chk_group_expense_revision_amount CHECK (amount > 0),
    CONSTRAINT chk_group_expense_revision_split CHECK (split_method IN ('EQUAL', 'EXACT', 'PERCENT')),
    CONSTRAINT chk_group_expense_revision_number CHECK (revision >= 0),
    CONSTRAINT chk_group_expense_revision_category CHECK ((group_category_id IS NULL AND category_name IS NULL)
        OR (group_category_id IS NOT NULL AND category_name IS NOT NULL))
);

-- Exact awarded amount per participant and revision; zero allocations are recorded but never create obligations.
CREATE TABLE group_expense_allocations (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    expense_id BIGINT NOT NULL,
    group_id BIGINT NOT NULL,
    revision BIGINT NOT NULL,
    membership_id BIGINT NOT NULL,
    amount DECIMAL(19,2) NOT NULL,
    percentage DECIMAL(7,4) NULL,
    CONSTRAINT uk_group_expense_allocation UNIQUE (expense_id, revision, membership_id),
    CONSTRAINT uk_group_expense_allocation_source UNIQUE (id, expense_id, revision),
    CONSTRAINT fk_group_expense_allocation_revision FOREIGN KEY (expense_id, revision)
        REFERENCES group_expense_revisions (expense_id, revision),
    CONSTRAINT fk_group_expense_allocation_expense FOREIGN KEY (expense_id, group_id)
        REFERENCES group_expenses (id, group_id),
    CONSTRAINT fk_group_expense_allocation_member FOREIGN KEY (membership_id, group_id)
        REFERENCES group_memberships (id, group_id),
    CONSTRAINT chk_group_expense_allocation_amount CHECK (amount >= 0),
    CONSTRAINT chk_group_expense_allocation_percentage CHECK (percentage IS NULL OR (percentage >= 0 AND percentage <= 100))
);

-- One row per unordered member pair, stored as (lower, higher) membership IDs. The revision advances whenever an
-- event changes the pair's obligation basis. There is deliberately no stored balance.
CREATE TABLE group_positions (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    group_id BIGINT NOT NULL,
    kind VARCHAR(20) NOT NULL,
    lower_membership_id BIGINT NOT NULL,
    higher_membership_id BIGINT NOT NULL,
    revision BIGINT NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    updated_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT uk_group_position_pair UNIQUE (group_id, lower_membership_id, higher_membership_id),
    CONSTRAINT uk_group_position_id_group UNIQUE (id, group_id),
    CONSTRAINT fk_group_position_group FOREIGN KEY (group_id) REFERENCES expense_groups (id),
    CONSTRAINT fk_group_position_lower FOREIGN KEY (lower_membership_id, group_id)
        REFERENCES group_memberships (id, group_id),
    CONSTRAINT fk_group_position_higher FOREIGN KEY (higher_membership_id, group_id)
        REFERENCES group_memberships (id, group_id),
    CONSTRAINT chk_group_position_kind CHECK (kind IN ('SHARED_PAIR')),
    CONSTRAINT chk_group_position_order CHECK (lower_membership_id < higher_membership_id),
    CONSTRAINT chk_group_position_revision CHECK (revision >= 1)
);

-- Append-only directed obligation deltas: the debtor owes the creditor `amount` more. Each event is tied to the
-- expense revision and allocation that caused it, and to the position revision it produced.
CREATE TABLE group_financial_events (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    group_id BIGINT NOT NULL,
    position_id BIGINT NOT NULL,
    position_revision BIGINT NOT NULL,
    event_type VARCHAR(20) NOT NULL,
    expense_id BIGINT NOT NULL,
    expense_revision BIGINT NOT NULL,
    allocation_id BIGINT NULL,
    debtor_membership_id BIGINT NOT NULL,
    creditor_membership_id BIGINT NOT NULL,
    amount DECIMAL(19,2) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT uk_group_financial_event_source UNIQUE (expense_id, expense_revision, event_type, debtor_membership_id),
    CONSTRAINT uk_group_financial_event_position_revision UNIQUE (position_id, position_revision),
    CONSTRAINT fk_group_financial_event_position FOREIGN KEY (position_id, group_id)
        REFERENCES group_positions (id, group_id),
    CONSTRAINT fk_group_financial_event_revision FOREIGN KEY (expense_id, expense_revision)
        REFERENCES group_expense_revisions (expense_id, revision),
    CONSTRAINT fk_group_financial_event_expense FOREIGN KEY (expense_id, group_id)
        REFERENCES group_expenses (id, group_id),
    CONSTRAINT fk_group_financial_event_allocation FOREIGN KEY (allocation_id, expense_id, expense_revision)
        REFERENCES group_expense_allocations (id, expense_id, revision),
    CONSTRAINT fk_group_financial_event_debtor FOREIGN KEY (debtor_membership_id, group_id)
        REFERENCES group_memberships (id, group_id),
    CONSTRAINT fk_group_financial_event_creditor FOREIGN KEY (creditor_membership_id, group_id)
        REFERENCES group_memberships (id, group_id),
    CONSTRAINT chk_group_financial_event_type CHECK (event_type IN ('EXPENSE_SHARE') AND allocation_id IS NOT NULL),
    CONSTRAINT chk_group_financial_event_amount CHECK (amount > 0),
    CONSTRAINT chk_group_financial_event_parties CHECK (debtor_membership_id <> creditor_membership_id),
    CONSTRAINT chk_group_financial_event_position_revision CHECK (position_revision >= 1)
);

CREATE INDEX idx_group_expense_list ON group_expenses (group_id, transaction_date, id);
CREATE INDEX idx_group_expense_allocation_member ON group_expense_allocations (group_id, membership_id, expense_id);
CREATE INDEX idx_group_financial_event_debtor ON group_financial_events (group_id, debtor_membership_id);
CREATE INDEX idx_group_financial_event_creditor ON group_financial_events (group_id, creditor_membership_id);
