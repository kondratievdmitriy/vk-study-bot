package ru.studybot.source;

/**
 * Результат поиска во внешнем источнике (Задача 7.3).
 * Скачивание — через {@link BookSourceProvider#download(BookSearchResult)}.
 */
public class BookSearchResult {

    private final String sourceName;
    private final String title;
    private final String author;
    private final String language;
    private final String downloadUrl;

    public BookSearchResult(String sourceName, String title, String author,
                            String language, String downloadUrl) {
        this.sourceName = sourceName;
        this.title = title;
        this.author = author;
        this.language = language;
        this.downloadUrl = downloadUrl;
    }

    public String getSourceName() { return sourceName; }
    public String getTitle() { return title; }
    public String getAuthor() { return author; }
    public String getLanguage() { return language; }
    public String getDownloadUrl() { return downloadUrl; }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder("«").append(title).append("»");
        if (author != null && !author.isBlank()) {
            sb.append(" — ").append(author);
        }
        if (language != null && !language.isBlank()) {
            sb.append(" [").append(language).append(']');
        }
        return sb.toString();
    }
}
