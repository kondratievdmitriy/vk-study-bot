package ru.studybot.source;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Тесты WikisourceProvider на мок-сервере: поиск, скачивание, чистка викиразметки.
 * Подключение по 127.0.0.1 вместо localhost (на Windows localhost может
 * резолвиться в IPv6 ::1, который мок-сервер не слушает).
 */
class WikisourceProviderTest {

    private HttpServer server;
    private WikisourceProvider provider;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/w/api.php", exchange -> {
            String query = exchange.getRequestURI().getQuery();
            String json;
            if (query.contains("list=search")) {
                json = """
                    {"query": {"search": [
                      {"title": "Война и мир"}, {"title": "Анна Каренина"}
                    ]}}
                    """;
            } else {
                // action=parse: существующая страница — викиразметка,
                // любая другая — стандартная ошибка MediaWiki (страница не найдена).
                // ФИКС: раньше любой action=parse получал текст «Война и мир»,
                // из-за чего тест на несуществующую страницу получал текст вместо null.
                String page = decodePage(query);
                if ("Война и мир".equals(page)) {
                    json = """
                        {"parse": {"title": "Война и мир",
                          "wikitext": {"*": "== Часть первая ==\\nПроза [[Лев Толстой|автора]].\\n{{шаблон}}\\n<ref>сноска</ref>\\nТекст главы."}}}
                        """;
                } else {
                    json = """
                        {"error": {"code": "missingtitle", "info": "The page you specified doesn't exist."}}
                        """;
                }
            }
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        provider = new WikisourceProvider("http://127.0.0.1:" + server.getAddress().getPort() + "/w/api.php");
    }

    /** Достаёт параметр page= из query-строки и декодирует его из URL-кодировки. */
    private static String decodePage(String query) {
        for (String param : query.split("&")) {
            if (param.startsWith("page=")) {
                return URLDecoder.decode(param.substring(5), StandardCharsets.UTF_8);
            }
        }
        return null;
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    void search_returnsResultsWithDownloadUrls() {
        List<BookSearchResult> results = provider.search("толстой", 5);
        assertEquals(2, results.size());
        assertEquals("Война и мир", results.get(0).getTitle());
        assertTrue(results.get(0).getDownloadUrl().contains("action=parse"));
        assertEquals("Викитека", results.get(0).getSourceName());
    }

    @Test
    void download_cleansWikitext() {
        List<BookSearchResult> results = provider.search("толстой", 5);
        String text = provider.download(results.get(0));

        assertNotNull(text);
        assertTrue(text.contains("Часть первая"));
        assertTrue(text.contains("Проза автора."));       // ссылка развёрнута в текст
        assertFalse(text.contains("{{"));                  // шаблоны удалены
        assertFalse(text.contains("<ref"));                // сноски удалены
        assertFalse(text.contains("[["));                  // скобки ссылок удалены
    }

    @Test
    void download_pageMissing_returnsNull() {
        // Несуществующая страница: MediaWiki отвечает {"error": ...} — провайдер должен вернуть null
        BookSearchResult r = new BookSearchResult("Викитека", "Нет такой",
                null, "ru", "http://127.0.0.1:" + server.getAddress().getPort()
                + "/w/api.php?action=parse&format=json&prop=wikitext&page=%D0%9D%D0%B5%D1%82");
        assertNull(provider.download(r));
    }

    @Test
    void cleaner_nestedTemplates_removedCompletely() {
        String cleaned = WikitextCleaner.clean("Начало {{шаблон с {{вложенным}} параметром}} конец.");
        assertEquals("Начало  конец.", cleaned);
    }
}
