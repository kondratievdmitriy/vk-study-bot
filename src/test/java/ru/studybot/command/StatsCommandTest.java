package ru.studybot.command;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ru.studybot.model.AnswerEvent;
import ru.studybot.model.Book;
import ru.studybot.model.UserProgress;
import ru.studybot.repository.BookRepository;
import ru.studybot.repository.UserProgressRepository;
import ru.studybot.repository.UserStatsRepository;
import ru.studybot.repository.impl.InMemoryBookRepository;
import ru.studybot.repository.impl.InMemoryUserProgressRepository;
import ru.studybot.repository.impl.InMemoryUserStatsRepository;
import ru.studybot.stats.StatsService;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;


import static org.junit.jupiter.api.Assertions.*;

/**
 * Модульные тесты для {@link StatsCommand} (Задача 6, п. 9.1 ТЗ).
 * <p>
 * Проверяют:
 * <ul>
 *     <li>Без книги (нет current_book_id) — понятная подсказка.</li>
 *     <li>С книгой без ответов — сообщение "пока нет статистики".</li>
 *     <li>С частичной статистикой — выводится таблица и слабые места.</li>
 *     <li>Поиск книги по названию (регистронезависимо).</li>
 *     <li>Неизвестная книга — понятное сообщение.</li>
 *     <li>Имя команды без слеша (регрессия того же класса, что была у /schedule).</li>
 * </ul>
 * </p>
 * <p>
 * <b>Конвенция ТЗ (п. 9.3):</b> тестовые vk_id — из диапазона 800 000 000–800 999 999.
 * </p>
 */
class StatsCommandTest {

    private static final long TEST_PEER = 800_000_020L;
    private static final String TEST_BOOK_TITLE = "Java для начинающих";

    private UserStatsRepository statsRepository;
    private UserProgressRepository progressRepository;
    private BookRepository bookRepository;
    private StatsService statsService;
    private StatsCommand command;
    private String testBookId; // ID тестовой книги (генерируется автоматически в конструкторе Book)

    @BeforeEach
    void setUp() {
        statsRepository = new InMemoryUserStatsRepository();
        progressRepository = new InMemoryUserProgressRepository();
        bookRepository = new InMemoryBookRepository();
        Clock fixedClock = Clock.fixed(Instant.parse("2026-12-08T10:00:00Z"), ZoneId.of("UTC"));
        statsService = new StatsService(statsRepository, fixedClock);
        command = new StatsCommand(statsRepository, progressRepository, bookRepository, statsService);

        // Создаём тестовую книгу
        // В классе Book конструктор принимает только title, ID генерируется автоматически
        Book book = new Book(TEST_BOOK_TITLE);
        book.setAuthor("Тестовый Автор");
        book.setTotalLessons(3);
        bookRepository.save(book);
        
        // Сохраняем сгенерированный ID для использования в тестах
        testBookId = book.getId();
    }

    // ==================== ТЕСТЫ БЕЗ КНИГИ ====================

    @Test
    void testExecute_NoCurrentBook_ReturnsHint() {
        // Пользователь не существует вообще
        String result = command.execute(new MessageContext(TEST_PEER, "", null));
        assertTrue(result.contains("нет текущей книги"), "Должна быть подсказка про отсутствие книги");
        assertTrue(result.contains("/learn") || result.contains("НазваниеКниги"),
                "Должна быть подсказка, как начать");
    }

    @Test
    void testExecute_CurrentBookIdIsNull_ReturnsHint() {
        // Пользователь есть, но bookId не задан
        UserProgress progress = new UserProgress(TEST_PEER);
        progressRepository.save(progress);

        String result = command.execute(new MessageContext(TEST_PEER, "", null));
        assertTrue(result.contains("нет текущей книги"));
    }

    // ==================== ТЕСТЫ С КНИГОЙ БЕЗ ОТВЕТОВ ====================

    @Test
    void testExecute_WithBookButNoAnswers_ReturnsNoStatsMessage() {
        // Пользователь с текущей книгой, но без ответов
        UserProgress progress = new UserProgress(TEST_PEER);
        progress.setBookId(testBookId); // Используем реальный ID книги
        progressRepository.save(progress);

        String result = command.execute(new MessageContext(TEST_PEER, "", null));
        assertTrue(result.contains("пока нет статистики"), "Должно быть сообщение об отсутствии статистики");
        assertTrue(result.contains(TEST_BOOK_TITLE), "Должно быть название книги");
    }

    // ==================== ТЕСТЫ С ЧАСТИЧНОЙ СТАТИСТИКОЙ ====================

