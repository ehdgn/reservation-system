-- 식당 목록과 인기 순위에 보일지. 체험 사장님마다 예시 가게를 하나씩 주므로, 모두 보이면 목록이 예시 가게로 가득 찬다.
-- 보이지 않는 가게도 주소를 알면 열고 예약할 수 있다
ALTER TABLE stores
    ADD COLUMN listed BOOLEAN NOT NULL DEFAULT TRUE AFTER booking_open_time;
