-- 식당 로고. 가게마다 하나. stores에 두면 가게를 읽을 때마다 그림 파일까지 읽으므로 따로 둔다.
-- 로고를 바꾸면 행을 고치지 않고 새로 넣어 번호(id)가 바뀐다. 주소에 번호가 들어가 브라우저가 옛 로고를 계속 보여주지 않는다
CREATE TABLE store_logos (
    id       BIGINT     NOT NULL AUTO_INCREMENT,
    store_id BIGINT     NOT NULL,
    content  MEDIUMBLOB NOT NULL,
    PRIMARY KEY (id),
    -- 두 개가 되지 않게 막고, 가게 목록이 파일을 읽지 않고 이 인덱스에서 번호만 찾게 한다
    CONSTRAINT uk_store_logos_store UNIQUE (store_id),
    CONSTRAINT fk_store_logos_store FOREIGN KEY (store_id) REFERENCES stores (id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;
