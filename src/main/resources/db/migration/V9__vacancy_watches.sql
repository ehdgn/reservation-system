-- 마감된 시간대에 자리가 나면 알려 달라는 신청. 기다리는 동안만 있고, 알림을 보내면 지운다 (보낸 기록은 notices에 남는다)
CREATE TABLE vacancy_watches (
    id           BIGINT      NOT NULL AUTO_INCREMENT,
    time_slot_id BIGINT      NOT NULL,
    member_id    BIGINT      NOT NULL,
    party_size   INT         NOT NULL,
    created_at   DATETIME(6) NOT NULL,
    updated_at   DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    -- 한 손님이 같은 시간대에 한 번만. 5초마다 시간대별 신청을 찾는 조회와 time_slot_id 외래키 인덱스 역할도 함.
    -- 시간대를 앞에 둔 이유: InnoDB는 인덱스 순서대로 외래키를 확인하며 부모 행을 잠근다. 예약(시간대 → 회원)과 순서가 같아야 데드락이 없다
    CONSTRAINT uk_vacancy_watches_slot_member UNIQUE (time_slot_id, member_id),
    -- 내 신청 목록
    INDEX idx_vacancy_watches_member (member_id),
    CONSTRAINT fk_vacancy_watches_time_slot FOREIGN KEY (time_slot_id) REFERENCES time_slots (id),
    CONSTRAINT fk_vacancy_watches_member FOREIGN KEY (member_id) REFERENCES members (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

-- 빈자리 알림에는 예약이 없다. 그래서 알림이 가리키는 것은 예약 또는 시간대 중 하나다.
-- member_id는 예약에서도 알 수 있어 반정규화다. 예약과 시간대 두 쪽을 거쳐 받는 사람을 찾으면 인덱스를 쓰지 못해,
-- 알림 25만 건에서 안 읽은 개수 세기가 약 130ms 걸렸다 (이 칸으로 찾으면 0.03ms). 화면을 열 때마다 하는 조회다. 예약의 주인은 바뀌지 않아 어긋날 일도 없다
ALTER TABLE notices
    MODIFY COLUMN reservation_id BIGINT NULL,
    ADD COLUMN time_slot_id BIGINT NULL AFTER reservation_id,
    ADD COLUMN member_id BIGINT NULL AFTER time_slot_id;

UPDATE notices n JOIN reservations r ON r.id = n.reservation_id SET n.member_id = r.member_id;

ALTER TABLE notices
    MODIFY COLUMN member_id BIGINT NOT NULL,
    -- 시간대를 먼저 두는 이유는 위와 같다
    ADD INDEX idx_notices_time_slot (time_slot_id),
    ADD INDEX idx_notices_member (member_id),
    ADD CONSTRAINT fk_notices_time_slot FOREIGN KEY (time_slot_id) REFERENCES time_slots (id),
    ADD CONSTRAINT fk_notices_member FOREIGN KEY (member_id) REFERENCES members (id),
    ADD CONSTRAINT ck_notices_target CHECK ((reservation_id IS NULL) <> (time_slot_id IS NULL));
