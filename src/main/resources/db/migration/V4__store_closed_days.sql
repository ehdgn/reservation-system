-- 가게가 매주 쉬는 요일 (MONDAY ... SUNDAY). 한 칸에 "월,화"로 이어 쓰지 않고 요일마다 한 줄 (정규화).
-- 가게에 딸린 설정이라 가게를 지우면 함께 지운다
CREATE TABLE store_closed_days (
    store_id    BIGINT      NOT NULL,
    day_of_week VARCHAR(20) NOT NULL,
    PRIMARY KEY (store_id, day_of_week),
    CONSTRAINT fk_store_closed_days_store FOREIGN KEY (store_id) REFERENCES stores (id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;
