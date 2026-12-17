package ru.studybot.command;

import ru.studybot.model.Book;
import ru.studybot.model.Lesson;
import ru.studybot.repository.BookRepository;
import ru.studybot.repository.LessonRepository;
import ru.studybot.splitter.TextSplitter;

import java.util.List;

/**
 * Импорт текста в книгу через общий пайплайн деления (Задача 7.3).
 * <p>
 * Использует тот же {@link TextSplitter}, что и /upload, — уроки из внешних
 * источников строятся по тем же правилам, что и из файлов пользователя:
 * одинаковое деление на блоки, одинаковая нумерация с 1.
 * Правило «повторная загрузка перезаписывает уроки» тоже общее.
 * </p>
 * <p>
 * Автор (если он передан из источника, например разобран из названия
 * страницы Викитеки) сохраняется в отдельный столбец; название книги
 * хранится чистым — без скобок с автором.
 * </p>
 */
public class TextSplitterBookImportService implements BookImportService {

    private final BookRepository bookRepo;
    private final LessonRepository lessonRepo;
    private final TextSplitter splitter;

    public TextSplitterBookImportService(BookRepository bookRepo,
                                         LessonRepository lessonRepo,
                                         TextSplitter splitter) {
        this.bookRepo = bookRepo;
        this.lessonRepo = lessonRepo;
        this.splitter = splitter;
    }

    @Override
    public Book importText(String title, String author, String text) {
        if (text == null || text.isBlank()) {
            return null;
        }

        Book existing = bookRepo.findByTitle(title);
        Book book = existing != null ? existing : new Book(title);
        if (existing == null) {
            bookRepo.save(book);
        }

        // Автор сохраняем, только если он определён: наручные книги
        // (например, из /upload) остаются с author = NULL.
        if (book.getAuthor() == null && author != null && !author.isBlank()) {
            book.setAuthor(author);
        }

        List<Lesson> lessons = splitter.split(text, book.getId());
        if (lessons.isEmpty()) {
            return null; // текст не разбился ни на один урок
        }

        // Как и в /upload: перезапись уроков книги, нумерация с 1
        lessonRepo.deleteByBookId(book.getId());
        for (Lesson lesson : lessons) {
            lessonRepo.save(lesson);
        }

        book.setTotalLessons(lessons.size());
        bookRepo.save(book);
        return book;
    }
}
