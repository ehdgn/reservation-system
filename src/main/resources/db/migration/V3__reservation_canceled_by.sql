-- 누가 취소했는지 손님과 사장님 화면에 보여주려고 저장한다 (CUSTOMER, OWNER).
-- NULL은 취소되지 않았거나 이 칸이 생기기 전에 취소된 예약. 예전 기록은 누가 취소했는지 알 수 없어 채우지 않는다
ALTER TABLE reservations
    ADD COLUMN canceled_by VARCHAR(20) NULL AFTER status;
