package com.jason.notifyline.monitor.fetch;

import com.jason.notifyline.monitor.MonitorProperties;
import com.jason.notifyline.monitor.domain.ResponseFormat;
import mockwebserver3.MockResponse;
import mockwebserver3.MockWebServer;
import okio.Buffer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/** {@link ApiFetcher} 對 {@code HTML} 監控的行為，以及 {@code JSON} 監控維持不變的部分。 */
@DisplayName("ApiFetcher（HTML）")
class ApiFetcherHtmlTest {

    private static final String PAGE = "<p id=\"s\">待發貨</p>";
    private static final MockWebServer SERVER = new MockWebServer();

    static {
        try {
            SERVER.start();
        } catch (IOException e) {
            throw new IllegalStateException("無法啟動打樁伺服器", e);
        }
    }

    @AfterAll
    static void stopServer() throws IOException {
        SERVER.close();
    }

    private static FetchResult fetch(ResponseFormat format, Duration readTimeout, int maxBodyBytes) {
        ApiFetcher fetcher = new ApiFetcher(new MonitorProperties(null, null, 0, null, null,
                Duration.ofSeconds(5), readTimeout, maxBodyBytes, null, 0, null, null));
        return fetcher.fetch(new ApiFetcher.FetchRequest(
                URI.create(SERVER.url("/page").toString()), "GET", null, Map.of(), format));
    }

    private static FetchResult fetchHtml() {
        return fetch(ResponseFormat.HTML, Duration.ofSeconds(5), 1_048_576);
    }

    private static FetchResult.Failure failure(FetchResult result) {
        assertThat(result).isInstanceOf(FetchResult.Failure.class);
        return (FetchResult.Failure) result;
    }

    private static MockResponse.Builder response(int status, String contentType, byte[] body) {
        MockResponse.Builder builder = new MockResponse.Builder().code(status).body(new Buffer().write(body));
        return contentType == null ? builder : builder.addHeader("Content-Type", contentType);
    }

    private static MockResponse.Builder response(int status, String contentType, String body) {
        return response(status, contentType, body.getBytes(StandardCharsets.UTF_8));
    }

    // ------------------------------------------------------------ Content-Type

    @ParameterizedTest
    @ValueSource(strings = {"text/html; charset=UTF-8", "TEXT/HTML", "application/xhtml+xml", "text/html",
            "Application/XHTML+xml ; charset=utf-8"})
    @DisplayName("HTML 監控接受 text/html 與 application/xhtml+xml，不分大小寫、忽略參數")
    void htmlContentTypes_accepted(String contentType) {
        SERVER.enqueue(response(200, contentType, PAGE).build());

        FetchResult result = fetchHtml();

        assertThat(result).isInstanceOf(FetchResult.Success.class);
        assertThat(((FetchResult.Success) result).body()).isEqualTo(PAGE);
    }

