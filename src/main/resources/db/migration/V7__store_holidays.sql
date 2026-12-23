-- 가게가 쉬기로 한 날짜 (명절, 임시 휴무). 매주 쉬는 요일은 store_closed_days
CREATE TABLE store_holidays (
    store_id     BIGINT NOT NULL,
    holiday_date DATE   NOT NULL,
    PRIMARY KEY (store_id, holiday_date),
    CONSTRAINT fk_store_holidays_store FOREIGN KEY (store_id) REFERENCES stores (id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;
