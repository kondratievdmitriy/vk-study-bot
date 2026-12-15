package ru.studybot.source;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * Общая HTTP-обвязка для провайдеров источников (Задача 7.3).
 * Таймауты и кодировка ответа — в одном месте. Исключения подавляются:
 * недоступность источника обрабатывается вызывающим кодом через null/пустой список,
 * но причина ошибки выводится в stderr — иначе сбой соединения невозможно отладить.
 * Прокси отключён явно: локальные мок-серверы тестов и внешние API должны ходить напрямую.
 * <p>
 * ФИКС: User-Agent только из ASCII-символов. HTTP-заголовки по стандарту не допускают
 * кириллицу — Java HttpClient отвергал запрос целиком с IllegalArgumentException
 * («invalid header value») до его отправки.
 * </p>
 */
final class HttpUtil {

    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .proxy(HttpClient.Builder.NO_PROXY)
            .build();

    private HttpUtil() {
    }

    static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    /** GET с таймаутом; ошибка — null (источник недоступен). */
    static String get(String url, Duration timeout) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(timeout)
                    .header("User-Agent", "StudyBot/1.0 (educational project)")
                    .GET()
                    .build();
            HttpResponse<String> response =
                    CLIENT.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200) {
                System.err.println("[HttpUtil] " + url + " вернул статус " + response.statusCode());
                return null;
            }
            return response.body();
        } catch (Exception e) {
            // Диагностика: без этой строки сбой соединения выглядит как молчаливый null
            System.err.println("[HttpUtil] Ошибка запроса " + url + ": " + e);
            return null;
        }
    }
}