    @ParameterizedTest
    @ValueSource(strings = {"application/json", "text/plain", "application/xml", "application/rss+xml",
            "text/htmlx", "application/json; note=text/html"})
    @DisplayName("HTML 監控收到其他 Content-Type → NON_HTML_CONTENT_TYPE")
    void otherContentTypes_rejected(String contentType) {
        SERVER.enqueue(response(200, contentType, PAGE).build());

        FetchResult.Failure failure = failure(fetchHtml());

        assertThat(failure.reason()).isEqualTo(FetchResult.Reason.NON_HTML_CONTENT_TYPE);
        assertThat(failure.detail()).isEqualTo("content type: " + contentType);
        assertThat(failure.httpStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("HTML 監控收到沒有 Content-Type 的回應 → NON_HTML_CONTENT_TYPE")
    void missingContentType_rejected() {
        SERVER.enqueue(response(200, null, PAGE).build());

        FetchResult.Failure failure = failure(fetchHtml());

        assertThat(failure.reason()).isEqualTo(FetchResult.Reason.NON_HTML_CONTENT_TYPE);
        assertThat(failure.detail()).isEqualTo("content type: (none)");
    }

    @Test
    @DisplayName("JSON 監控收到 text/html：分類與訊息跟以前一模一樣")
    void jsonMonitor_stillRejectsHtml() {
        SERVER.enqueue(response(200, "text/html; charset=UTF-8", PAGE).build());

        FetchResult.Failure failure = failure(fetch(ResponseFormat.JSON, Duration.ofSeconds(5), 1_048_576));

        assertThat(failure.reason()).isEqualTo(FetchResult.Reason.NON_JSON_CONTENT_TYPE);
        assertThat(failure.detail()).isEqualTo("content type: text/html; charset=UTF-8");
        assertThat(failure.httpStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("沒指定格式的請求等於 JSON")
    void unspecifiedFormat_isJson() {
        SERVER.enqueue(response(200, "text/html", PAGE).build());

        assertThat(failure(fetch(null, Duration.ofSeconds(5), 1_048_576)).reason())
                .isEqualTo(FetchResult.Reason.NON_JSON_CONTENT_TYPE);
    }

    // ------------------------------------------------------------ 其他防護與 JSON 相同

    @Test
    @DisplayName("3xx → REDIRECT_NOT_ALLOWED，不跟隨")
    void redirect_notFollowed() {
        int before = SERVER.getRequestCount();
        SERVER.enqueue(response(302, "text/html", PAGE).addHeader("Location", SERVER.url("/next").toString()).build());

        FetchResult.Failure failure = failure(fetchHtml());

        assertThat(failure.reason()).isEqualTo(FetchResult.Reason.REDIRECT_NOT_ALLOWED);
        assertThat(failure.httpStatus()).isEqualTo(302);
        assertThat(SERVER.getRequestCount() - before).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"text/html", "text/plain", ""})
    @DisplayName("狀態碼 ≥ 400 → HTTP_ERROR，不論錯誤頁是什麼格式；Set-Cookie 照樣帶回")
    void errorStatus(String contentType) {
        SERVER.enqueue(response(404, contentType.isEmpty() ? null : contentType, PAGE)
                .addHeader("Set-Cookie", "sid=new; Path=/").build());

        FetchResult.Failure failure = failure(fetchHtml());

        assertThat(failure.reason()).isEqualTo(FetchResult.Reason.HTTP_ERROR);
        assertThat(failure.httpStatus()).isEqualTo(404);
        assertThat(failure.detail()).isEqualTo("HTTP 404");
        assertThat(failure.setCookieHeaders()).containsExactly("sid=new; Path=/");
    }

    @Test
    @DisplayName("大小上限以原始位元組計：剛好等於上限成功，多一個位元組 → BODY_TOO_LARGE")
    void bodyCap_countsRawBytes() {
        int utf8Bytes = PAGE.getBytes(StandardCharsets.UTF_8).length;
        assertThat(utf8Bytes).isGreaterThan(PAGE.length());

        SERVER.enqueue(response(200, "text/html", PAGE).build());
        assertThat(fetch(ResponseFormat.HTML, Duration.ofSeconds(5), utf8Bytes))
                .isInstanceOf(FetchResult.Success.class);

        SERVER.enqueue(response(200, "text/html", PAGE).build());
        assertThat(failure(fetch(ResponseFormat.HTML, Duration.ofSeconds(5), utf8Bytes - 1)).reason())
                .isEqualTo(FetchResult.Reason.BODY_TOO_LARGE);
    }

    @Test
    @DisplayName("逾時 → TIMEOUT")
    void slowServer_timesOut() {
        SERVER.enqueue(response(200, "text/html", PAGE).headersDelay(2, TimeUnit.SECONDS).build());

        assertThat(failure(fetch(ResponseFormat.HTML, Duration.ofMillis(200), 1_048_576)).reason())
                .isEqualTo(FetchResult.Reason.TIMEOUT);
    }

    // ------------------------------------------------------------ 解碼

    @Test
    @DisplayName("HTML 依標頭的 charset 解碼（細節見 HtmlDecoderTest）")
    void html_decodedByHeaderCharset() {
        SERVER.enqueue(response(200, "text/html; charset=Big5", PAGE.getBytes(Charset.forName("Big5"))).build());

        assertThat(((FetchResult.Success) fetchHtml()).body()).isEqualTo(PAGE);
    }

    @Test
    @DisplayName("JSON 一律 UTF-8，不看 charset 參數，BOM 原樣保留")
    void json_alwaysUtf8() {
        String json = "\uFEFF{\"s\":\"待發貨\"}";
        SERVER.enqueue(response(200, "application/json; charset=Big5", json).build());

        FetchResult result = fetch(ResponseFormat.JSON, Duration.ofSeconds(5), 1_048_576);

        assertThat(((FetchResult.Success) result).body()).isEqualTo(json);
    }
}
