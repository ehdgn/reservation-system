-- 알림함. 메일로 보내던 알림을 사이트에서도 보여주므로, 손님이 읽은 시각을 함께 둔다. NULL이면 아직 읽지 않은 알림.
-- 누구의 알림인지는 저장하지 않고 예약에서 읽는다 (정규화). 한 손님의 예약은 많지 않아 reservations.member_id 외래키 인덱스로 찾는다
ALTER TABLE notices
    ADD COLUMN read_at DATETIME(6) NULL AFTER type;

-- 알림함이 생기기 전에 메일로 보낸 것이 새 알림처럼 보이지 않게 한다
UPDATE notices SET read_at = updated_at;
