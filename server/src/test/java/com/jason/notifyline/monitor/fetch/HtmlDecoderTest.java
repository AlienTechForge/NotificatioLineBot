package com.jason.notifyline.monitor.fetch;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/** 解碼順序：BOM → Content-Type 的 charset → {@code <meta>} → UTF-8。 */
@DisplayName("HtmlDecoder")
class HtmlDecoderTest {

    private static final Charset BIG5 = Charset.forName("Big5");
    private static final String BODY = "<p id=\"s\">待發貨</p>";

    private static byte[] withPrefix(byte[] body, int... prefix) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int b : prefix) {
            out.write(b);
        }
        out.writeBytes(body);
        return out.toByteArray();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "text/html; charset=Big5", "text/html;charset=big5", "text/html; Charset=\"Big5\"",
            "text/html; charset='Big5'", "text/html; boundary=x; charset=Big5"})
    @DisplayName("Content-Type 的 charset：大小寫、引號、參數順序都認得")
    void headerCharset(String contentType) {
        assertThat(HtmlDecoder.decode(BODY.getBytes(BIG5), contentType)).isEqualTo(BODY);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "<meta charset=\"big5\">",
            "<META CHARSET=Big5>",
            "<meta http-equiv=\"Content-Type\" content=\"text/html; charset=big5\">",
            "<meta charset=\"foo\"><meta charset=\"big5\">"})
    @DisplayName("標頭沒有 charset 時看頁面的 meta 宣告")
    void metaCharset(String meta) {
        String html = "<html><head>" + meta + "</head><body>" + BODY + "</body></html>";

        assertThat(HtmlDecoder.decode(html.getBytes(BIG5), "text/html")).isEqualTo(html);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"text/html", "text/html; charset=", "text/html; charset=foo", "text/html; charset=!!"})
    @DisplayName("都沒有可用的宣告時用 UTF-8；不支援或不合法的 charset 不會失敗")
    void fallsBackToUtf8(String contentType) {
        assertThat(HtmlDecoder.decode(BODY.getBytes(StandardCharsets.UTF_8), contentType)).isEqualTo(BODY);
    }

    @Test
    @DisplayName("標頭的 charset 不支援時改看 meta")
    void unsupportedHeaderCharset_usesMeta() {
        String html = "<meta charset=\"big5\">" + BODY;

        assertThat(HtmlDecoder.decode(html.getBytes(BIG5), "text/html; charset=foo")).isEqualTo(html);
    }

    @Test
    @DisplayName("標頭優先於 meta")
    void headerBeatsMeta() {
        String html = "<meta charset=\"iso-8859-1\">" + BODY;

        assertThat(HtmlDecoder.decode(html.getBytes(BIG5), "text/html; charset=Big5")).isEqualTo(html);
    }

    @Test
    @DisplayName("BOM 優先於標頭與 meta，且不留在結果裡")
    void bomBeatsEverything() {
        String html = "<meta charset=\"big5\">" + BODY;

        assertThat(HtmlDecoder.decode(
                withPrefix(html.getBytes(StandardCharsets.UTF_8), 0xEF, 0xBB, 0xBF), "text/html; charset=Big5"))
                .isEqualTo(html);
        assertThat(HtmlDecoder.decode(
                withPrefix(html.getBytes(StandardCharsets.UTF_16LE), 0xFF, 0xFE), null)).isEqualTo(html);
        assertThat(HtmlDecoder.decode(
                withPrefix(html.getBytes(StandardCharsets.UTF_16BE), 0xFE, 0xFF), null)).isEqualTo(html);
    }

    @Test
    @DisplayName("meta 宣告 UTF-16 一律當 UTF-8：讀得到這個宣告就不可能真的是 UTF-16")
    void metaUtf16_treatedAsUtf8() {
        String html = "<meta charset=\"utf-16\">" + BODY;

        assertThat(HtmlDecoder.decode(html.getBytes(StandardCharsets.UTF_8), "text/html")).isEqualTo(html);
    }

    @Test
    @DisplayName("空內容回空字串")
    void emptyBody() {
        assertThat(HtmlDecoder.decode(new byte[0], "text/html")).isEmpty();
    }
}
