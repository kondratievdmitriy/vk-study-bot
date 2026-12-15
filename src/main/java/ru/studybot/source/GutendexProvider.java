package ru.studybot.source;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Источник: Gutendex — открытый JSON-API к Project Gutenberg.
 * Поиск: /books?search=<запрос>&languages=ru. Скачивание: ссылка из
 * formats с типом text/plain (без авторизации, без ключей).
 * Недоступность сети/источника — пустой список или null (по контракту интерфейса).
 */
public class GutendexProvider implements BookSourceProvider {

    private static final Duration TIMEOUT = Duration.ofSeconds(15);

    private final String baseUrl;

    public GutendexProvider() {
        this("https://gutendex.com");
    }

    /** Базовый URL инъецируется для тестов на мок-сервере. */
    public GutendexProvider(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    @Override
    public String getName() {
        return "Gutenberg";
    }

    @Override
    public List<BookSearchResult> search(String query, int limit) {
        String body = HttpUtil.get(
                baseUrl + "/books?search=" + HttpUtil.encode(query) + "&languages=ru", TIMEOUT);
        if (body == null) {
            return List.of();
        }
        List<BookSearchResult> results = new ArrayList<>();
        for (Map<String, Object> book : JsonUtil.getArray(JsonUtil.parse(body), "results")) {
            String title = JsonUtil.getString(book, "title");
            if (title == null) {
                continue;
            }
            // Авторы: массив объектов {name, ...} — берём первого
            String author = null;
            List<Map<String, Object>> authors = JsonUtil.getArray(book, "authors");
            if (!authors.isEmpty()) {
                author = JsonUtil.getString(authors.get(0), "name");
            }
            String textUrl = findPlainTextUrl(book);
            if (textUrl == null) {
                continue; // без скачиваемого текста результат бесполезен
            }
            results.add(new BookSearchResult(getName(), title, author, "ru", textUrl));
            if (results.size() >= limit) {
                break;
            }
        }
        return results;
    }

    /** Ищет в formats ссылку вида text/plain (может быть с charset). */
    private String findPlainTextUrl(Map<String, Object> book) {
        Map<String, Object> formats = JsonUtil.getObject(book, "formats");
        for (Map.Entry<String, Object> e : formats.entrySet()) {
            if ("text/plain".equals(JsonUtil.mimeOf(e.getKey())) && e.getValue() instanceof String) {
                return (String) e.getValue();
            }
        }
        return null;
    }

    @Override
    public String download(BookSearchResult result) {
        return HttpUtil.get(result.getDownloadUrl(), TIMEOUT);
    }
}
