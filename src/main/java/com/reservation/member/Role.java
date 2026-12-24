package com.reservation.member;

public enum Role {
    CUSTOMER,
    OWNER,
    ADMIN // 서비스 운영자. 가입으로는 될 수 없고 DB에서 직접 바꾼다 (README)
}
