-- 예약을 "방문일 N일 전"에 하루치씩 열던 것을, 매달 정해진 날에 다음 달 치를 한꺼번에 여는 것으로 바꾼다.
-- 이미 있는 가게는 매달 1일로 옮긴다. 이번 달과 다음 달이 바로 열려 있어, 손님이 고를 수 있는 날짜가 갑자기 줄지 않는다
ALTER TABLE stores
    ADD COLUMN booking_open_day INT NOT NULL DEFAULT 1 AFTER deposit_per_person,
    DROP COLUMN booking_open_days_before;
-- 기본값은 옮길 때만 쓴다. 새 가게는 사장님이 고른 날을 반드시 넣는다
ALTER TABLE stores ALTER COLUMN booking_open_day DROP DEFAULT;
