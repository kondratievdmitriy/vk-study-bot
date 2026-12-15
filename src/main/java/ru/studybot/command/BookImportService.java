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
     * Создаёт книгу с уроками из текста. Если книга с таким названием уже есть —
     * перезаписывает её уроки. Возвращает null, если текст не разбивается
     * ни на один урок (слишком короткий или пустой).
     *
     * @param title название книги
     * @param text  полный текст материала
     * @return сохранённая книга или null
     */
    Book importText(String title, String text);
}
