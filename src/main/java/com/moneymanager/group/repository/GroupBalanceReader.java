package com.moneymanager.group.repository;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/** Database-paged positions and page-scoped member aggregates. */
@Repository
public class GroupBalanceReader {
    private final NamedParameterJdbcTemplate jdbc;

    public GroupBalanceReader(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record Position(Long id, String kind, long revision, Long lower, Long higher, Long employee,
                           Long business, BigDecimal signed) {}

    public record BusinessTotals(BigDecimal liability, BigDecimal receivable) {}

    public Page<Position> positions(Long groupId, Long memberId, boolean outstandingOnly, Pageable pageable) {
        return positions(groupId, memberId, outstandingOnly, pageable, null);
    }

    public Page<Position> positions(Long groupId, Long memberId, boolean outstandingOnly, Pageable pageable, Long positionId) {
        MapSqlParameterSource params = new MapSqlParameterSource("groupId", groupId)
                .addValue("limit", pageable.getPageSize()).addValue("offset", pageable.getOffset());
        String memberFilter = "";
        if (memberId != null) {
            params.addValue("memberId", memberId);
            memberFilter = " and (p.lower_membership_id = :memberId or p.higher_membership_id = :memberId"
                    + " or p.employee_membership_id = :memberId)";
        }
        if (positionId != null) {
            params.addValue("positionId", positionId);
            memberFilter += " and p.id = :positionId";
        }
        String grouped = """
                select p.id, p.kind, p.revision, p.lower_membership_id, p.higher_membership_id,
                       p.employee_membership_id, p.business_entity_id,
                       coalesce(sum(case when e.id is null then 0
                           when (p.kind = 'BUSINESS_CLAIM' and e.debtor_membership_id is null)
                             or e.debtor_membership_id = p.lower_membership_id then e.amount
                           else -e.amount end), 0) as signed_amount
                from group_positions p left join group_financial_events e on e.position_id = p.id
                where p.group_id = :groupId
                """ + memberFilter + "\n" + """
                group by p.id, p.kind, p.revision, p.lower_membership_id, p.higher_membership_id,
                         p.employee_membership_id, p.business_entity_id
                """ + (outstandingOnly ? " having signed_amount <> 0 " : "");
        Long count = jdbc.queryForObject("select count(*) from (" + grouped + ") selected_positions", params, Long.class);
        List<Position> rows = jdbc.query(grouped + """
                order by p.lower_membership_id, p.higher_membership_id, p.employee_membership_id, p.id
                limit :limit offset :offset
                """, params, (rs, row) -> new Position(rs.getLong("id"), rs.getString("kind"), rs.getLong("revision"),
                nullableLong(rs, "lower_membership_id"), nullableLong(rs, "higher_membership_id"),
                nullableLong(rs, "employee_membership_id"), nullableLong(rs, "business_entity_id"),
                rs.getBigDecimal("signed_amount")));
        return new PageImpl<>(rows, pageable, Objects.requireNonNull(count));
    }

    public Map<Long, BigDecimal> paid(Long groupId, List<Long> memberIds) {
        if (memberIds.isEmpty()) return Map.of();
        return sums("""
                select author_membership_id as member_id, sum(amount) as amount from group_expenses
                where group_id = :groupId and status = 'POSTED' and author_membership_id in (:memberIds)
                group by author_membership_id
                """, groupId, memberIds);
    }

    public Map<Long, BigDecimal> share(Long groupId, List<Long> memberIds) {
        if (memberIds.isEmpty()) return Map.of();
        return sums("""
                select a.membership_id as member_id, sum(a.amount) as amount
                from group_expense_allocations a join group_expenses e
                  on e.id = a.expense_id and e.revision = a.revision
                where e.group_id = :groupId and a.group_id = :groupId
                  and e.status = 'POSTED' and a.membership_id in (:memberIds)
                group by a.membership_id
                """, groupId, memberIds);
    }

    public Map<Long, BigDecimal> net(Long groupId, List<Long> memberIds) {
        if (memberIds.isEmpty()) return Map.of();
        return sums("""
                select member_id, sum(amount) as amount from (
                    select debtor_membership_id as member_id, -sum(amount) as amount
                    from group_financial_events where group_id = :groupId and debtor_membership_id in (:memberIds)
                    group by debtor_membership_id
                    union all
                    select creditor_membership_id as member_id, sum(amount) as amount
                    from group_financial_events where group_id = :groupId and creditor_membership_id in (:memberIds)
                    group by creditor_membership_id
                ) member_events group by member_id
                """, groupId, memberIds);
    }

    public Map<Long, BigDecimal> netForMemberships(List<Long> groupIds, List<Long> memberIds) {
        if (memberIds.isEmpty()) return Map.of();
        Map<Long, BigDecimal> result = new HashMap<>();
        jdbc.query("""
                select member_id, sum(amount) as amount from (
                    select debtor_membership_id as member_id, -sum(amount) as amount
                    from group_financial_events where group_id in (:groupIds) and debtor_membership_id in (:memberIds)
                    group by debtor_membership_id
                    union all
                    select creditor_membership_id as member_id, sum(amount) as amount
                    from group_financial_events where group_id in (:groupIds) and creditor_membership_id in (:memberIds)
                    group by creditor_membership_id
                ) member_events group by member_id
                """, new MapSqlParameterSource("memberIds", memberIds).addValue("groupIds", groupIds),
                rs -> { result.put(rs.getLong("member_id"), rs.getBigDecimal("amount")); });
        return result;
    }

    public BusinessTotals businessTotals(Long groupId) {
        return jdbc.queryForObject("""
                select coalesce(sum(case when signed_amount > 0 then signed_amount else 0 end), 0) as liability,
                       coalesce(sum(case when signed_amount < 0 then -signed_amount else 0 end), 0) as receivable
                from (
                    select p.id, coalesce(sum(case when e.id is null then 0
                        when e.debtor_membership_id is null then e.amount else -e.amount end), 0) as signed_amount
                    from group_positions p left join group_financial_events e on e.position_id = p.id
                    where p.group_id = :groupId and p.kind = 'BUSINESS_CLAIM'
                    group by p.id
                ) claims
                """, new MapSqlParameterSource("groupId", groupId),
                (rs, row) -> new BusinessTotals(rs.getBigDecimal("liability"), rs.getBigDecimal("receivable")));
    }

    private Map<Long, BigDecimal> sums(String sql, Long groupId, List<Long> memberIds) {
        Map<Long, BigDecimal> result = new HashMap<>();
        jdbc.query(sql, new MapSqlParameterSource("groupId", groupId).addValue("memberIds", memberIds),
                rs -> { result.put(rs.getLong("member_id"), rs.getBigDecimal("amount")); });
        return result;
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }
}
