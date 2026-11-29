ALTER TABLE financial_transactions DROP CONSTRAINT chk_transaction_type;
ALTER TABLE financial_transactions ADD CONSTRAINT chk_transaction_type CHECK (
    type IN ('EXPENSE', 'INCOME', 'LEND', 'BORROW', 'TRANSFER', 'REPAYMENT_RECEIVED', 'REPAYMENT_MADE')
);

CREATE TABLE repayments (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    original_transaction_id BIGINT NOT NULL,
    repayment_transaction_id BIGINT NOT NULL,
    amount DECIMAL(19, 2) NOT NULL,
    transaction_date DATE NOT NULL,
    description VARCHAR(500),
    created_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT fk_repayment_original FOREIGN KEY (original_transaction_id, user_id)
        REFERENCES financial_transactions (id, user_id),
    CONSTRAINT fk_repayment_transaction FOREIGN KEY (repayment_transaction_id, user_id)
        REFERENCES financial_transactions (id, user_id),
    CONSTRAINT uk_repayment_transaction UNIQUE (repayment_transaction_id),
    CONSTRAINT chk_repayment_amount CHECK (amount > 0),
    CONSTRAINT chk_repayment_distinct_transactions CHECK (original_transaction_id <> repayment_transaction_id)
);
CREATE INDEX idx_repayment_original ON repayments (user_id, original_transaction_id, id);
CREATE INDEX idx_repayment_date ON repayments (user_id, transaction_date, id);