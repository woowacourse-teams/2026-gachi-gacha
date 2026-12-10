SET LOCAL lock_timeout = '2s';

ALTER TABLE trade
    ADD COLUMN search_revision BIGINT NOT NULL DEFAULT 1;
