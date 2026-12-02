package com.moneymanager.personal.repository;

import com.moneymanager.personal.dto.PersonalDebtResponses.OriginKind;
import com.moneymanager.personal.dto.PersonalDebtResponses.PersonalDebt;
import com.moneymanager.personal.dto.PersonalDebtResponses.PersonalDebtPage;
import com.moneymanager.personal.entity.DebtDirection;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/** One globally ordered owner-scoped page across direct positions and legacy loans. */
@Repository
public class PersonalDebtPageReader {
    private final NamedParameterJdbcTemplate jdbc;

    public PersonalDebtPageReader(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private static final String REPAID = """
            coalesce((select sum(r.amount) from repayments r
              join financial_transactions rt on rt.id = r.repayment_transaction_id and rt.user_id = r.user_id
              where r.user_id = t.user_id and r.original_transaction_id = t.id and rt.status = 'POSTED'), 0)
            """;

    public PersonalDebtPage list(Long userId, Long personAccountId, Boolean open, OriginKind kind, int page, int size) {
        if (kind == OriginKind.GROUP) return new PersonalDebtPage(List.of(), page, size, 0, 0);
        MapSqlParameterSource params = new MapSqlParameterSource("userId", userId)
                .addValue("limit", size).addValue("offset", (long) page * size);
        String personFilterDirect = "";
        String personFilterLoan = "";
        if (personAccountId != null) {
            params.addValue("personId", personAccountId);
            personFilterDirect = " and o.person_account_id = :personId ";
            personFilterLoan = " and t.person_account_id = :personId ";
        }
        List<String> branches = new ArrayList<>();
        if (kind == null || kind == OriginKind.DIRECT) {
            branches.add("""
                    select concat('origin:', o.id) as debt_ref, 0 as origin_order, op.id as operation_id,
                           op.transaction_id, o.person_account_id, a.name as person_name,
                           o.position_revision, op.revision as source_revision, op.transaction_date,
                           coalesce((select sum(e.signed_amount) from personal_debt_events e
                              where e.user_id = o.user_id and e.origin_id = o.id), 0) as signed_amount,
                           abs(coalesce((select sum(e.signed_amount) from personal_debt_events e
                              where e.user_id = o.user_id and e.origin_id = o.id and e.event_kind <> 'PAYMENT'), 0)) as basis
                    from personal_debt_origins o
                    join personal_operations op on op.id = o.operation_id and op.user_id = o.user_id
                    join accounts a on a.id = o.person_account_id and a.user_id = o.user_id
                    where o.user_id = :userId
                    """ + personFilterDirect);
        }
        if (kind == null || kind == OriginKind.LEGACY_LOAN) {
            String loanFilter = " from financial_transactions t where t.user_id = :userId "
                    + "and t.status = 'POSTED' and t.type in ('LEND', 'BORROW') " + personFilterLoan;
            Long invalid = jdbc.queryForObject("select count(*) from (select t.id " + loanFilter
                    + " and (t.person_account_id is null or " + REPAID + " > t.amount)) invalid_loans", params, Long.class);
            if (Objects.requireNonNull(invalid) > 0)
                throw new IllegalStateException("A legacy loan has no person account or repayments exceed its amount");
            branches.add("""
                    select concat('loan:', t.id) as debt_ref, 2 as origin_order, null as operation_id,
                           t.id as transaction_id, t.person_account_id, a.name as person_name,
                           null as position_revision, null as source_revision, t.transaction_date,
                           (case when t.type = 'LEND' then 1 else -1 end) *
                    """ + " (t.amount - " + REPAID + ") as signed_amount, t.amount as basis "
                    + "from financial_transactions t join accounts a on a.id = t.person_account_id and a.user_id = t.user_id "
                    + "where t.user_id = :userId and t.status = 'POSTED' and t.type in ('LEND', 'BORROW') "
                    + personFilterLoan);
        }
        String from = " from (" + String.join(" union all ", branches) + ") debts ";
        if (open != null) from += open ? " where signed_amount <> 0 " : " where signed_amount = 0 ";
        Long count = jdbc.queryForObject("select count(*) " + from, params, Long.class);
        List<PersonalDebt> items = jdbc.query("select * " + from
                + " order by transaction_date desc, origin_order, transaction_id desc, debt_ref limit :limit offset :offset",
                params, (rs, row) -> {
                    BigDecimal signed = rs.getBigDecimal("signed_amount").setScale(2);
                    DebtDirection direction = signed.signum() > 0 ? DebtDirection.RECEIVABLE
                            : signed.signum() < 0 ? DebtDirection.PAYABLE : DebtDirection.SETTLED;
                    return new PersonalDebt(rs.getString("debt_ref"),
                            rs.getInt("origin_order") == 0 ? OriginKind.DIRECT : OriginKind.LEGACY_LOAN,
                            rs.getObject("operation_id", Long.class), rs.getLong("transaction_id"),
                            rs.getLong("person_account_id"), rs.getString("person_name"), null, null,
                            rs.getObject("position_revision", Integer.class), rs.getObject("source_revision", Integer.class),
                            direction, rs.getBigDecimal("basis").setScale(2), signed,
                            rs.getDate("transaction_date").toLocalDate());
                });
        long total = Objects.requireNonNull(count);
        return new PersonalDebtPage(items, page, size, total, (int) Math.min(Integer.MAX_VALUE, (total + size - 1) / size));
    }
}
