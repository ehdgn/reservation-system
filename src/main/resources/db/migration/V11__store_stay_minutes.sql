-- 손님 한 팀의 이용 시간(분). 예약은 시작 시각부터 이 시간만큼 자리를 차지한다.
-- 이미 있는 가게는 예약 간격과 같게 두어 지금까지와 똑같이 센다 (겹치는 시간대가 없다)
ALTER TABLE stores ADD COLUMN stay_minutes INT NULL AFTER slot_interval_minutes;
UPDATE stores SET stay_minutes = slot_interval_minutes;
ALTER TABLE stores MODIFY COLUMN stay_minutes INT NOT NULL;
