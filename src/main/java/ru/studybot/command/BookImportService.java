package ru.studybot.command;

import ru.studybot.model.Book;

/**
 * Контракт импорта текста в книгу с делением на уроки (Задача 7.3).
 * <p>
 * Реализация ({@link TextSplitterBookImportService}) переиспользует логику
 * деления из пайплайна /upload — чтобы уроки из внешних источников (Gutenberg,
 * Викитека) строились по тем же правилам, что и из файлов пользователя.
 * </p>
 */
public interface BookImportService {

    /**
     * Создаёт книгу с уроками. Если книга с таким названием уже есть —
     * перезаписывает её уроки. Возвращает null, если текст не разбивается
     * ни на один урок (слишком короткий или пустой).
     *
     * @param title  название книги (без автора)
     * @param author автор или null, если не указан
     * @param text   полный текст материала
     * @return сохранённая книга или null
     */
    Book importText(String title, String author, String text);

    /**
     * Совместимый вызов без автора: старые вызовы (и часть платформ) —
     * как раньше, автор просто не сохраняется.
     */
    default Book importText(String title, String text) {
        return importText(title, null, text);
    }
}
