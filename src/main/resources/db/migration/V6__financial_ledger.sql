ALTER TABLE accounts ADD CONSTRAINT uk_accounts_id_user UNIQUE (id, user_id);
ALTER TABLE categories ADD CONSTRAINT uk_categories_id_user UNIQUE (id, user_id);

CREATE TABLE financial_transactions (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    type VARCHAR(20) NOT NULL,
    amount DECIMAL(19, 2) NOT NULL,
    transaction_date DATE NOT NULL,
    source_account_id BIGINT,
    destination_account_id BIGINT,
    person_account_id BIGINT,
    category_id BIGINT,
    due_date DATE,
    description VARCHAR(500),
    notes VARCHAR(2000),
    status VARCHAR(20) NOT NULL,
    idempotency_key VARCHAR(128) NOT NULL,
    revision INT NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    updated_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT uk_transactions_id_user UNIQUE (id, user_id),
    CONSTRAINT fk_transaction_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT fk_transaction_source FOREIGN KEY (source_account_id, user_id) REFERENCES accounts (id, user_id),
    CONSTRAINT fk_transaction_destination FOREIGN KEY (destination_account_id, user_id) REFERENCES accounts (id, user_id),
    CONSTRAINT fk_transaction_person FOREIGN KEY (person_account_id, user_id) REFERENCES accounts (id, user_id),
    CONSTRAINT fk_transaction_category FOREIGN KEY (category_id, user_id) REFERENCES categories (id, user_id),
    CONSTRAINT chk_transaction_type CHECK (type IN ('EXPENSE', 'INCOME', 'LEND', 'BORROW', 'TRANSFER')),
    CONSTRAINT chk_transaction_amount CHECK (amount > 0),
    CONSTRAINT chk_transaction_status CHECK (status IN ('POSTED', 'REVERSED')),
    CONSTRAINT chk_transaction_revision CHECK (revision >= 0)
);
CREATE INDEX idx_transaction_user_date ON financial_transactions (user_id, transaction_date, id);
CREATE INDEX idx_transaction_user_type_date ON financial_transactions (user_id, type, transaction_date);
CREATE INDEX idx_transaction_user_amount ON financial_transactions (user_id, amount);
CREATE INDEX idx_transaction_user_source ON financial_transactions (user_id, source_account_id);
CREATE INDEX idx_transaction_user_destination ON financial_transactions (user_id, destination_account_id);
CREATE INDEX idx_transaction_user_person ON financial_transactions (user_id, person_account_id);
CREATE INDEX idx_transaction_user_category ON financial_transactions (user_id, category_id);

CREATE TABLE account_entries (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    transaction_id BIGINT NOT NULL,
    account_id BIGINT NOT NULL,
    signed_amount DECIMAL(19, 2) NOT NULL,
    revision INT NOT NULL,
    entry_kind VARCHAR(30) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT fk_entry_transaction FOREIGN KEY (transaction_id, user_id) REFERENCES financial_transactions (id, user_id),
    CONSTRAINT fk_entry_account FOREIGN KEY (account_id, user_id) REFERENCES accounts (id, user_id),
    CONSTRAINT uk_entry_revision_account_kind UNIQUE (transaction_id, revision, account_id, entry_kind),
    CONSTRAINT chk_entry_nonzero CHECK (signed_amount <> 0),
    CONSTRAINT chk_entry_revision CHECK (revision >= 0),
    CONSTRAINT chk_entry_kind CHECK (entry_kind IN ('POST', 'CORRECTION_REVERSAL', 'CORRECTION_POST', 'REVERSAL'))
);
CREATE INDEX idx_entry_user_account ON account_entries (user_id, account_id, id);
CREATE INDEX idx_entry_user_transaction ON account_entries (user_id, transaction_id, revision);

CREATE TABLE transaction_revisions (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    transaction_id BIGINT NOT NULL,
    revision INT NOT NULL,
    snapshot TEXT NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT fk_revision_transaction FOREIGN KEY (transaction_id, user_id) REFERENCES financial_transactions (id, user_id),
    CONSTRAINT uk_transaction_revision UNIQUE (transaction_id, revision)
);

CREATE TABLE financial_write_requests (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    key_hash VARCHAR(64) NOT NULL,
    payload_hash VARCHAR(64) NOT NULL,
    response_body TEXT NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT fk_write_request_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT uk_write_request_key UNIQUE (user_id, key_hash)
);

CREATE TABLE transaction_dependencies (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    transaction_id BIGINT NOT NULL,
    dependency_type VARCHAR(50) NOT NULL,
    reference_key VARCHAR(128) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT fk_dependency_transaction FOREIGN KEY (transaction_id, user_id) REFERENCES financial_transactions (id, user_id),
    CONSTRAINT uk_transaction_dependency UNIQUE (transaction_id, dependency_type, reference_key)
);

CREATE TABLE financial_transaction_categories (
    user_id BIGINT NOT NULL,
    transaction_id BIGINT NOT NULL,
    category_id BIGINT NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT pk_transaction_category PRIMARY KEY (transaction_id, category_id),
    CONSTRAINT fk_history_transaction FOREIGN KEY (transaction_id, user_id) REFERENCES financial_transactions (id, user_id),
    CONSTRAINT fk_history_category FOREIGN KEY (category_id, user_id) REFERENCES categories (id, user_id)
);
CREATE INDEX idx_transaction_category_history ON financial_transaction_categories (user_id, category_id);