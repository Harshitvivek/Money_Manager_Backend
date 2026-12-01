CREATE INDEX idx_group_expense_report_status_date
    ON group_expenses (group_id, status, transaction_date, id);

CREATE INDEX idx_group_expense_report_category_date
    ON group_expenses (group_id, group_category_id, status, transaction_date, id);

CREATE INDEX idx_group_expense_dashboard_recent
    ON group_expenses (group_id, updated_at, id);

CREATE INDEX idx_group_settlement_receipt_report_date
    ON group_settlement_receipts (group_id, transaction_date, id);

CREATE INDEX idx_group_settlement_comp_report_date
    ON group_settlement_compensations (group_id, state, transaction_date, id);
