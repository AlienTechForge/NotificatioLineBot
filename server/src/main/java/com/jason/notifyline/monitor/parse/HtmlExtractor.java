package com.jason.notifyline.monitor.parse;

import com.jason.notifyline.common.ApiException;
import com.jason.notifyline.common.ErrorCode;
import com.jason.notifyline.monitor.domain.ExtractRule;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Evaluator;
import org.jsoup.select.Selector;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 用 CSS 選擇器從 HTML 取值，與 {@link JsonExtractor} 並列。見
 * {@code Docs/plan/11-API監控輪詢設計.md} §6。
 *
 * <p>沒有狀態、沒有依賴，所以是靜態方法而不是 bean。jsoup 只拿來解析<strong>已經抓下來</strong>
 * 的字串：不執行腳本、不載入外部資源。<strong>絕不可使用 jsoup 的連線功能</strong>
 * （{@code Jsoup.connect} 之類）——那會繞過 {@code OutboundUrlGuard}。
 */
public final class HtmlExtractor {

    private static final int MAX_SELECTOR_LENGTH = 500;

    /** 含不斷行空格（{@code &nbsp;}）：網頁排版常用它，看起來跟一般空白沒有差別。 */
    private static final Pattern WHITESPACE = Pattern.compile("[\\s\\u00A0]+");

    private HtmlExtractor() {
    }

    /**
     * 依序取出每條規則的值。
     *
     * @throws ApiException 選擇器語法不合法（{@code VALIDATION_ERROR}）——存檔時就會擋掉，
     *                       這裡是縱深防禦
     */
    public static Extraction extract(String html, List<ExtractRule> rules) {
        Document document = Jsoup.parse(html);
        Map<String, String> values = new LinkedHashMap<>();
        Map<String, Integer> matchCounts = new LinkedHashMap<>();
        List<String> unmatched = new ArrayList<>();
        for (ExtractRule rule : rules) {
            // 文件本身也會被 `*` 之類的選擇器選到，但它不是頁面上的元素。
            List<Element> elements = document.select(compile(rule.selector())).stream()
                    .filter(element -> !(element instanceof Document))
                    .toList();
            String value = elements.isEmpty() ? null : valueOf(elements.getFirst(), rule.attribute());
            values.put(rule.name(), value);
            matchCounts.put(rule.name(), elements.size());
            if (value == null) {
                unmatched.add(rule.name());
            }
        }
        return new Extraction(values, matchCounts, unmatched, html.length());
    }

    /**
     * 編譯並檢查選擇器。
     *
     * <p>擋掉正規表示式類的語法（{@code :matches…}、{@code [attr~=regex]}），避免一個寫壞的
     * 表示式讓工作執行緒卡死。先看原始字串，再看編譯結果的字串形式——CSS 允許用跳脫字元
     * 寫名稱（{@code :m\61 tches(…)}），只看原始字串擋不住。
     *
     * @throws ApiException 空白、太長、語法不合法或用了不支援的語法（{@code VALIDATION_ERROR}）
     */
    public static Evaluator compile(String selector) {
        if (selector == null || selector.isBlank()) {
            throw invalid("CSS 選擇器不可空白");
        }
        if (selector.length() > MAX_SELECTOR_LENGTH) {
            throw invalid("CSS 選擇器最多 " + MAX_SELECTOR_LENGTH + " 個字元");
        }
        rejectRegex(selector);
        Evaluator evaluator;
        try {
            evaluator = Selector.evaluatorOf(selector);
        } catch (IllegalStateException | IllegalArgumentException e) {
            // SelectorParseException 是前者的子類別；空的 id、壞掉的數字等走後者。
            throw invalid("CSS 選擇器語法不正確：" + selector);
        }
        rejectRegex(evaluator.toString());
        return evaluator;
    }

    private static void rejectRegex(String selector) {
        if (selector.toLowerCase(Locale.ROOT).contains(":matches") || selector.contains("~=")) {
            throw invalid("CSS 選擇器不支援 :matches 系列與 ~=（正規表示式比對），文字比對請改用 :contains()");
        }
    }

    private static ApiException invalid(String message) {
        return new ApiException(ErrorCode.VALIDATION_ERROR, message);
    }

    /** 元素的文字，或指定屬性的值；元素沒有該屬性時回 {@code null}。 */
    private static String valueOf(Element element, String attribute) {
        if (attribute == null) {
            return WHITESPACE.matcher(element.text()).replaceAll(" ").strip();
        }
        // 走 attributes() 而不是 element.attr()：後者對 "abs:" 開頭的名稱有特殊處理。
        return element.attributes().hasKeyIgnoreCase(attribute)
                ? element.attributes().getIgnoreCase(attribute).strip()
                : null;
    }

    /**
     * @param values      規則名稱 → 值，依規則順序；沒取到的值為 {@code null}，空字串是有效值
     * @param matchCounts 規則名稱 → 符合的元素數，依規則順序
     * @param unmatched   沒取到值的規則名稱，依規則順序
     * @param bodyLength  解碼後的內容長度（字元）
     */
    public record Extraction(Map<String, String> values, Map<String, Integer> matchCounts,
                             List<String> unmatched, int bodyLength) {

        public Extraction {
            values = Collections.unmodifiableMap(new LinkedHashMap<>(values));
            matchCounts = Collections.unmodifiableMap(new LinkedHashMap<>(matchCounts));
            unmatched = List.copyOf(unmatched);
        }

        public boolean complete() {
            return unmatched.isEmpty();
        }

        /** 失敗明細。只含規則名稱與長度，<strong>不含回應內容</strong>。 */
        public String failureDetail() {
            return "selector matched nothing: " + String.join(",", unmatched) + "; body length=" + bodyLength;
        }
    }
}
