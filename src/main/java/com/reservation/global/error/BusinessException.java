package com.reservation.global.error;

import lombok.Getter;

@Getter
public class BusinessException extends RuntimeException {

    private final ErrorCode errorCode;
    private final String details;

    public BusinessException(ErrorCode errorCode, String details) {
        super(errorCode.name() + ": " + details);
        this.errorCode = errorCode;
        this.details = details;
    }
}
