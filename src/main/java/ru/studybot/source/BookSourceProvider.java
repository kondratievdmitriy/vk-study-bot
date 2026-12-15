package ru.studybot.source;

import java.util.List;

/**
 * Единый интерфейс внешнего источника текстов (Задача 7.3).
 * Реализации не должны бросать исключений наружу при недоступности источника —
 * вместо этого поиск возвращает пустой список, скачивание — null,
 * а команда /find сама сообщит пользователю о проблеме.
 */
public interface BookSourceProvider {

    /** Название источника для показа пользователю («Gutenberg», «Викитека»). */
    String getName();

    /**
     * Поиск книг по запросу. Недоступность источника — пустой список, не исключение.
     */
    List<BookSearchResult> search(String query, int limit);

    /**
     * Скачивает полный текст книги. Ошибка или закрытый доступ — null.
     */
    String download(BookSearchResult result);
}
