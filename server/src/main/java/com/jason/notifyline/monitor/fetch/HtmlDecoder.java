package com.jason.notifyline.monitor.fetch;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * 把 HTML 的原始位元組解成文字。只給 {@code HTML} 監控用——{@code JSON} 一律 UTF-8。
 *
 * <p>順序：BOM → Content-Type 的 {@code charset} → 頁面 {@code <meta>} 宣告 → UTF-8。
 * 任何一步給了 JVM 不支援或不合法的名稱就當作沒給，往下一步走，不讓整輪失敗。
 */
final class HtmlDecoder {

    /** 只在開頭這麼多位元組裡找 {@code <meta>}：編碼宣告依規範必須出現在最前面。 */
    private static final int META_SCAN_BYTES = 8192;

    private HtmlDecoder() {
    }

    static String decode(byte[] bytes, String contentType) {
        if (startsWith(bytes, 0xEF, 0xBB, 0xBF)) {
            return new String(bytes, 3, bytes.length - 3, StandardCharsets.UTF_8);
        }
        if (startsWith(bytes, 0xFE, 0xFF)) {
            return new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16BE);
        }
        if (startsWith(bytes, 0xFF, 0xFE)) {
            return new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16LE);
        }
        Charset charset = supported(charsetParameter(contentType));
        if (charset == null) {
            charset = declaredInMeta(bytes);
        }
        return new String(bytes, charset == null ? StandardCharsets.UTF_8 : charset);
    }

    private static Charset declaredInMeta(byte[] bytes) {
        // ISO-8859-1 對任何位元組都有對應字元，標籤與屬性又都是 ASCII，拿來找宣告剛好。
        String head = new String(bytes, 0, Math.min(bytes.length, META_SCAN_BYTES), StandardCharsets.ISO_8859_1);
        Document document = Jsoup.parse(head);
        for (Element meta : document.select("meta")) {
            Charset charset = supported(meta.attr("charset"));
            if (charset == null && meta.attr("http-equiv").equalsIgnoreCase("content-type")) {
                charset = supported(charsetParameter(meta.attr("content")));
            }
            if (charset != null) {
                // 讀得到這個 ASCII 寫成的宣告，就代表內容不可能真的是 UTF-16；規範也要求改當 UTF-8。
                return charset.name().startsWith("UTF-16") ? StandardCharsets.UTF_8 : charset;
            }
        }
        return null;
    }

    /** 從 {@code text/html; charset="Big5"} 取出 {@code Big5}；沒有就回 {@code null}。 */
    private static String charsetParameter(String contentType) {
        if (contentType == null) {
            return null;
        }
        String[] parts = contentType.split(";");
        for (int i = 1; i < parts.length; i++) {
            String part = parts[i].strip();
            if (part.toLowerCase(Locale.ROOT).startsWith("charset=")) {
                return part.substring("charset=".length()).replace("\"", "").replace("'", "").strip();
            }
        }
        return null;
    }

    private static Charset supported(String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        try {
            return Charset.forName(name.strip());
        } catch (IllegalArgumentException e) {
            // IllegalCharsetNameException / UnsupportedCharsetException 都是它的子類別。
            return null;
        }
    }

    private static boolean startsWith(byte[] bytes, int... prefix) {
        if (bytes.length < prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if ((bytes[i] & 0xFF) != prefix[i]) {
                return false;
            }
        }
        return true;
    }
}
