-- 손님에게 보낼 메일. 예약을 취소하면서 바로 보내지 않고 여기에 적어 두면, 메일 서버가 멈춰도 취소는 되고 메일도 잊지 않는다.
-- 받는 주소와 내용은 저장하지 않고 보낼 때 예약에서 읽는다 (정규화)
CREATE TABLE notices (
    id              BIGINT      NOT NULL AUTO_INCREMENT,
    reservation_id  BIGINT      NOT NULL,
    type            VARCHAR(20) NOT NULL,
    status          VARCHAR(20) NOT NULL,
    attempts        INT         NOT NULL,
    next_attempt_at DATETIME(6) NOT NULL,
    created_at      DATETIME(6) NOT NULL,
    updated_at      DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    -- 같은 예약에 같은 알림을 두 번 만들지 않는다. reservation_id 외래키 인덱스 역할도 함
    CONSTRAINT uk_notices_reservation_type UNIQUE (reservation_id, type),
    -- 보내기 작업이 10초마다 실행하는 WHERE status = 'PENDING' AND next_attempt_at <= :now. 대부분은 SENT라 전체를 훑지 않게 한다
    INDEX idx_notices_status_next (status, next_attempt_at),
    CONSTRAINT fk_notices_reservation FOREIGN KEY (reservation_id) REFERENCES reservations (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;
