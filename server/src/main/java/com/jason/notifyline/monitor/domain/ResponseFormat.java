package com.jason.notifyline.monitor.domain;

import com.fasterxml.jackson.annotation.JsonCreator;

/**
 * 監控預期目標回傳的格式。見 {@code Docs/plan/adr/0014-監控支援-HTML-回應.md}。
 *
 * <p>這是<strong>使用者明確設定</strong>的欄位，刻意不依回應的 Content-Type 自動判斷：
 * JSON API 臨時回一個 HTTP 200 的 HTML 登入頁、維護頁或防火牆頁時，正確結果仍然是
 * 「失敗」，不是「內容變了」。
 */
public enum ResponseFormat {

    /** JSON API。用 JsonPointer 取值，三種 {@link CompareMode} 都可用。 */
    JSON,

    /**
     * 一般網頁。用 CSS 選擇器取值，只能搭配 {@link CompareMode#EXTRACTED}
     * （{@code api_monitor_html_mode_chk}）——整頁雜湊會被 token、時間戳洗版。
     */
    HTML;

    /** 只接受名稱。少了這個，Jackson 會把數字當成列舉的序號，{@code 1} 就變成 HTML。 */
    @JsonCreator
    static ResponseFormat of(String name) {
        return valueOf(name);
    }
}
