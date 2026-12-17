package ru.studybot.source;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Источник: русская Викитека (ru.wikisource.org), MediaWiki API без ключей.
 * Поиск: action=query&list=search. Текст: action=parse&prop=wikitext,
 * после чего викиразметка чистится {@link WikitextCleaner}.
 * <p>
 * Названия страниц Викитеки часто содержат автора в скобках
 * («Горе от ума (Грибоедов)») и маркер варианта («/Версия 5»).
 * Разбор в чистые поля — {@link #parseTitleAndAuthor(String)}: название
 * уходит в title, скобочное содержимое — в author. Полное название страницы
 * сохраняется в downloadUrl, так как скачивание идёт именно по нему.
 * </p>
 */
public class WikisourceProvider implements BookSourceProvider {

    private static final Duration TIMEOUT = Duration.ofSeconds(15);

    /** «Название (Автор)/что угодно» — автор в скобках, хвост с косой отрезаем. */
    private static final Pattern TITLE_WITH_AUTHOR =
            Pattern.compile("^(.+?)\\s*\\(([^)]+)\\)\\s*(?:/.*)?$");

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
        // Массив search лежит внутри объекта "query" — {"query": {"search": [...]}}
        Map<String, Object> queryMap = JsonUtil.getObject(asMap(root), "query");
        List<Map<String, Object>> hits = JsonUtil.getArray(queryMap, "search");
        for (Map<String, Object> hit : hits) {
            String pageTitle = JsonUtil.getString(hit, "title");
            if (pageTitle == null) {
                continue;
            }
            // Скачивание происходит по полному pageTitle через action=parse
            String downloadUrl = apiBaseUrl + "?action=parse&format=json&prop=wikitext&page="
                    + encode(pageTitle);
            String[] parts = parseTitleAndAuthor(pageTitle);
            results.add(new BookSearchResult(getName(), parts[0], parts[1], "ru", downloadUrl));
            if (results.size() >= limit) {
                break;
            }
        }
        return results;
    }

    /**
     * Разбирает название страницы Викитеки на чистые поля.
     * Возвращает массив из двух элементов: [0] — название, [1] — автор или null.
     * <p>
     * Примеры:
     * «Горе от ума (Грибоедов)» → «Горе от ума», «Грибоедов»;
     * «Горе от ума (Грибоедов)/Версия 5» → «Горе от ума», «Грибоедов»;
     * «Стихотворения (1832)» → «Стихотворения (1832)», null — год не автор.
     * </p>
     */
    static String[] parseTitleAndAuthor(String pageTitle) {
        if (pageTitle == null) {
            return new String[]{null, null};
        }
        String clean = pageTitle.trim();
        Matcher m = TITLE_WITH_AUTHOR.matcher(clean);
        // Содержимое в скобках — год? Тогда это не автор, оставляем как есть.
        if (m.matches() && !m.group(2).matches("\\d{1,4}(\\s*г(ода?)?\\.?.*)?")) {
            return new String[]{m.group(1).strip(), m.group(2).strip()};
        }
        return new String[]{clean, null};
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
