package com.moneymanager.repayment.service;

import com.moneymanager.common.exception.ApiException;
import com.moneymanager.common.exception.ErrorCode;
import com.moneymanager.repayment.dto.RepaymentResponses.*;
import com.moneymanager.repayment.entity.Repayment;
import com.moneymanager.repayment.repository.RepaymentRepository;
import com.moneymanager.transaction.entity.FinancialTransaction;
import com.moneymanager.transaction.entity.TransactionStatus;
import com.moneymanager.transaction.entity.TransactionType;
import com.moneymanager.transaction.repository.FinancialTransactionRepository;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RepaymentService {
    private final RepaymentRepository repayments;
    private final FinancialTransactionRepository transactions;
    private final Clock clock = Clock.systemUTC();

    public RepaymentService(RepaymentRepository repayments, FinancialTransactionRepository transactions) {
        this.repayments = repayments;
        this.transactions = transactions;
    }

    @Transactional(readOnly = true)
    public RepaymentResponse get(Long userId, Long repaymentId) {
        Repayment repayment = repayments.findByIdAndUserId(repaymentId, userId).orElseThrow(() ->
                error(HttpStatus.NOT_FOUND, ErrorCode.REPAYMENT_NOT_FOUND, "Repayment not found"));
        return response(repayment);
    }

    @Transactional(readOnly = true)
    public RepaymentPage list(Long userId, Long originalId, Pageable pageable) {
        Page<Repayment> page;
        if (originalId == null) {
            page = repayments.findByUserId(userId, pageable);
        } else {
            FinancialTransaction original = transactions.findByIdAndUserId(originalId, userId).orElseThrow(() ->
                    error(HttpStatus.NOT_FOUND, ErrorCode.ORIGINAL_TRANSACTION_NOT_FOUND, "Original transaction not found"));
            if (original.getType() != TransactionType.LEND && original.getType() != TransactionType.BORROW)
                throw error(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_REPAYMENT_TRANSACTION, "Original transaction must be a loan");
            page = repayments.findByUserIdAndOriginalTransactionId(userId, originalId, pageable);
        }
        return new RepaymentPage(page.getContent().stream().map(this::response).toList(), page.getNumber(),
                page.getSize(), page.getTotalElements(), page.getTotalPages());
    }

    @Transactional(readOnly = true)
    public OutstandingPage outstanding(Long userId, String typeValue, Long personId, String statusValue,
                                       LocalDate dueDate, Boolean overdue, Pageable pageable) {
        TransactionType type = parseType(typeValue);
        OutstandingStatus status = parseStatus(statusValue);
        LocalDate today = LocalDate.now(clock);
        Specification<FinancialTransaction> specification = (root, query, builder) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(builder.equal(root.get("user").get("id"), userId));
            predicates.add(builder.equal(root.get("status"), TransactionStatus.POSTED));
            predicates.add(root.get("type").in(TransactionType.LEND, TransactionType.BORROW));
            if (type != null) predicates.add(builder.equal(root.get("type"), type));
            if (personId != null) predicates.add(builder.equal(root.get("personAccount").get("id"), personId));
            if (dueDate != null) predicates.add(builder.equal(root.get("dueDate"), dueDate));
            Subquery<BigDecimal> repaymentTotal = query.subquery(BigDecimal.class);
            Root<Repayment> repayment = repaymentTotal.from(Repayment.class);
            repaymentTotal.select(builder.coalesce(builder.sum(repayment.<BigDecimal>get("amount")), BigDecimal.ZERO))
                    .where(builder.equal(repayment.get("user").get("id"), userId),
                            builder.equal(repayment.get("originalTransaction").get("id"), root.get("id")),
                            builder.equal(repayment.get("repaymentTransaction").get("status"), TransactionStatus.POSTED));
            Expression<BigDecimal> amount = root.get("amount");
            if (status == OutstandingStatus.ACTIVE) {
                predicates.add(builder.equal(repaymentTotal, BigDecimal.ZERO));
            } else if (status == OutstandingStatus.PARTIALLY_REPAID) {
                predicates.add(builder.greaterThan(repaymentTotal, BigDecimal.ZERO));
                predicates.add(builder.lessThan(repaymentTotal, amount));
            } else if (status == OutstandingStatus.FULLY_REPAID) {
                predicates.add(builder.equal(repaymentTotal, amount));
            }
            if (overdue != null) {
                Predicate overduePredicate = builder.and(builder.isNotNull(root.get("dueDate")),
                        builder.lessThan(root.get("dueDate"), today), builder.lessThan(repaymentTotal, amount));
                if (overdue) {
                    predicates.add(overduePredicate);
                } else {
                    predicates.add(builder.or(builder.isNull(root.get("dueDate")),
                            builder.greaterThanOrEqualTo(root.get("dueDate"), today),
                            builder.greaterThanOrEqualTo(repaymentTotal, amount)));
                }
            }
            return builder.and(predicates.toArray(Predicate[]::new));
        };
        Page<FinancialTransaction> page = transactions.findAll(specification, pageable);
        List<Long> ids = page.getContent().stream().map(FinancialTransaction::getId).toList();
        Map<Long, BigDecimal> totals = new HashMap<>();
        if (!ids.isEmpty()) {
            repayments.totalsForOriginals(userId, ids).forEach(row -> totals.put((Long) row[0], (BigDecimal) row[1]));
        }
        List<OutstandingResponse> items = page.getContent().stream()
                .map(original -> outstandingResponse(original, totals.getOrDefault(original.getId(), BigDecimal.ZERO), today))
                .toList();
        return new OutstandingPage(items, page.getNumber(), page.getSize(), page.getTotalElements(), page.getTotalPages());
    }

    private OutstandingResponse outstandingResponse(FinancialTransaction original, BigDecimal paid, LocalDate today) {
        BigDecimal remaining = OutstandingCalculator.remaining(original.getAmount(), paid);
        OutstandingStatus status = remaining.signum() == 0 ? OutstandingStatus.FULLY_REPAID
                : paid.signum() == 0 ? OutstandingStatus.ACTIVE : OutstandingStatus.PARTIALLY_REPAID;
        boolean overdue = remaining.signum() > 0 && original.getDueDate() != null && original.getDueDate().isBefore(today);
        return new OutstandingResponse(original.getId(), original.getType(), original.getAmount(), paid, remaining,
                original.getPersonAccount().getId(), original.getPersonAccount().getName(), original.getTransactionDate(),
                original.getDueDate(), status, overdue);
    }

    public record LoanTotals(BigDecimal lent, BigDecimal borrowed, BigDecimal received, BigDecimal repaid,
                             BigDecimal receivable, BigDecimal payable) {}

    @Transactional(readOnly = true)
    public LoanTotals loanTotals(Long userId) {
        Map<TransactionType, BigDecimal> originals = new HashMap<>();
        transactions.loanTotals(userId).forEach(row -> originals.put((TransactionType) row[0], (BigDecimal) row[1]));
        Map<TransactionType, BigDecimal> paid = new HashMap<>();
        repayments.totalsByLoanType(userId).forEach(row -> paid.put((TransactionType) row[0], (BigDecimal) row[1]));
        BigDecimal lent = originals.getOrDefault(TransactionType.LEND, BigDecimal.ZERO);
        BigDecimal borrowed = originals.getOrDefault(TransactionType.BORROW, BigDecimal.ZERO);
        BigDecimal received = paid.getOrDefault(TransactionType.LEND, BigDecimal.ZERO);
        BigDecimal repaid = paid.getOrDefault(TransactionType.BORROW, BigDecimal.ZERO);
        return new LoanTotals(lent, borrowed, received, repaid,
                OutstandingCalculator.remaining(lent, received), OutstandingCalculator.remaining(borrowed, repaid));
    }

    private RepaymentResponse response(Repayment repayment) {
        FinancialTransaction transaction = repayment.getRepaymentTransaction();
        Long accountId = transaction.getType() == TransactionType.REPAYMENT_RECEIVED
                ? transaction.getDestinationAccount().getId() : transaction.getSourceAccount().getId();
        return new RepaymentResponse(repayment.getId(), repayment.getOriginalTransaction().getId(), transaction.getId(),
                transaction.getType(), repayment.getAmount(), accountId, transaction.getPersonAccount().getId(),
                repayment.getTransactionDate(), repayment.getDescription(), repayment.getCreatedAt());
    }

    private TransactionType parseType(String value) {
        if (value == null) return null;
        if (value.equals("LEND")) return TransactionType.LEND;
        if (value.equals("BORROW")) return TransactionType.BORROW;
        throw error(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_REPAYMENT_TRANSACTION, "Loan type must be LEND or BORROW");
    }

    private OutstandingStatus parseStatus(String value) {
        if (value == null) return null;
        try {
            return OutstandingStatus.valueOf(value);
        } catch (IllegalArgumentException exception) {
            throw error(HttpStatus.BAD_REQUEST, ErrorCode.BAD_REQUEST, "Invalid outstanding status");
        }
    }

    private ApiException error(HttpStatus status, ErrorCode code, String message) {
        return new ApiException(status, code, message);
    }
}