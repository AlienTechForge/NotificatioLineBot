-- =====================================================================
--  V8 - 監控的回應格式（JSON / HTML）
--
--  設計依據：Docs/plan/adr/0014-監控支援-HTML-回應.md
--
--  既有監控全部落在預設值 JSON，行為不變。加欄位用常數預設值，PostgreSQL
--  不會重寫整張表；兩條 CHECK 對既有列恆成立。
--  舊版程式不認得這個欄位也能照常寫入（NOT NULL 但有預設值），回退安全。
-- =====================================================================

ALTER TABLE api_monitor ADD COLUMN response_format VARCHAR(8) NOT NULL DEFAULT 'JSON';

ALTER TABLE api_monitor ADD CONSTRAINT api_monitor_format_chk
    CHECK (response_format IN ('JSON', 'HTML'));

-- HTML 整頁雜湊會被 token、時間戳、廣告洗版，只允許比對抽出的欄位。
ALTER TABLE api_monitor ADD CONSTRAINT api_monitor_html_mode_chk
    CHECK (response_format <> 'HTML' OR compare_mode = 'EXTRACTED');

COMMENT ON COLUMN api_monitor.response_format IS
    '預期的回應格式：JSON（JsonPointer 取值）或 HTML（CSS 選擇器取值）。由使用者明確設定，'
    '不依 Content-Type 自動判斷——JSON API 臨時回 200 的 HTML 登入頁時仍應失敗。';
COMMENT ON COLUMN api_monitor.extract_rules IS
    '[{"name","pointer","selector","attribute"}]。JSON 監控用 pointer（RFC 6901），'
    'HTML 監控用 selector（CSS 選擇器）與選填的 attribute；沒用到的欄位為 null 或省略。';
