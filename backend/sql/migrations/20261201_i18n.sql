BEGIN;

ALTER TABLE users ADD COLUMN IF NOT EXISTS preferred_locale VARCHAR(5)
    CHECK (preferred_locale IN ('zh-CN', 'en-US'));

ALTER TABLE ai_reports ADD COLUMN IF NOT EXISTS locale VARCHAR(5)
    NOT NULL DEFAULT 'zh-CN' CHECK (locale IN ('zh-CN', 'en-US'));

COMMIT;
