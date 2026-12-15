package ru.studybot.source;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Источник: русская Викитека (ru.wikisource.org), MediaWiki API без ключей.
 * Поиск: action=query&list=search. Текст: action=parse&prop=wikitext,
 * после чего викиразметка чистится {@link WikitextCleaner}.
 */
public class WikisourceProvider implements BookSourceProvider {

    private static final Duration TIMEOUT = Duration.ofSeconds(15);

    private final String apiBaseUrl;

    public WikisourceProvider() {
        this("https://ru.wikisource.org/w/api.php");
    }

    /** URL API инъецируется для тестов на мок-сервере. */
    public WikisourceProvider(String apiBaseUrl) {
        this.apiBaseUrl = apiBaseUrl;
    }

    @Override
    public String getName() {
        return "Викитека";
    }

    @Override
    public List<BookSearchResult> search(String query, int limit) {
        String url = apiBaseUrl + "?action=query&list=search&format=json&srlimit=" + limit
                + "&srsearch=" + encode(query);
        String body = HttpUtil.get(url, TIMEOUT);
        if (body == null) {
            return List.of();
        }
        List<BookSearchResult> results = new ArrayList<>();
        Object root = JsonUtil.parse(body);
        if (!(root instanceof Map)) {
            return List.of();
        }
        // ФИКС: массив search лежит внутри объекта "query" — {"query": {"search": [...]}}
        Map<String, Object> queryMap = JsonUtil.getObject(asMap(root), "query");
        List<Map<String, Object>> hits = JsonUtil.getArray(queryMap, "search");
        for (Map<String, Object> hit : hits) {
            String pageTitle = JsonUtil.getString(hit, "title");
            if (pageTitle == null) {
                continue;
            }
            // Скачивание происходит по pageTitle через action=parse
            String downloadUrl = apiBaseUrl + "?action=parse&format=json&prop=wikitext&page="
                    + encode(pageTitle);
            results.add(new BookSearchResult(getName(), pageTitle, null, "ru", downloadUrl));
            if (results.size() >= limit) {
                break;
            }
        }
        return results;
    }

    @Override
    public String download(BookSearchResult result) {
        String body = HttpUtil.get(result.getDownloadUrl(), TIMEOUT);
        if (body == null) {
            return null;
        }
        Object root = JsonUtil.parse(body);
        if (!(root instanceof Map)) {
            return null;
        }
        Map<String, Object> parse = JsonUtil.getObject(asMap(root), "parse");
        if (parse.isEmpty()) {
            return null; // страница не найдена: MediaWiki вернул {"error": ...}
        }
        Map<String, Object> wikitext = JsonUtil.getObject(parse, "wikitext");
        String raw = JsonUtil.getString(wikitext, "*");
        if (raw == null) {
            return null;
        }
        String cleaned = WikitextCleaner.clean(raw);
        return cleaned.isBlank() ? null : cleaned;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object o) {
        return (Map<String, Object>) o;
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
