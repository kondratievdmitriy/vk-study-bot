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
 * Модульные тесты для {@link StatsCommand} (ТЗ п. 9.1).
 * <p>
 * Проверяет обработку отсутствия книги, пустой статистики, вывод слабых мест
 * и регрессию имени команды без слеша.
 * </p>
 */
class StatsCommandTest {

    private static final long PEER = 800_000_020L;
    private static final String BOOK_TITLE = "Java для начинающих";

    private UserStatsRepository statsRepo;
    private UserProgressRepository progressRepo;
    private BookRepository bookRepo;
    private StatsService statsService;
    private StatsCommand command;
    private String testBookId;

    @BeforeEach
    void setUp() {
        statsRepo = new InMemoryUserStatsRepository();
        progressRepo = new InMemoryUserProgressRepository();
        bookRepo = new InMemoryBookRepository();
        Clock fixedClock = Clock.fixed(Instant.parse("2026-12-08T10:00:00Z"), ZoneId.of("UTC"));
        statsService = new StatsService(statsRepo, fixedClock);
        command = new StatsCommand(statsRepo, progressRepo, bookRepo, statsService);

        Book book = new Book(BOOK_TITLE);
        book.setAuthor("Тест");
        book.setTotalLessons(3);
        bookRepo.save(book);
        testBookId = book.getId();
    }

    @Test
    void testExecute_NoCurrentBook_ReturnsHint() {
        String result = command.execute(new MessageContext(PEER, "", null));
        assertTrue(result.contains("нет текущей книги"));
    }

    @Test
    void testExecute_WithBookButNoAnswers_ReturnsNoStats() {
        UserProgress progress = new UserProgress(PEER);
        progress.setBookId(testBookId);
        progressRepo.save(progress);

        String result = command.execute(new MessageContext(PEER, "", null));
        assertTrue(result.contains("пока нет статистики"));
        assertTrue(result.contains(BOOK_TITLE));
    }

    @Test
    void testExecute_WithPartialStats_ShowsTableAndWeakPlaces() {
        UserProgress progress = new UserProgress(PEER);
        progress.setBookId(testBookId);
        progressRepo.save(progress);

        Instant now = Instant.parse("2026-12-08T10:00:00Z");
        // Урок 1: 1/3 (33%) - слабый
        statsRepo.recordAnswer(new AnswerEvent(PEER, testBookId, 1, 0, true, now));
        statsRepo.recordAnswer(new AnswerEvent(PEER, testBookId, 1, 1, false, now));
        statsRepo.recordAnswer(new AnswerEvent(PEER, testBookId, 1, 2, false, now));

        String result = command.execute(new MessageContext(PEER, "", null));
        assertTrue(result.contains(BOOK_TITLE));
        assertTrue(result.contains("Урок 1"));
        assertTrue(result.contains("33%") || result.contains("34%"));
        assertTrue(result.contains("Слабые места") || result.contains("слаб"));
        assertTrue(result.contains("/learn"));
    }

    @Test
    void testExecute_UnknownBook_ReturnsNotFound() {
        String result = command.execute(new MessageContext(PEER, "Несуществующая книга", null));
        assertTrue(result.contains("не найдена"));
    }

    @Test
    void testCommandName_WithoutSlash() {
        // Регрессия: имя команды в реестре должно быть без слеша, так как Bot его срезает
        assertEquals("stats", command.getName(), "Имя команды должно быть без слеша");
    }

    @Test
    void testCommandDescription_NotEmpty() {
        assertNotNull(command.getDescription());
        assertFalse(command.getDescription().isEmpty());
    }
}