package com.moneymanager.group.service;

import com.moneymanager.common.exception.ApiException;
import com.moneymanager.common.exception.ErrorCode;
import com.moneymanager.group.repository.GroupBalanceReader;
import com.moneymanager.group.repository.GroupWorkspaceReader;
import com.moneymanager.group.repository.GroupWorkspaceReader.Event;
import com.moneymanager.group.repository.GroupWorkspaceReader.Decision;
import com.moneymanager.group.repository.GroupWorkspaceReader.PositionEvent;
import com.moneymanager.group.repository.GroupPositionRepository;
import com.moneymanager.group.dto.GroupDtos.PageResponse;
import com.moneymanager.group.dto.GroupDtos.GroupResponse;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class GroupWorkspaceService {
    private final GroupAccess access;
    private final GroupWorkspaceReader reader;
    private final GroupBalanceReader balances;
    private final GroupPositionRepository positions;
    private final GroupService groups;

    public GroupWorkspaceService(GroupAccess access, GroupWorkspaceReader reader, GroupBalanceReader balances,
                                 GroupPositionRepository positions, GroupService groups) {
        this.access = access;
        this.reader = reader;
        this.balances = balances;
        this.positions = positions;
        this.groups = groups;
    }

    public record Cursor(Instant time, int source, long id) {}
    public record Activity(List<Event> items, Cursor next) {}
    public record MyBalance(BigDecimal netOutstanding) {}
    public record OverviewItem(GroupResponse group, BigDecimal netOutstanding, GroupWorkspaceReader.LatestActivity latestActivity) {}

    public PageResponse<OverviewItem> overview(long userId, Pageable page) {
        var result = groups.list(userId, page);
        var amounts = balances.netForMemberships(result.items().stream().map(GroupResponse::id).toList(),
                result.items().stream().map(g -> g.myMembership().id()).toList());
        var activity = reader.latestActivity(userId, result.items().stream().map(GroupResponse::id).toList());
        var items = result.items().stream().map(g -> new OverviewItem(g,
                amounts.getOrDefault(g.myMembership().id(), BigDecimal.ZERO), activity.get(g.id()))).toList();
        return new PageResponse<>(items, result.page(), result.size(), result.totalElements(), result.totalPages());
    }

    public Activity activity(long userId, long groupId, Instant beforeTime, Integer beforeSource, Long beforeId, int size) {
        boolean cursor = beforeTime != null && beforeSource != null && beforeId != null;
        if (size < 1 || size > 100 || (!cursor && (beforeTime != null || beforeSource != null || beforeId != null))
                || (cursor && (beforeSource < 1 || beforeSource > 2 || beforeId < 1))) {
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.BAD_REQUEST, "Invalid activity cursor or page size");
        }
        return access.read(() -> {
            var membership = access.access(groupId, userId).membership();
            List<Event> rows = reader.activity(groupId, membership.isActive() ? null : membership.getId(),
                    membership.getId(), beforeTime, beforeSource, beforeId, size + 1);
            boolean more = rows.size() > size;
            List<Event> items = more ? rows.subList(0, size) : rows;
            Event last = items.isEmpty() ? null : items.get(items.size() - 1);
            return new Activity(items, more ? new Cursor(last.createdAt(), last.source(), last.id()) : null);
        });
    }

    public MyBalance myBalance(long userId, long groupId) {
        return access.read(() -> {
            long member = access.access(groupId, userId).membership().getId();
            return new MyBalance(balances.net(groupId, List.of(member)).getOrDefault(member, BigDecimal.ZERO));
        });
    }

    public PageResponse<PositionEvent> positionActivity(long userId, long groupId, long positionId, Pageable page) {
        return access.read(() -> {
            var member = access.access(groupId, userId).membership();
            var position = positions.findByIdAndGroupId(positionId, groupId).orElseThrow(GroupWorkspaceService::positionNotFound);
            if (!member.isActive() && !Long.valueOf(member.getId()).equals(position.getLowerMembershipId())
                    && !Long.valueOf(member.getId()).equals(position.getHigherMembershipId())
                    && !Long.valueOf(member.getId()).equals(position.getEmployeeMembershipId())) throw positionNotFound();
            var result = reader.positionActivity(groupId, positionId, page);
            return PageResponse.of(result, result.getContent());
        });
    }

    public PageResponse<Decision> decisions(long userId, long groupId, Pageable page) {
        return access.read(() -> {
            var member = access.access(groupId, userId).membership();
            var result = reader.decisions(groupId, member.getId(), member.isManager(), page);
            return PageResponse.of(result, result.getContent());
        });
    }

    private static ApiException positionNotFound() {
        return new ApiException(HttpStatus.NOT_FOUND, ErrorCode.GROUP_POSITION_NOT_FOUND, "This balance was not found");
    }
}
