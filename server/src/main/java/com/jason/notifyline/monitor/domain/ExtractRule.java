package com.jason.notifyline.monitor.domain;

/**
 * {@code extract_rules} 陣列裡的一條規則：取值位置 + 模板引用用的名稱。
 *
 * <p>純值物件，供 {@code JsonExtractor} / {@code HtmlExtractor} / {@code MessageTemplate}
 * 使用。{@link ApiMonitor#getExtractRules()} 仍是 JSONB 原文的 {@code String}——反序列化與
 * 驗證由使用端負責。
 *
 * <p>位置的寫法依監控的 {@link ResponseFormat} 二選一：{@code JSON} 用 {@code pointer}，
 * {@code HTML} 用 {@code selector}（可再加 {@code attribute}）。沒用到的欄位恆為
 * {@code null}，由 {@code AdminService} 在存檔與試跑前擋掉混用。V8 之前寫入的
 * {@code {"name","pointer"}} 列缺少的欄位讀出來就是 {@code null}，不需要轉換。
 *
 * @param name      模板佔位符引用的鍵，如 {@code {{value.status}}} 中的 {@code status}
 *                  （限 {@code [A-Za-z0-9_]{1,32}}，驗證由使用端負責）
 * @param pointer   RFC 6901 JsonPointer，例如 {@code /data/0/status}
 * @param selector  CSS 選擇器，例如 {@code #order-status}
 * @param attribute 要取的屬性名稱；{@code null} = 取元素的文字
 */
public record ExtractRule(String name, String pointer, String selector, String attribute) {

    /** {@code JSON} 監控的規則。 */
    public ExtractRule(String name, String pointer) {
        this(name, pointer, null, null);
    }
}
