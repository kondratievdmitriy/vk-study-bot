package ru.studybot.command;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ru.studybot.model.AnswerEvent;
import ru.studybot.model.Book;
import ru.studybot.model.Lesson;
import ru.studybot.model.UserProgress;
import ru.studybot.repository.BookRepository;
import ru.studybot.repository.LessonRepository;
import ru.studybot.repository.UserProgressRepository;
import ru.studybot.repository.UserStatsRepository;
import ru.studybot.repository.impl.InMemoryBookRepository;
import ru.studybot.repository.impl.InMemoryLessonRepository;
import ru.studybot.repository.impl.InMemoryUserProgressRepository;
import ru.studybot.repository.impl.InMemoryUserStatsRepository;
import ru.studybot.stats.AdaptiveLearningService;
import ru.studybot.stats.StatsService;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Модульные тесты /repeat (Задача 6). Время — только Clock.fixed (п. 3 ТЗ).
 * Тестовые vk_id — диапазон разработчика 1 (900 000 000+), п. 9.3 ТЗ.
 */
class RepeatCommandTest {

    private static final long PEER = 900_000_002L;
    private static final Instant BASE = Instant.parse("2026-12-08T10:00:00Z");

    private UserStatsRepository statsRepo;
    private UserProgressRepository progressRepo;
    private BookRepository bookRepo;
    private LessonRepository lessonRepo;
    private Clock clock;
    private RepeatCommand command;
    private String bookId;

    @BeforeEach
    void setUp() {
        statsRepo = new InMemoryUserStatsRepository();
        progressRepo = new InMemoryUserProgressRepository();
        bookRepo = new InMemoryBookRepository();
        lessonRepo = new InMemoryLessonRepository();
        clock = Clock.fixed(BASE, ZoneId.of("UTC"));

        StatsService statsService = new StatsService(statsRepo, clock);
        AdaptiveLearningService adaptive =
                new AdaptiveLearningService(statsService, statsRepo, clock);
        command = new RepeatCommand(statsService, adaptive, bookRepo, lessonRepo, progressRepo);

        Book book = new Book("Тестовая книга");
        bookRepo.save(book);
        bookId = book.getId();

        lessonRepo.save(new Lesson(bookId, 1, "Урок 1: Основы", "Содержимое первого урока."));
        lessonRepo.save(new Lesson(bookId, 2, "Урок 2: Продвинутые темы", "Содержимое второго урока."));
    }

    /** Имя команды без слеша — регрессия дефекта /schedule и прежнего /stats. */
    @Test
    void nameWithoutSlash() {
        assertEquals("repeat", command.getName());
    }

    /** Прогресса нет — внятная подсказка, бот не падает. */
    @Test
    void noProgress_returnsHint() {
        String result = command.execute(new MessageContext(PEER, "", List.of()));
        assertTrue(result.contains("/learn"));
    }

    /** Прогресс есть, книги нет — та же подсказка. */
    @Test
    void progressWithoutBook_returnsHint() {
        progressRepo.save(new UserProgress(PEER));
        String result = command.execute(new MessageContext(PEER, "", List.of()));
        assertTrue(result.contains("/learn"));
    }

    /** Слабых мест нет, активности свежие — «так держать», без навязывания. */
    @Test
    void noWeakAndRecentActivity_noRepeatHint() {
        UserProgress progress = new UserProgress(PEER);
        progress.setBookId(bookId);
        progressRepo.save(progress);
        statsRepo.recordAnswer(new AnswerEvent(PEER, bookId, 1, 0, true, BASE));

        String result = command.execute(new MessageContext(PEER, "", List.of()));
        assertTrue(result.contains("Слабых мест не найдено"));
        assertFalse(result.contains("давно"));
    }

    /** Слабых мест нет, но прошёл месяц — предлагает освежить материал. */
    @Test
    void noWeakButLongAgo_suggestsRefresh() {
        UserProgress progress = new UserProgress(PEER);
        progress.setBookId(bookId);
        progressRepo.save(progress);
        Instant monthAgo = BASE.minusSeconds(30L * 86400);
        statsRepo.recordAnswer(new AnswerEvent(PEER, bookId, 1, 0, true, monthAgo));

        String result = command.execute(new MessageContext(PEER, "", List.of()));
        assertTrue(result.contains("давно не отвечали"));
        assertTrue(result.contains("/learn"));
    }

    /** Есть слабые уроки → худший первым, показан блок урока и подсказка /quiz. */
    @Test
    void hasWeakLessons_showsWorstLessonBlock() {
        UserProgress progress = new UserProgress(PEER);
        progress.setBookId(bookId);
        progressRepo.save(progress);

        // Урок 1: 0 из 2 (0%) — худший; урок 2: 1 из 2 (50%) — тоже слабый, но лучше
        statsRepo.recordAnswer(new AnswerEvent(PEER, bookId, 1, 0, false, BASE));
        statsRepo.recordAnswer(new AnswerEvent(PEER, bookId, 1, 1, false, BASE));
        statsRepo.recordAnswer(new AnswerEvent(PEER, bookId, 2, 0, true, BASE));
        statsRepo.recordAnswer(new AnswerEvent(PEER, bookId, 2, 1, false, BASE));

        String result = command.execute(new MessageContext(PEER, "", List.of()));

        assertTrue(result.contains("Урок 1: Основы"), "Худший урок первым: " + result);
        assertTrue(result.contains("Содержимое первого урока"));
        assertTrue(result.contains("/quiz"));
    }

    /** Слабые вопросы урока показываются номерами с 1 (как в /quiz). */
    @Test
    void weakQuestionsShownWithOneBasedNumbers() {
        UserProgress progress = new UserProgress(PEER);
        progress.setBookId(bookId);
        progressRepo.save(progress);

        // Вопрос 0 (индекс) — оба раза неверно → слабый (номер 1 для пользователя)
        statsRepo.recordAnswer(new AnswerEvent(PEER, bookId, 1, 0, false, BASE));
        statsRepo.recordAnswer(new AnswerEvent(PEER, bookId, 1, 0, false, BASE));
        statsRepo.recordAnswer(new AnswerEvent(PEER, bookId, 1, 1, true, BASE));
        statsRepo.recordAnswer(new AnswerEvent(PEER, bookId, 1, 1, true, BASE));

        String result = command.execute(new MessageContext(PEER, "", List.of()));

        assertTrue(result.contains("Обратите внимание на вопросы: 1"), result);
    }
}
