package ru.studybot.stats;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ru.studybot.model.AnswerEvent;
import ru.studybot.repository.UserStatsRepository;
import ru.studybot.repository.impl.InMemoryUserStatsRepository;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Модульные тесты адаптивной логики (Задача 6, часть разработчика 1).
 * Всё время — через Clock.fixed: никакого ожидания реального времени (п. 3 ТЗ).
 * Тестовые vk_id — диапазон разработчика 1 (900 000 000+), п. 9.3 ТЗ.
 */
class AdaptiveLearningServiceTest {

    private static final long PEER = 900_000_001L;
    private static final String BOOK = "test-book-adaptive";
    private static final Instant ANSWER_TIME = Instant.parse("2026-12-01T10:00:00Z");

    private UserStatsRepository statsRepo;
    private StatsService statsService;
    private AdaptiveLearningService service;

    @BeforeEach
    void setUp() {
        statsRepo = new InMemoryUserStatsRepository();
        statsService = new StatsService(statsRepo, Clock.fixed(ANSWER_TIME, ZoneId.of("UTC")));
        service = new AdaptiveLearningService(statsService, statsRepo,
                Clock.fixed(ANSWER_TIME, ZoneId.of("UTC")));
    }

    /** Урок слабый (2 попытки, 50%) → /next повторяет его, не пропускает (п. 8 ТЗ). */
    @Test
    void weakLesson_nextReturnsSameLesson() {
        statsRepo.recordAnswer(new AnswerEvent(PEER, BOOK, 1, 0, true, ANSWER_TIME));
        statsRepo.recordAnswer(new AnswerEvent(PEER, BOOK, 1, 1, false, ANSWER_TIME));

        assertEquals(1, service.nextLessonNumber(PEER, BOOK, 1),
                "Слабый урок повторяется до порога");
        assertTrue(service.isWeakLesson(PEER, BOOK, 1));
    }

    /** Урок в норме → обычный переход вперёд. */
    @Test
    void strongLesson_nextAdvances() {
        statsRepo.recordAnswer(new AnswerEvent(PEER, BOOK, 1, 0, true, ANSWER_TIME));
        statsRepo.recordAnswer(new AnswerEvent(PEER, BOOK, 1, 1, true, ANSWER_TIME));

        assertEquals(2, service.nextLessonNumber(PEER, BOOK, 1));
        assertFalse(service.isWeakLesson(PEER, BOOK, 1));
    }

    /** Статистики нет вовсе → урок не слабый, переход обычный. */
    @Test
    void noStats_nextAdvances() {
        assertEquals(2, service.nextLessonNumber(PEER, BOOK, 1));
    }

    /** Ровно порог (60%) — не слабый, переход открыт (контракт StatsService). */
    @Test
    void exactThreshold_nextAdvances() {
        for (int i = 0; i < 3; i++) statsRepo.recordAnswer(new AnswerEvent(PEER, BOOK, 1, i, true, ANSWER_TIME));
        for (int i = 0; i < 2; i++) statsRepo.recordAnswer(new AnswerEvent(PEER, BOOK, 1, i, false, ANSWER_TIME));
        // 3 из 5 = 60% — не слабый

        assertEquals(2, service.nextLessonNumber(PEER, BOOK, 1));
    }

    /** Ответов нет — подсказка «давно не повторял» не показывается. */
    @Test
    void shouldSuggestRepeat_falseWhenNoAnswers() {
        assertFalse(service.shouldSuggestRepeat(PEER, BOOK));
    }

    /** Прошло 6 дней — ещё рано. */
    @Test
    void shouldSuggestRepeat_falseWithinSixDays() {
        statsRepo.recordAnswer(new AnswerEvent(PEER, BOOK, 1, 0, true, ANSWER_TIME));
        Instant sixDaysLater = ANSWER_TIME.plus(AdaptiveLearningService.REPEAT_AFTER.minusDays(1));
        service = new AdaptiveLearningService(statsService, statsRepo,
                Clock.fixed(sixDaysLater, ZoneId.of("UTC")));
        assertFalse(service.shouldSuggestRepeat(PEER, BOOK));
    }

    /** Ровно 7 дней — ещё не «давно» (сравнение строго больше). */
    @Test
    void shouldSuggestRepeat_falseAtExactlySevenDays() {
        statsRepo.recordAnswer(new AnswerEvent(PEER, BOOK, 1, 0, true, ANSWER_TIME));
        Instant exactlyWeek = ANSWER_TIME.plus(AdaptiveLearningService.REPEAT_AFTER);
        service = new AdaptiveLearningService(statsService, statsRepo,
                Clock.fixed(exactlyWeek, ZoneId.of("UTC")));
        assertFalse(service.shouldSuggestRepeat(PEER, BOOK));
    }

    /** Больше 7 дней — пора напомнить. */
    @Test
    void shouldSuggestRepeat_trueAfterWeek() {
        statsRepo.recordAnswer(new AnswerEvent(PEER, BOOK, 1, 0, true, ANSWER_TIME));
        Instant weekPlusDay = ANSWER_TIME.plus(AdaptiveLearningService.REPEAT_AFTER).plusSeconds(86400);
        service = new AdaptiveLearningService(statsService, statsRepo,
                Clock.fixed(weekPlusDay, ZoneId.of("UTC")));
        assertTrue(service.shouldSuggestRepeat(PEER, BOOK));
    }

    /** Clock обязателен — как и в StatsService. */
    @Test
    void clockIsRequired() {
        assertThrows(NullPointerException.class,
                () -> new AdaptiveLearningService(statsService, statsRepo, null));
    }
}
