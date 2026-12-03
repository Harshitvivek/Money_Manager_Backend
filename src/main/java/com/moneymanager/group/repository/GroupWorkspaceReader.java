package com.moneymanager.group.repository;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class GroupWorkspaceReader {
    private final NamedParameterJdbcTemplate jdbc;

    public GroupWorkspaceReader(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record Event(long id, int source, long resourceId, String kind, String expenseKind, String status, String description,
                        String username, String displayName, BigDecimal amount, BigDecimal myShare, Instant createdAt) {}

    public record PositionEvent(long id, String type, Long expenseId, Long expenseRevision, Long settlementId,
                                Long debtorMembershipId, Long creditorMembershipId, BigDecimal amount, Instant createdAt) {}
    public record Decision(long id, String kind, long settlementId, long positionId, BigDecimal amount, Instant createdAt) {}
    public record LatestActivity(String kind, String status, String description, Instant createdAt) {}

    public Map<Long, LatestActivity> latestActivity(long userId, List<Long> groupIds) {
        if (groupIds.isEmpty()) return Map.of();
        Map<Long, LatestActivity> result = new HashMap<>();
        jdbc.query("""
                select group_id, event_kind, event_status, description, created_at from (
                    select events.*, row_number() over (partition by group_id
                        order by created_at desc, source desc, event_id desc) as row_num
                    from (
                        select r.group_id, r.id as event_id, 1 as source, r.change_kind as event_kind,
                            r.status as event_status, r.description, r.created_at
                        from group_expense_revisions r
                        join group_memberships m on m.group_id = r.group_id and m.user_id = :userId
                        where r.group_id in (:groupIds) and (m.status = 'ACTIVE' or r.author_membership_id = m.id
                            or exists (select 1 from group_expense_allocations a
                                where a.expense_id = r.expense_id and a.membership_id = m.id))
                        union all
                        select s.group_id, t.id as event_id, 2 as source, 'SETTLEMENT' as event_kind,
                            t.to_state as event_status, s.description, t.created_at
                        from group_settlement_transitions t
                        join group_settlements s on s.id = t.settlement_id and s.group_id = t.group_id
                        join group_memberships m on m.group_id = s.group_id and m.user_id = :userId
                        where s.group_id in (:groupIds) and (m.status = 'ACTIVE'
                            or s.debtor_membership_id = m.id or s.creditor_membership_id = m.id
                            or s.proposer_membership_id = m.id or s.responded_by_membership_id = m.id)
                    ) events
                ) ranked where row_num = 1
                """, new MapSqlParameterSource("userId", userId).addValue("groupIds", groupIds),
                rs -> { result.put(rs.getLong("group_id"), new LatestActivity(rs.getString("event_kind"),
                        rs.getString("event_status"), rs.getString("description"), rs.getTimestamp("created_at").toInstant())); });
        return result;
    }

    public Page<PositionEvent> positionActivity(long groupId, long positionId, Pageable page) {
        var params = new MapSqlParameterSource("groupId", groupId).addValue("positionId", positionId)
                .addValue("limit", page.getPageSize()).addValue("offset", page.getOffset());
        Long count = jdbc.queryForObject("select count(*) from group_financial_events where group_id = :groupId and position_id = :positionId",
                params, Long.class);
        List<PositionEvent> rows = jdbc.query("""
                select e.id, e.event_type, e.expense_id, e.expense_revision,
                       coalesce(r.settlement_id, cr.settlement_id) as settlement_id,
                       e.debtor_membership_id, e.creditor_membership_id, e.amount, e.created_at
                from group_financial_events e
                left join group_settlement_receipts r on r.id = e.settlement_receipt_id
                left join group_settlement_compensations c on c.id = e.settlement_compensation_id
                left join group_settlement_receipts cr on cr.id = c.original_receipt_id
                where e.group_id = :groupId and e.position_id = :positionId
                order by e.id desc limit :limit offset :offset
                """, params, (rs, row) -> new PositionEvent(rs.getLong("id"), rs.getString("event_type"),
                nullableLong(rs, "expense_id"), nullableLong(rs, "expense_revision"), nullableLong(rs, "settlement_id"),
                nullableLong(rs, "debtor_membership_id"), nullableLong(rs, "creditor_membership_id"),
                rs.getBigDecimal("amount"), rs.getTimestamp("created_at").toInstant()));
        return new PageImpl<>(rows, page, Objects.requireNonNull(count));
    }

    public Page<Decision> decisions(long groupId, long memberId, boolean manager, Pageable page) {
        var params = new MapSqlParameterSource("groupId", groupId).addValue("member", memberId)
                .addValue("manager", manager ? 1 : 0).addValue("limit", page.getPageSize()).addValue("offset", page.getOffset());
        String union = "select id, 'SETTLEMENT' as kind, id as settlement_id, position_id, amount, created_at "
                + "from group_settlements s where s.group_id = :groupId and " + eligible("s")
                + " union all select c.id, 'COMPENSATION' as kind, r.settlement_id, c.position_id, c.amount, c.created_at "
                + "from group_settlement_compensations c join group_settlement_receipts r on r.id = c.original_receipt_id "
                + "where c.group_id = :groupId and " + eligible("c");
        Long count = jdbc.queryForObject("select count(*) from (" + union + ") decisions", params, Long.class);
        List<Decision> rows = jdbc.query("select * from (" + union + ") decisions "
                + "order by created_at desc, kind, id desc limit :limit offset :offset", params,
                (rs, row) -> new Decision(rs.getLong("id"), rs.getString("kind"), rs.getLong("settlement_id"),
                        rs.getLong("position_id"), rs.getBigDecimal("amount"), rs.getTimestamp("created_at").toInstant()));
        return new PageImpl<>(rows, page, Objects.requireNonNull(count));
    }

    private static String eligible(String alias) {
        return """
                %1$s.state = 'PENDING' and %1$s.proposer_membership_id <> :member and
                ((%1$s.business_entity_id is null and
                  (%1$s.debtor_membership_id = :member or %1$s.creditor_membership_id = :member))
                 or (%1$s.business_entity_id is not null and
                    ((%1$s.represented_party = 'BUSINESS' and
                      coalesce(%1$s.debtor_membership_id, %1$s.creditor_membership_id) = :member)
                     or (%1$s.represented_party = 'MEMBER' and :manager = 1 and
                         coalesce(%1$s.debtor_membership_id, %1$s.creditor_membership_id) <> :member))))
                """.formatted(alias);
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    public List<Event> activity(long groupId, Long restrictedMember, long memberId, Instant beforeTime,
                                Integer beforeSource, Long beforeId, int limit) {
        MapSqlParameterSource params = new MapSqlParameterSource("groupId", groupId)
                .addValue("viewer", restrictedMember).addValue("member", memberId)
                .addValue("beforeTime", beforeTime == null ? null : Timestamp.from(beforeTime))
                .addValue("beforeSource", beforeSource).addValue("beforeId", beforeId).addValue("limit", limit);
        return jdbc.query("""
                select * from (
                    select r.id as event_id, 1 as source, r.expense_id as resource_id,
                        r.change_kind as event_kind, r.expense_kind, r.status as event_status, r.description,
                        gi.username, u.display_name,
                        case when :viewer is null or r.author_membership_id = :viewer then r.amount else null end as amount,
                        (select a.amount from group_expense_allocations a
                         where a.expense_id = r.expense_id and a.revision = r.revision and a.membership_id = :member) as my_share,
                        r.created_at
                    from group_expense_revisions r
                    join group_memberships actor on actor.id = r.actor_membership_id
                    join group_identities gi on gi.user_id = actor.user_id
                    join users u on u.id = actor.user_id
                    where r.group_id = :groupId and (:viewer is null or r.author_membership_id = :viewer
                        or exists (select 1 from group_expense_allocations a
                                   where a.expense_id = r.expense_id and a.membership_id = :viewer))
                    union all
                    select t.id as event_id, 2 as source, s.id as resource_id,
                        'SETTLEMENT' as event_kind, null as expense_kind, t.to_state as event_status, s.description,
                        gi.username, u.display_name, s.amount, null as my_share, t.created_at
                    from group_settlement_transitions t
                    join group_settlements s on s.id = t.settlement_id and s.group_id = t.group_id
                    left join group_memberships actor on actor.id = t.actor_membership_id
                    left join group_identities gi on gi.user_id = actor.user_id
                    left join users u on u.id = actor.user_id
                    where t.group_id = :groupId and t.settlement_id is not null
                        and (:viewer is null or s.debtor_membership_id = :viewer or s.creditor_membership_id = :viewer
                             or s.proposer_membership_id = :viewer or s.responded_by_membership_id = :viewer)
                ) timeline
                where (:beforeTime is null or created_at < :beforeTime
                    or (created_at = :beforeTime and source < :beforeSource)
                    or (created_at = :beforeTime and source = :beforeSource and event_id < :beforeId))
                order by created_at desc, source desc, event_id desc
                limit :limit
                """, params, (rs, row) -> new Event(rs.getLong("event_id"), rs.getInt("source"),
                rs.getLong("resource_id"), rs.getString("event_kind"), rs.getString("expense_kind"), rs.getString("event_status"),
                rs.getString("description"), rs.getString("username"), rs.getString("display_name"),
                rs.getBigDecimal("amount"), rs.getBigDecimal("my_share"), rs.getTimestamp("created_at").toInstant()));
    }
}
