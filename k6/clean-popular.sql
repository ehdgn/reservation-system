-- seed-popular.sql이 만든 데이터만 지운다. 측정 전용 DB에서만 실행한다
DELETE r FROM reservations r JOIN time_slots t ON t.id = r.time_slot_id JOIN stores s ON s.id = t.store_id WHERE s.name LIKE '측정 식당%';
DELETE t FROM time_slots t JOIN stores s ON s.id = t.store_id WHERE s.name LIKE '측정 식당%';
DELETE FROM stores WHERE name LIKE '측정 식당%';
