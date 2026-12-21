-- 7주차 결제. 이 시점까지 payments에 쓰는 코드가 없어 비어 있으므로 NOT NULL 칸을 기본값 없이 추가해도 된다
ALTER TABLE payments
    -- 결제 시도마다 만드는 주문번호(UUID). tid는 결제 준비 응답을 받아야 알 수 있어서, 준비 요청에 넣는 콜백 주소에는 쓸 수 없다
    ADD COLUMN order_id VARCHAR(36) NOT NULL AFTER reservation_id,
    -- 돌려주기로 한 금액. canceled_amount(실제로 돌려준 금액)와 다른 사실이라 따로 둔다
    ADD COLUMN refund_amount INT NOT NULL DEFAULT 0 AFTER amount,
    -- 결제 콜백마다 주문번호로 조회
    ADD CONSTRAINT uk_payments_order_id UNIQUE (order_id),
    -- 결제 뒤처리 작업이 10초마다 실행하는 WHERE status = 'REFUND_PENDING' OR (status IN (...) AND updated_at <= :staleBefore)
    ADD INDEX idx_payments_status_updated (status, updated_at);
