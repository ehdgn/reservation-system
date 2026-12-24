-- 멈춘 환불을 운영자가 보고 처리한다
ALTER TABLE payments
    -- 마지막으로 실패한 이유. 로그를 뒤지지 않고 화면에서 보고 판단한다
    ADD COLUMN refund_error VARCHAR(500) NULL AFTER next_refund_at,
    -- 카카오페이로 돌려줄 수 없어 운영자가 직접 돌려준 경우의 기록. 돈에 대한 일이라 누가 어떻게 했는지 남긴다
    ADD COLUMN refund_note VARCHAR(200) NULL AFTER refund_error,
    ADD COLUMN refund_handled_by BIGINT NULL AFTER refund_note,
    ADD CONSTRAINT fk_payments_refund_handled_by FOREIGN KEY (refund_handled_by) REFERENCES members (id);
