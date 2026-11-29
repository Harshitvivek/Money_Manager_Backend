package com.moneymanager.common.exception;

import java.util.Arrays;
import org.slf4j.Logger;
import org.springframework.core.NestedExceptionUtils;

public final class ExceptionDiagnostics {
    private ExceptionDiagnostics() {}

    public static void logFailure(Logger log, String operation, Exception exception) {
        Throwable cause = NestedExceptionUtils.getMostSpecificCause(exception);
        log.error("{} exceptionType={} causeType={}", operation, exception.getClass().getName(),
                cause.getClass().getName());
        if (log.isDebugEnabled()) {
            log.debug("{} sourceFrames={} causeFrames={}", operation,
                    Arrays.stream(exception.getStackTrace()).limit(8).toList(),
                    Arrays.stream(cause.getStackTrace()).limit(8).toList());
        }
    }
}