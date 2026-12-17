-- 증분 동기화가 1분마다 최근 변경만 찾도록 조건별 부분 인덱스를 둔다.
CREATE INDEX idx_trade_active_updated_at
    ON trade (updated_at)
    WHERE is_deleted = false;

CREATE INDEX idx_trade_deleted_deleted_at
    ON trade (deleted_at)
    WHERE is_deleted = true;
