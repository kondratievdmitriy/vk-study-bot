package ru.studybot.command;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ru.studybot.model.Book;
import ru.studybot.repository.BookRepository;
import ru.studybot.repository.LessonRepository;
import ru.studybot.repository.impl.InMemoryBookRepository;
import ru.studybot.repository.impl.InMemoryLessonRepository;
import ru.studybot.source.BookSearchResult;
import ru.studybot.source.BookSourceProvider;
import ru.studybot.splitter.TextSplitter;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Тесты /find: сводный список с отказоустойчивостью, выбор по номеру,
 * импорт текста, честные сообщения при недоступности источников и неудачном скачивании.
 */
class FindCommandTest {

    private static final long PEER = 900_000_006L;

    /** Текст, который точно разбивается сплиттером: несколько абзацев через пустую строку. */
    private static final String SAMPLE_TEXT =
            "Глава 1. Введение.\n\n"
            + "Инкапсуляция — это сокрытие деталей реализации за интерфейсом класса. "
            + "Она позволяет менять внутреннее устройство без изменения кода клиентов.\n\n"
            + "Наследование — это механизм создания нового класса на основе существующего. "
            + "Новый класс получает поля и методы родителя и может их расширять.\n\n"
            + "Полиморфизм — это способность объектов одного типа принимать разные формы. "
            + "Он достигается переопределением методов и интерфейсами.\n\n"
            + "Абстракция — это выделение существенных характеристик объекта. "
            + "Она отделяет поведение от реализации.";

    private BookRepository bookRepo;
    private LessonRepository lessonRepo;
    private BookSourceProvider okProvider;
    private BookSourceProvider brokenProvider;
    private BookImportService importer;
    private FindCommand command;

    @BeforeEach
    void setUp() {
        bookRepo = new InMemoryBookRepository();
        lessonRepo = new InMemoryLessonRepository();
        importer = new TextSplitterBookImportService(bookRepo, lessonRepo, new TextSplitter());

        // Успешный провайдер: находит «Книгу А», отдаёт текст по запросу
        okProvider = new BookSourceProvider() {
            @Override
            public String getName() {
                return "Тестовый";
            }

            @Override
            public List<BookSearchResult> search(String query, int limit) {
                return List.of(new BookSearchResult(getName(), "Книга А", "Автор А", "ru", "url:a"));
            }

            @Override
            public String download(BookSearchResult result) {
                return SAMPLE_TEXT;
            }
        };

        // Сломанный провайдер: поиск бросает исключение (имитация недоступности)
        brokenProvider = new BookSourceProvider() {
            @Override
            public String getName() {
                return "Сломанный";
            }

            @Override
            public List<BookSearchResult> search(String query, int limit) {
                throw new IllegalStateException("Источник недоступен");
            }

            @Override
            public String download(BookSearchResult result) {
                return null;
            }
        };

        command = new FindCommand(bookRepo, lessonRepo, List.of(okProvider, brokenProvider), importer);
    }

    @Test
    void noArguments_returnsUsage() {
        assertTrue(command.execute(new MessageContext(PEER, "", List.of()))
                .contains("Использование"));
    }

    @Test
    void search_showsNumberedListWithSource() {
        String out = command.execute(new MessageContext(PEER, "война", List.of()));
        assertTrue(out.contains("1. «Книга А»"));
        assertTrue(out.contains("Тестовый"));
    }

    @Test
    void search_brokenSourceDoesNotBlockWorkingOne() {
        // Сломанный провайдер бросает исключение, но работающий всё равно вернул результат
        String out = command.execute(new MessageContext(PEER, "война", List.of()));
        assertTrue(out.contains("Книга А"));
    }

    @Test
    void search_allSourcesFail_returnsHonestMessage() {
        command = new FindCommand(bookRepo, lessonRepo,
                List.of(brokenProvider), importer);
        String out = command.execute(new MessageContext(PEER, "война", List.of()));
        assertTrue(out.contains("ничего не найдено"));
        assertTrue(out.contains("/upload"));
    }

    @Test
    void selection_loadsBookAndLessons() {
        command.execute(new MessageContext(PEER, "война", List.of())); // прогрев списка
        String out = command.execute(new MessageContext(PEER, "война 1", List.of()));

        assertTrue(out.contains("загружена"), out);
        Book book = bookRepo.findByTitle("Книга А");
        assertNotNull(book);
        assertFalse(lessonRepo.findByBookId(book.getId()).isEmpty(),
                "Сплиттер должен разбить текст хотя бы на один урок");
    }

    @Test
    void selection_outOfRange_reportsCount() {
        command.execute(new MessageContext(PEER, "война", List.of()));
        String out = command.execute(new MessageContext(PEER, "война 9", List.of()));
        assertTrue(out.contains("Результата №9 нет"));
    }

    @Test
    void downloadFails_reportsHonestly() {
        BookSourceProvider failProvider = new BookSourceProvider() {
            @Override
            public String getName() {
                return "Тестовый";
            }

            @Override
            public List<BookSearchResult> search(String query, int limit) {
                return List.of(new BookSearchResult(getName(), "Книга Б", null, "ru", "url:b"));
            }

            @Override
            public String download(BookSearchResult result) {
                return null;
            }
        };
        command = new FindCommand(bookRepo, lessonRepo,
                List.of(failProvider), importer);
        command.execute(new MessageContext(PEER, "запрос", List.of())); // прогрев списка
        String out = command.execute(new MessageContext(PEER, "запрос 1", List.of()));
        assertTrue(out.contains("Не удалось скачать"));
    }
}
