package ru.studybot.command;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ru.studybot.model.AnswerEvent;
import ru.studybot.model.Book;
import ru.studybot.model.Lesson;
import ru.studybot.model.LessonScore;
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
 * Сквозной тест адаптации в /next (Задача 6, п. 8 ТЗ):
 * слабый урок повторяется до порога, подтянул точность — переход открыт.
 * Время — Clock.fixed, vk_id из диапазона разработчика 1.
 * <p>
 * ВАЖНО: /next пропускает адаптацию только после сданного теста
 * ({@code lastLessonStatus != null}), поэтому в setUp статус PASSED
 * установлен явно — имитируем пользователя, сдавшего тест.
 * </p>
 */
class AdaptiveNextCommandTest {

    private static final long PEER = 900_000_003L;
    private static final Instant BASE = Instant.parse("2026-12-08T10:00:00Z");

    private UserStatsRepository statsRepo;
    private UserProgressRepository progressRepo;
    private BookRepository bookRepo;
    private NextCommand nextCommand;
    private String bookId;

    @BeforeEach
    void setUp() {
        statsRepo = new InMemoryUserStatsRepository();
        progressRepo = new InMemoryUserProgressRepository();
        bookRepo = new InMemoryBookRepository();
        LessonRepository lessonRepo = new InMemoryLessonRepository();

        Book book = new Book("Книга адаптации");
        bookRepo.save(book);
        bookId = book.getId();

        lessonRepo.save(new Lesson(bookId, 1, "Урок 1", "Текст урока 1."));
        lessonRepo.save(new Lesson(bookId, 2, "Урок 2", "Текст урока 2."));

        Clock clock = Clock.fixed(BASE, ZoneId.of("UTC"));
        StatsService statsService = new StatsService(statsRepo, clock);
        AdaptiveLearningService adaptive =
                new AdaptiveLearningService(statsService, statsRepo, clock);
        nextCommand = new NextCommand(bookRepo, lessonRepo, progressRepo, adaptive);

        UserProgress progress = new UserProgress(PEER);
        progress.setBookId(bookId);
        progress.setCurrentLessonNumber(1);
        // Имитируем сданный тест: без статуса /next вернёт подсказку про /quiz
        progress.setLastLessonStatus(LessonScore.Status.PASSED);
        progressRepo.save(progress);
    }

    /** Слабый урок (50% за 2 попытки) — /next не пускает дальше, выдаёт блок снова. */
    @Test
    void weakLesson_repeatsInsteadOfAdvancing() {
        statsRepo.recordAnswer(new AnswerEvent(PEER, bookId, 1, 0, true, BASE));
        statsRepo.recordAnswer(new AnswerEvent(PEER, bookId, 1, 1, false, BASE));

        String result = nextCommand.execute(new MessageContext(PEER, "", List.of()));

        assertTrue(result.contains("повторяется до порога"), result);
        assertEquals(1, progressRepo.findByPeerId(PEER).getCurrentLessonNumber(),
                "Номер урока не должен меняться при повторении");
    }

    /** Точность подтянулась до порога (60%) — /next открывает переход на урок 2. */
    @Test
    void improvedAccuracy_nextAdvances() {
        statsRepo.recordAnswer(new AnswerEvent(PEER, bookId, 1, 0, true, BASE));
        statsRepo.recordAnswer(new AnswerEvent(PEER, bookId, 1, 1, false, BASE));
        // Досдали: 3 из 5 = 60% — уже не слабый
        statsRepo.recordAnswer(new AnswerEvent(PEER, bookId, 1, 0, true, BASE));
        statsRepo.recordAnswer(new AnswerEvent(PEER, bookId, 1, 2, true, BASE));
        statsRepo.recordAnswer(new AnswerEvent(PEER, bookId, 1, 3, true, BASE));

        String result = nextCommand.execute(new MessageContext(PEER, "", List.of()));

        assertTrue(result.contains("Переход к следующему уроку"), result);
        assertEquals(2, progressRepo.findByPeerId(PEER).getCurrentLessonNumber());
    }
}