    @Test
    void testExecute_WithPartialStats_ShowsTableAndWeakPlaces() {
        // Пользователь с текущей книгой и ответами
        UserProgress progress = new UserProgress(TEST_PEER);
        progress.setBookId(testBookId);
        progressRepository.save(progress);

        Instant now = Instant.parse("2026-12-08T10:00:00Z");

        // Урок 1: 1 верный из 3 (33%) — слабый
        statsRepository.recordAnswer(new AnswerEvent(TEST_PEER, testBookId, 1, 0, true, now));
        statsRepository.recordAnswer(new AnswerEvent(TEST_PEER, testBookId, 1, 1, false, now));
        statsRepository.recordAnswer(new AnswerEvent(TEST_PEER, testBookId, 1, 2, false, now));

        // Урок 2: 3 верных из 3 (100%) — не слабый
        statsRepository.recordAnswer(new AnswerEvent(TEST_PEER, testBookId, 2, 0, true, now));
        statsRepository.recordAnswer(new AnswerEvent(TEST_PEER, testBookId, 2, 1, true, now));
        statsRepository.recordAnswer(new AnswerEvent(TEST_PEER, testBookId, 2, 2, true, now));

        String result = command.execute(new MessageContext(TEST_PEER, "", null));

        // Проверяем наличие таблицы
        assertTrue(result.contains(TEST_BOOK_TITLE), "Должно быть название книги");
        assertTrue(result.contains("Урок 1"), "Должен быть урок 1");
        assertTrue(result.contains("Урок 2"), "Должен быть урок 2");
        assertTrue(result.contains("33%") || result.contains("34%"), "Точность урока 1 ≈ 33%");
        assertTrue(result.contains("100%"), "Точность урока 2 = 100%");

        // Проверяем блок слабых мест
        assertTrue(result.contains("Слабые места") || result.contains("слаб"), "Должен быть блок слабых мест");
        assertTrue(result.contains("/learn"), "Должна быть подсказка про /learn");
    }

    @Test
    void testExecute_NoWeakLessons_ShowsSuccessMessage() {
        // Все уроки выше порога — слабых мест нет
        UserProgress progress = new UserProgress(TEST_PEER);
        progress.setBookId(testBookId);
        progressRepository.save(progress);

        Instant now = Instant.parse("2026-12-08T10:00:00Z");

        // Урок 1: 3 верных из 3 (100%)
        statsRepository.recordAnswer(new AnswerEvent(TEST_PEER, testBookId, 1, 0, true, now));
        statsRepository.recordAnswer(new AnswerEvent(TEST_PEER, testBookId, 1, 1, true, now));
        statsRepository.recordAnswer(new AnswerEvent(TEST_PEER, testBookId, 1, 2, true, now));

        String result = command.execute(new MessageContext(TEST_PEER, "", null));

        assertTrue(result.contains("Слабых мест не обнаружено") || result.contains("Отличная работа"),
                "Должно быть сообщение об отсутствии слабых мест");
    }

    // ==================== ТЕСТЫ ПОИСКА ПО НАЗВАНИЮ ====================

    @Test
    void testExecute_SearchByTitle_CaseInsensitive() {
        // Ищем книгу по названию (регистронезависимо)
        UserProgress progress = new UserProgress(TEST_PEER);
        progress.setBookId(testBookId);
        progressRepository.save(progress);

        Instant now = Instant.parse("2026-12-08T10:00:00Z");
        statsRepository.recordAnswer(new AnswerEvent(TEST_PEER, testBookId, 1, 0, true, now));

        // Ищем в другом регистре
        String result = command.execute(new MessageContext(TEST_PEER, "java для начинающих", null));
        assertTrue(result.contains(TEST_BOOK_TITLE));
        assertTrue(result.contains("Урок 1"));
    }

    @Test
    void testExecute_UnknownBook_ReturnsNotFoundMessage() {
        String result = command.execute(new MessageContext(TEST_PEER, "Несуществующая книга", null));
        assertTrue(result.contains("не найдена"), "Должно быть сообщение о том, что книга не найдена");
    }

    // ==================== ТЕСТЫ РЕГИСТРАЦИИ КОМАНДЫ ====================

    @Test
    void testCommandName_WithSlash() {
        assertEquals("/stats", command.getName(), "Имя команды должно начинаться со слеша");
    }

    @Test
    void testCommandDescription_NotEmpty() {
        assertNotNull(command.getDescription());
        assertFalse(command.getDescription().isEmpty(), "Описание не должно быть пустым");
    }
}