-- 인기 식당 조회 측정용 데이터: 가게 1,000곳, 시간대 10만 개, 예약 20만 건 (그중 최근 30일이 절반).
-- 측정 전용 DB(loadtest)에서만 실행한다: k6/run.sh가 띄운 mysql 컨테이너
SET SESSION cte_max_recursion_depth = 300000;
SET @owner = (SELECT MIN(id) FROM members WHERE role = 'OWNER');
SET @customer = (SELECT MIN(id) FROM members WHERE role = 'CUSTOMER');

INSERT INTO stores (owner_id, name, address, phone, open_time, close_time, slot_interval_minutes, stay_minutes, default_capacity, max_party_size,
                    deposit_per_person, booking_open_days_before, booking_open_time, created_at, updated_at)
WITH RECURSIVE n AS (SELECT 1 i UNION ALL SELECT i + 1 FROM n WHERE i < 1000)
SELECT @owner, CONCAT('측정 식당 ', i), '서울', '02-000-0000', '11:00', '22:00', 60, 60, 20, 6, 5000, 14, '10:00', NOW(6), NOW(6) FROM n;

SET @first = LAST_INSERT_ID();
INSERT INTO time_slots (store_id, slot_date, start_time, capacity, created_at, updated_at)
WITH RECURSIVE n AS (SELECT 0 i UNION ALL SELECT i + 1 FROM n WHERE i < 99999)
SELECT s.id, CURDATE() - INTERVAL (n.i DIV 10000) DAY, SEC_TO_TIME(39600 + (n.i DIV 1000 % 10) * 3600), 20, NOW(6), NOW(6)
FROM n JOIN (SELECT id, ROW_NUMBER() OVER (ORDER BY id) - 1 AS rn FROM stores WHERE name LIKE '측정 식당%') s ON s.rn = n.i % 1000;

INSERT INTO reservations (member_id, time_slot_id, party_size, status, deposit_amount, hold_expires_at, created_at, updated_at)
WITH RECURSIVE n AS (SELECT 1 i UNION ALL SELECT i + 1 FROM n WHERE i < 200000)
SELECT @customer, t.id, 2, ELT(1 + n.i % 4, 'VISITED', 'VISITED', 'CONFIRMED', 'CANCELED'), 10000, NOW(6), NOW(6) - INTERVAL (n.i % 60) DAY, NOW(6)
FROM n JOIN (SELECT id, ROW_NUMBER() OVER (ORDER BY id) AS rn FROM time_slots WHERE store_id IN (SELECT id FROM stores WHERE name LIKE '측정 식당%')) t
  ON t.rn = 1 + FLOOR(POW((n.i * 7919 % 100003) / 100003, 2) * 99999);
ANALYZE TABLE stores, time_slots, reservations;
-- 이 예약들은 정원을 지키지 않는다. 오픈 부하 테스트를 다시 하려면 먼저 지운다 (k6/clean-popular.sql)
