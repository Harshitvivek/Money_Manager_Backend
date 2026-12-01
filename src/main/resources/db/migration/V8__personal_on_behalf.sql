ALTER TABLE financial_transactions DROP CONSTRAINT chk_transaction_type;
ALTER TABLE financial_transactions ADD CONSTRAINT chk_transaction_type CHECK (
    type IN ('EXPENSE', 'INCOME', 'LEND', 'BORROW', 'TRANSFER', 'REPAYMENT_RECEIVED', 'REPAYMENT_MADE', 'ON_BEHALF')
);

ALTER TABLE account_entries ADD COLUMN effective_date DATE NULL;

ALTER TABLE financial_write_requests ADD COLUMN format_version INT NOT NULL DEFAULT 0;
ALTER TABLE financial_write_requests ADD COLUMN operation_name VARCHAR(60) NULL;
ALTER TABLE financial_write_requests ADD COLUMN response_status INT NULL;
ALTER TABLE financial_write_requests ADD CONSTRAINT chk_write_request_format CHECK (
    (format_version = 0 AND operation_name IS NULL AND response_status IS NULL)
    OR (format_version = 1 AND operation_name IS NOT NULL AND response_status BETWEEN 200 AND 299)
);

CREATE TABLE personal_operations (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    transaction_id BIGINT NOT NULL,
    kind VARCHAR(30) NOT NULL,
    status VARCHAR(20) NOT NULL,
    revision INT NOT NULL,
    transaction_date DATE NOT NULL,
    paid_amount DECIMAL(19, 2) NOT NULL,
    own_expense_amount DECIMAL(19, 2) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    updated_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT uk_personal_operation_id_user UNIQUE (id, user_id),
    CONSTRAINT uk_personal_operation_transaction UNIQUE (transaction_id),
    CONSTRAINT fk_personal_operation_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT fk_personal_operation_transaction FOREIGN KEY (transaction_id, user_id)
        REFERENCES financial_transactions (id, user_id),
    CONSTRAINT chk_personal_operation_kind CHECK (kind IN ('OTHER_PAID_FOR_ME', 'I_PAID_FOR_OTHERS')),
    CONSTRAINT chk_personal_operation_status CHECK (status IN ('POSTED', 'REVERSED')),
    CONSTRAINT chk_personal_operation_revision CHECK (revision >= 0),
    CONSTRAINT chk_personal_operation_amounts CHECK (
        paid_amount > 0 AND own_expense_amount >= 0 AND own_expense_amount <= paid_amount
    )
);
CREATE INDEX idx_personal_operation_user_date ON personal_operations (user_id, transaction_date, id);

CREATE TABLE personal_operation_revisions (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    operation_id BIGINT NOT NULL,
    revision INT NOT NULL,
    change_kind VARCHAR(20) NOT NULL,
    before_snapshot TEXT NULL,
    after_snapshot TEXT NOT NULL,
    reason VARCHAR(500) NULL,
    actor_user_id BIGINT NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT uk_personal_operation_revision UNIQUE (operation_id, revision),
    CONSTRAINT fk_personal_revision_operation FOREIGN KEY (operation_id, user_id)
        REFERENCES personal_operations (id, user_id),
    CONSTRAINT fk_personal_revision_actor FOREIGN KEY (actor_user_id) REFERENCES users (id),
    CONSTRAINT chk_personal_revision_kind CHECK (
        (revision = 0 AND change_kind = 'CREATE' AND before_snapshot IS NULL AND reason IS NULL)
        OR (revision > 0 AND change_kind IN ('CORRECTION', 'REVERSAL') AND before_snapshot IS NOT NULL AND reason IS NOT NULL)
    )
);

CREATE TABLE personal_reporting_components (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    operation_id BIGINT NOT NULL,
    transaction_id BIGINT NOT NULL,
    revision INT NOT NULL,
    category_id BIGINT NOT NULL,
    amount DECIMAL(19, 2) NOT NULL,
    expense_date DATE NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT uk_personal_component_revision UNIQUE (operation_id, revision),
    CONSTRAINT fk_personal_component_operation FOREIGN KEY (operation_id, user_id)
        REFERENCES personal_operations (id, user_id),
    CONSTRAINT fk_personal_component_transaction FOREIGN KEY (transaction_id, user_id)
        REFERENCES financial_transactions (id, user_id),
    CONSTRAINT fk_personal_component_category FOREIGN KEY (category_id, user_id) REFERENCES categories (id, user_id),
    CONSTRAINT chk_personal_component_amount CHECK (amount > 0),
    CONSTRAINT chk_personal_component_revision CHECK (revision >= 0)
);
CREATE INDEX idx_personal_component_user_date ON personal_reporting_components (user_id, expense_date, operation_id);

CREATE TABLE personal_debt_origins (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    operation_id BIGINT NOT NULL,
    person_account_id BIGINT NOT NULL,
    origin_direction VARCHAR(20) NOT NULL,
    position_revision INT NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    updated_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT uk_personal_debt_origin_id_user UNIQUE (id, user_id),
    CONSTRAINT uk_personal_debt_origin_account UNIQUE (operation_id, person_account_id),
    CONSTRAINT fk_personal_debt_origin_operation FOREIGN KEY (operation_id, user_id)
        REFERENCES personal_operations (id, user_id),
    CONSTRAINT fk_personal_debt_origin_account FOREIGN KEY (person_account_id, user_id) REFERENCES accounts (id, user_id),
    CONSTRAINT chk_personal_debt_origin_direction CHECK (origin_direction IN ('PAYABLE', 'RECEIVABLE')),
    CONSTRAINT chk_personal_debt_origin_revision CHECK (position_revision >= 0)
);
CREATE INDEX idx_personal_debt_origin_person ON personal_debt_origins (user_id, person_account_id, id);

CREATE TABLE personal_debt_events (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    origin_id BIGINT NOT NULL,
    operation_id BIGINT NOT NULL,
    operation_revision INT NOT NULL,
    transaction_id BIGINT NOT NULL,
    event_kind VARCHAR(30) NOT NULL,
    signed_amount DECIMAL(19, 2) NOT NULL,
    position_revision INT NOT NULL,
    effective_date DATE NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT uk_personal_debt_event_revision UNIQUE (origin_id, position_revision),
    CONSTRAINT fk_personal_debt_event_origin FOREIGN KEY (origin_id, user_id)
        REFERENCES personal_debt_origins (id, user_id),
    CONSTRAINT fk_personal_debt_event_operation FOREIGN KEY (operation_id, user_id)
        REFERENCES personal_operations (id, user_id),
    CONSTRAINT fk_personal_debt_event_transaction FOREIGN KEY (transaction_id, user_id)
        REFERENCES financial_transactions (id, user_id),
    CONSTRAINT chk_personal_debt_event_kind CHECK (
        event_kind IN ('ORIGIN', 'CORRECTION_ADJUSTMENT', 'REVERSAL_ADJUSTMENT')
    ),
    CONSTRAINT chk_personal_debt_event_amount CHECK (signed_amount <> 0),
    CONSTRAINT chk_personal_debt_event_revisions CHECK (position_revision >= 0 AND operation_revision >= 0)
);
CREATE INDEX idx_personal_debt_event_user_origin ON personal_debt_events (user_id, origin_id, position_revision);
