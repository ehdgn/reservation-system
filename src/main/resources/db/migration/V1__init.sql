-- docs/ERD.md v0.2 기준. 테이블명은 복수형 (MEMBER는 MySQL 8 예약어라 members로 통일)

CREATE TABLE members (
    id               BIGINT       NOT NULL AUTO_INCREMENT,
    email            VARCHAR(255) NOT NULL,
    password_hash    VARCHAR(100) NOT NULL,
    name             VARCHAR(50)  NOT NULL,
    phone            VARCHAR(20)  NOT NULL,
    role             VARCHAR(20)  NOT NULL,
    restricted_until DATETIME(6)  NULL,
    created_at       DATETIME(6)  NOT NULL,
    updated_at       DATETIME(6)  NOT NULL,
    PRIMARY KEY (id),
    -- 로그인할 때마다 이메일로 조회, 중복 가입 방지
    CONSTRAINT uk_members_email UNIQUE (email)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE stores (
    id                       BIGINT       NOT NULL AUTO_INCREMENT,
    owner_id                 BIGINT       NOT NULL,
    name                     VARCHAR(100) NOT NULL,
    address                  VARCHAR(255) NOT NULL,
    phone                    VARCHAR(20)  NOT NULL,
    open_time                TIME         NOT NULL,
    close_time               TIME         NOT NULL,
    slot_interval_minutes    INT          NOT NULL,
    default_capacity         INT          NOT NULL,
    max_party_size           INT          NOT NULL,
    deposit_per_person       INT          NOT NULL,
    booking_open_days_before INT          NOT NULL,
    booking_open_time        TIME         NOT NULL,
    created_at               DATETIME(6)  NOT NULL,
    updated_at               DATETIME(6)  NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT fk_stores_owner FOREIGN KEY (owner_id) REFERENCES members (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE time_slots (
    id         BIGINT      NOT NULL AUTO_INCREMENT,
    store_id   BIGINT      NOT NULL,
    slot_date  DATE        NOT NULL,
    start_time TIME        NOT NULL,
    capacity   INT         NOT NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    -- 가게 날짜별 슬롯 조회(가장 잦은 조회) + 같은 슬롯 중복 생성 방지. store_id 외래키 인덱스 역할도 함
    CONSTRAINT uk_time_slots_store_date_time UNIQUE (store_id, slot_date, start_time),
    CONSTRAINT fk_time_slots_store FOREIGN KEY (store_id) REFERENCES stores (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE reservations (
    id              BIGINT      NOT NULL AUTO_INCREMENT,
    member_id       BIGINT      NOT NULL,
    time_slot_id    BIGINT      NOT NULL,
    party_size      INT         NOT NULL,
    status          VARCHAR(20) NOT NULL,
    deposit_amount  INT         NOT NULL,
    hold_expires_at DATETIME(6) NOT NULL,
    created_at      DATETIME(6) NOT NULL,
    updated_at      DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    -- 예약할 때마다 실행하는 정원 합계 쿼리, 사장님 예약 현황 조회. time_slot_id 외래키 인덱스 역할도 함
    INDEX idx_reservations_slot_status (time_slot_id, status),
    -- 만료 스케줄러가 1분마다 실행하는 WHERE status = 'HOLD' AND hold_expires_at <= :now
    INDEX idx_reservations_status_expires (status, hold_expires_at),
    CONSTRAINT fk_reservations_member FOREIGN KEY (member_id) REFERENCES members (id),
    CONSTRAINT fk_reservations_time_slot FOREIGN KEY (time_slot_id) REFERENCES time_slots (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE payments (
    id              BIGINT      NOT NULL AUTO_INCREMENT,
    reservation_id  BIGINT      NOT NULL,
    tid             VARCHAR(50) NOT NULL,
    status          VARCHAR(20) NOT NULL,
    amount          INT         NOT NULL,
    canceled_amount INT         NOT NULL DEFAULT 0,
    approved_at     DATETIME(6) NULL,
    canceled_at     DATETIME(6) NULL,
    created_at      DATETIME(6) NOT NULL,
    updated_at      DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    -- 카카오페이 승인 콜백에서 tid로 조회, 콜백 중복 처리 방지
    CONSTRAINT uk_payments_tid UNIQUE (tid),
    CONSTRAINT fk_payments_reservation FOREIGN KEY (reservation_id) REFERENCES reservations (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;
