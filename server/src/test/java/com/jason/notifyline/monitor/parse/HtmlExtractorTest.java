package com.jason.notifyline.monitor.parse;

import com.jason.notifyline.common.ApiException;
import com.jason.notifyline.common.ErrorCode;
import com.jason.notifyline.monitor.domain.ExtractRule;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("HtmlExtractor")
class HtmlExtractorTest {

    private static ExtractRule rule(String name, String selector, String attribute) {
        return new ExtractRule(name, null, selector, attribute);
    }

    private static String valueOf(String html, String selector, String attribute) {
        return HtmlExtractor.extract(html, List.of(rule("v", selector, attribute))).values().get("v");
    }

    // ------------------------------------------------------------ 取值

    @Test
    @DisplayName("取元素文字，頭尾去空白")
    void text_isTrimmed() {
        assertThat(valueOf("<span id=\"order-status\"> 待發貨\n </span>", "#order-status", null)).isEqualTo("待發貨");
    }

    @Test
    @DisplayName("含子元素文字，連續空白併為一個空格")
    void text_includesDescendantsAndCollapsesWhitespace() {
        assertThat(valueOf("<div class=\"s\">狀態：<b>已 \n 發貨</b></div>", ".s", null)).isEqualTo("狀態：已 發貨");
    }

    @Test
    @DisplayName("pre 與不斷行空格也正規化")
    void text_normalizesPreAndNbsp() {
        assertThat(valueOf("<pre id=\"s\">\n 已 \n\t 發貨 </pre>", "#s", null)).isEqualTo("已 發貨");
        assertThat(valueOf("<p id=\"s\">&nbsp;已&nbsp; &nbsp;發貨&nbsp;</p>", "#s", null)).isEqualTo("已 發貨");
    }

    @Test
    @DisplayName("符合多個元素時取文件順序的第一個，符合數照實回報")
    void multipleMatches_takesFirstInDocumentOrder() {
        String html = "<div><p class=\"s\">第一</p></div><p class=\"s\">第二</p><b class=\"t\">第三</b>";

        HtmlExtractor.Extraction extraction = HtmlExtractor.extract(html,
                List.of(rule("a", ".s", null), rule("b", ".t, .s", null)));

        assertThat(extraction.values()).containsEntry("a", "第一").containsEntry("b", "第一");
        assertThat(extraction.matchCounts()).containsEntry("a", 2).containsEntry("b", 3);
    }

    @Test
    @DisplayName("指定屬性時取屬性值，頭尾去空白，名稱不分大小寫")
    void attributeValue() {
        String html = "<input id=\"st\" value=\"SHIPPED\" data-status=\"2\" title=\" 已發貨 \">";

        assertThat(valueOf(html, "#st", "value")).isEqualTo("SHIPPED");
        assertThat(valueOf(html, "#st", "data-status")).isEqualTo("2");
        assertThat(valueOf(html, "#st", "title")).isEqualTo("已發貨");
        assertThat(valueOf(html, "#st", "DATA-Status")).isEqualTo("2");
    }

    @Test
    @DisplayName("沒有符合的元素或沒有該屬性：值為 null，明細依規則順序列出名稱與長度，不含內容")
    void unmatched_reportsNamesInRuleOrder() {
        String html = "<p id=\"ok\">SECRET-MARKER</p>";

        HtmlExtractor.Extraction extraction = HtmlExtractor.extract(html, List.of(
                rule("zeta", "#none", null), rule("fine", "#ok", null), rule("alpha", "#ok", "data-x")));

        assertThat(extraction.complete()).isFalse();
        assertThat(extraction.values()).containsEntry("zeta", null).containsEntry("alpha", null)
                .containsEntry("fine", "SECRET-MARKER");
        assertThat(extraction.matchCounts()).containsEntry("zeta", 0).containsEntry("fine", 1)
                .containsEntry("alpha", 1);
        assertThat(extraction.failureDetail())
                .isEqualTo("selector matched nothing: zeta,alpha; body length=" + html.length());
    }

    @Test
    @DisplayName("空文字與空屬性是有效值，不是沒取到")
    void emptyIsValid() {
        HtmlExtractor.Extraction extraction = HtmlExtractor.extract("<p id=\"s\" data-x=\"\"> \n </p>",
                List.of(rule("text", "#s", null), rule("attr", "#s", "data-x")));

        assertThat(extraction.complete()).isTrue();
        assertThat(extraction.values()).containsEntry("text", "").containsEntry("attr", "");
    }

    @Test
    @DisplayName("script 與 style 的內容不出現在文字裡")
    void scriptAndStyle_excluded() {
        String html = "<body><style>.a{color:red}</style>待發貨<script>alert('x')</script></body>";

        assertThat(valueOf(html, "body", null)).isEqualTo("待發貨");
    }

    @Test
    @DisplayName("NUL 字元不會流進值（PostgreSQL 的 JSONB 不接受）")
    void nulCharacter_neverReachesValue() {
        String html = "<p id=\"s\" title=\"待\u0000發貨\">待\u0000發貨</p>";

        assertThat(valueOf(html, "#s", null)).doesNotContain("\u0000");
        assertThat(valueOf(html, "#s", "title")).doesNotContain("\u0000");
    }

    @Test
    @DisplayName("萬用選擇器從 html 元素開始算，不把文件本身當成元素")
    void universalSelector_ignoresDocumentNode() {
        HtmlExtractor.Extraction extraction = HtmlExtractor.extract("<p>x</p>", List.of(rule("v", "*", null)));

        assertThat(extraction.matchCounts()).containsEntry("v", 4); // html、head、body、p
    }

    // ------------------------------------------------------------ 選擇器驗證

    @ParameterizedTest
    @ValueSource(strings = {"#order-status", "div.s > b:nth-child(2)", "[data-status=2]", "td:contains(待發貨) + td",
            "a[href^=https], main"})
    @DisplayName("一般的選擇器可以用")
    void validSelectors(String selector) {
        assertThatCode(() -> HtmlExtractor.compile(selector)).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "  \n", "div[", "##", ".", "div >", ":nope", ":nth-child(x)", "a,,b", "(", "[=x]"})
    @DisplayName("空白或語法不合法 → VALIDATION_ERROR")
    void invalidSelectors(String selector) {
        assertRejected(selector);
    }

    @Test
    @DisplayName("長度上限 500 字元")
    void lengthLimit() {
        assertThatCode(() -> HtmlExtractor.compile("a".repeat(500))).doesNotThrowAnyException();
        assertRejected("a".repeat(501));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "p:matches(a+)", "p:matchesOwn(a)", "p:matchesWholeText(a)", "p:matchesWholeOwnText(a)",
            "p:matchesAttr(a)", "p:MATCHES(a)", "p:MatchesOwn(a)", "[class~=x]", "div:has(p:matches(a))",
            "p:m\\61 tches(a)", "p:contains(a~=b)"})
    @DisplayName("正規表示式類的選擇器一律擋掉，含大小寫變化與跳脫寫法")
    void regexSelectors(String selector) {
        assertRejected(selector);
    }

    private static void assertRejected(String selector) {
        assertThatThrownBy(() -> HtmlExtractor.compile(selector))
                .isInstanceOfSatisfying(ApiException.class,
                        e -> assertThat(e.getCode()).isEqualTo(ErrorCode.VALIDATION_ERROR));
    }
}
