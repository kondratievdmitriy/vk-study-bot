package ru.studybot.source;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Тесты GutendexProvider на локальном мок-сервере — без доступа в интернет.
 * Подключение по 127.0.0.1 вместо localhost: на Windows localhost может
 * резолвиться в IPv6 ::1, который мок-сервер (IPv4 wildcard) не слушает.
 */
class GutendexProviderTest {

    private HttpServer server;
    private GutendexProvider provider;
    private volatile String lastResponseBody;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/books", exchange -> {
            String json = """
                {"count": 2, "results": [
                  {"title": "Мёртвые души", "authors": [{"name": "Гоголь, Николай Васильевич"}],
                   "formats": {"text/plain; charset=utf-8": "http://text/1.txt",
                               "text/html": "http://text/1.html"}},
                  {"title": "Без текста", "authors": [], "formats": {"application/pdf": "http://x.pdf"}}
                ]}
                """;
            lastResponseBody = json;
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.createContext("/text", exchange -> {
            byte[] bytes = "Собрание сочинений. Глава первая — это начало.".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        provider = new GutendexProvider("http://127.0.0.1:" + server.getAddress().getPort());
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    void search_parsesResultsAndSkipsItemsWithoutPlainText() {
        List<BookSearchResult> results = provider.search("гоголь", 5);

        assertEquals(1, results.size());
        BookSearchResult r = results.get(0);
        assertEquals("Мёртвые души", r.getTitle());
        assertEquals("Гоголь, Николай Васильевич", r.getAuthor());
        assertEquals("ru", r.getLanguage());
        assertEquals("Gutenberg", r.getSourceName());
        assertEquals("http://text/1.txt", r.getDownloadUrl());
    }

    @Test
    void download_returnsText() {
        BookSearchResult r = new BookSearchResult("Gutenberg", "X", "Y", "ru",
                "http://127.0.0.1:" + server.getAddress().getPort() + "/text/1.txt");
        String text = provider.download(r);
        assertNotNull(text);
        assertTrue(text.contains("Глава первая"));
    }

    @Test
    void search_sourceUnavailable_returnsEmptyList() {
        server.stop(0); // имитируем недоступность
        assertTrue(provider.search("любой", 5).isEmpty());
    }
}
