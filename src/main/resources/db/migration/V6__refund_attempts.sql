-- 환불이 계속 실패하면 간격을 늘려 가며 다시 시도하고, 정해진 횟수를 넘으면 REFUND_FAILED로 멈춘다
ALTER TABLE payments
    ADD COLUMN refund_attempts INT NOT NULL DEFAULT 0 AFTER canceled_amount,
    -- 다음에 환불을 시도할 시각. 환불할 것이 없으면 NULL
    ADD COLUMN next_refund_at DATETIME(6) NULL AFTER refund_attempts;

-- 이미 환불을 기다리던 결제가 새 조건(next_refund_at <= :now)에서 빠지지 않게 채운다
UPDATE payments SET next_refund_at = updated_at WHERE status IN ('REFUND_PENDING', 'REFUNDING');
