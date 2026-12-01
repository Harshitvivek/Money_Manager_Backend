package com.moneymanager.group.controller;

import com.moneymanager.common.exception.ApiException;
import com.moneymanager.common.exception.ErrorCode;
import com.moneymanager.transaction.service.FinancialIdempotencyStore.StoredResponse;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

final class GroupRequests {
    static final int DEFAULT_SIZE = 20;
    static final int MAX_SIZE = 100;

    private GroupRequests() {}

    static Long user(Long userId) {
        if (userId == null) throw new ApiException(HttpStatus.FORBIDDEN, ErrorCode.ACCESS_DENIED, "Access denied");
        return userId;
    }

    static Pageable page(Integer page, Integer size) {
        int p = page == null ? 0 : page;
        int s = size == null ? DEFAULT_SIZE : size;
        if (p < 0 || s < 1 || s > MAX_SIZE)
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.BAD_REQUEST,
                    "page must be >= 0 and size between 1 and " + MAX_SIZE);
        return PageRequest.of(p, s);
    }

    static ResponseEntity<String> stored(StoredResponse stored) {
        return ResponseEntity.status(stored.status()).contentType(MediaType.APPLICATION_JSON).body(stored.body());
    }
}
