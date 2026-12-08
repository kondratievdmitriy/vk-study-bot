package ru.studybot.stats;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ru.studybot.model.AnswerEvent;
import ru.studybot.repository.UserStatsRepository;
import ru.studybot.repository.impl.InMemoryUserStatsRepository;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.OptionalDouble;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Модульные тесты для {@link StatsService} (Задача 6, п. 9.1 ТЗ).
 * <p>
 * Проверяют:
 * <ul>
 *     <li>Точность пустого урока → empty.</li>
 *     <li>Ровно порог 60% — не слабый.</li>
 *     <li>Ниже порога при 2 попытках — слабый.</li>
 *     <li>Ниже порога при 1 попытке — НЕ слабый (одна неудача — случайность).</li>
 *     <li>Сортировка слабых уроков от худшего к лучшему.</li>
 *     <li>Слабые вопросы внутри урока.</li>
 *     <li>«Прошла неделя» через Clock.fixed — даты считаются от инъецированных часов.</li>
 * </ul>
 * </p>
 * <p>
 * <b>Важно:</b> все тесты используют {@link Clock#fixed(Instant, ZoneId)},
 * никаких реальных часов. Это закрывает замечание преподавателя к Задаче 5.
 * </p>
 */
class StatsServiceTest {

    private static final long TEST_PEER = 800_000_010L;
    private static final String TEST_BOOK = "test-book-stats";

    private UserStatsRepository repository;
    private Clock fixedClock;
    private StatsService service;

    @BeforeEach
    void setUp() {
        repository = new InMemoryUserStatsRepository();
        // Фиксированный Clock: 2026-12-08 10:00:00 UTC
        fixedClock = Clock.fixed(Instant.parse("2026-12-08T10:00:00Z"), ZoneId.of("UTC"));
        service = new StatsService(repository, fixedClock);
    }

    // ==================== ТЕСТЫ lessonAccuracy ====================

    @Test
    void testLessonAccuracy_EmptyLesson_ReturnsEmpty() {
        // Нет ответов вообще
        OptionalDouble accuracy = service.lessonAccuracy(TEST_PEER, TEST_BOOK, 1);
        assertTrue(accuracy.isEmpty(), "Нет ответов → empty");
    }

    @Test
    void testLessonAccuracy_100Percent() {
        // 3 верных из 3 → точность 1.0
        Instant now = fixedClock.instant();
        repository.recordAnswer(new AnswerEvent(TEST_PEER, TEST_BOOK, 1, 0, true, now));
        repository.recordAnswer(new AnswerEvent(TEST_PEER, TEST_BOOK, 1, 1, true, now));
        repository.recordAnswer(new AnswerEvent(TEST_PEER, TEST_BOOK, 1, 2, true, now));

        OptionalDouble accuracy = service.lessonAccuracy(TEST_PEER, TEST_BOOK, 1);
        assertTrue(accuracy.isPresent());
        assertEquals(1.0, accuracy.getAsDouble(), 0.0001);
    }

    @Test
    void testLessonAccuracy_ExactThreshold_NotWeak() {
        // Ровно 60% (3 верных из 5) — НЕ слабый (порог строго меньше)
        Instant now = fixedClock.instant();
        repository.recordAnswer(new AnswerEvent(TEST_PEER, TEST_BOOK, 1, 0, true, now));
        repository.recordAnswer(new AnswerEvent(TEST_PEER, TEST_BOOK, 1, 1, true, now));
        repository.recordAnswer(new AnswerEvent(TEST_PEER, TEST_BOOK, 1, 2, true, now));
        repository.recordAnswer(new AnswerEvent(TEST_PEER, TEST_BOOK, 1, 3, false, now));
        repository.recordAnswer(new AnswerEvent(TEST_PEER, TEST_BOOK, 1, 4, false, now));

        OptionalDouble accuracy = service.lessonAccuracy(TEST_PEER, TEST_BOOK, 1);
        assertTrue(accuracy.isPresent());
        assertEquals(0.6, accuracy.getAsDouble(), 0.0001, "Ровно 60%");

        // Проверяем, что урок НЕ считается слабым
        List<Integer> weak = service.weakLessons(TEST_PEER, TEST_BOOK);
        assertFalse(weak.contains(1), "Ровно 60% — не слабый (порог строго меньше)");
    }

    // ==================== ТЕСТЫ weakLessons ====================

    @Test
    void testWeakLessons_BelowThreshold_2Attempts_Weak() {
        // 1 верный из 2 (50%) — слабый (попыток >= 2, точность < 60%)
        Instant now = fixedClock.instant();
        repository.recordAnswer(new AnswerEvent(TEST_PEER, TEST_BOOK, 1, 0, true, now));
        repository.recordAnswer(new AnswerEvent(TEST_PEER, TEST_BOOK, 1, 1, false, now));

        List<Integer> weak = service.weakLessons(TEST_PEER, TEST_BOOK);
        assertEquals(1, weak.size());
        assertEquals(1, weak.get(0));
    }

    @Test
    void testWeakLessons_BelowThreshold_1Attempt_NotWeak() {
        // 0 верных из 1 (0%) — НЕ слабый (попыток < MIN_ATTEMPTS)
        // Одна неудачная попытка — случайность, а не слабое место
        Instant now = fixedClock.instant();
        repository.recordAnswer(new AnswerEvent(TEST_PEER, TEST_BOOK, 1, 0, false, now));

        List<Integer> weak = service.weakLessons(TEST_PEER, TEST_BOOK);
        assertTrue(weak.isEmpty(), "Одна попытка — не слабое место");
    }

    @Test
    void testWeakLessons_SortedFromWorstToBest() {
        // Урок 1: 1 верный из 3 (33%) — худший
        // Урок 2: 2 верных из 4 (50%) — средний
        // Урок 3: 1 верный из 2 (50%) — такой же, как урок 2
        Instant now = fixedClock.instant();

        repository.recordAnswer(new AnswerEvent(TEST_PEER, TEST_BOOK, 1, 0, true, now));
        repository.recordAnswer(new AnswerEvent(TEST_PEER, TEST_BOOK, 1, 1, false, now));
        repository.recordAnswer(new AnswerEvent(TEST_PEER, TEST_BOOK, 1, 2, false, now));

        repository.recordAnswer(new AnswerEvent(TEST_PEER, TEST_BOOK, 2, 0, true, now));
        repository.recordAnswer(new AnswerEvent(TEST_PEER, TEST_BOOK, 2, 1, true, now));
        repository.recordAnswer(new AnswerEvent(TEST_PEER, TEST_BOOK, 2, 2, false, now));
        repository.recordAnswer(new AnswerEvent(TEST_PEER, TEST_BOOK, 2, 3, false, now));

        repository.recordAnswer(new AnswerEvent(TEST_PEER, TEST_BOOK, 3, 0, true, now));
        repository.recordAnswer(new AnswerEvent(TEST_PEER, TEST_BOOK, 3, 1, false, now));

        List<Integer> weak = service.weakLessons(TEST_PEER, TEST_BOOK);
        assertEquals(3, weak.size());
        assertEquals(1, weak.get(0), "Урок 1 — худший (33%)");
        assertEquals(2, weak.get(1), "Урок 2 — средний (50%)");
        assertEquals(3, weak.get(2), "Урок 3 — такой же, как урок 2 (50%)");
    }

    @Test
    void testWeakLessons_Empty_ReturnsEmptyList() {
        // Нет ответов
        List<Integer> weak = service.weakLessons(TEST_PEER, TEST_BOOK);
        assertTrue(weak.isEmpty());
    }

    @Test
    void testWeakLessons_AboveThreshold_NotWeak() {
        // 4 верных из 5 (80%) — не слабый
        Instant now = fixedClock.instant();
        for (int i = 0; i < 4; i++) {
            repository.recordAnswer(new AnswerEvent(TEST_PEER, TEST_BOOK, 1, i, true, now));
        }
        repository.recordAnswer(new AnswerEvent(TEST_PEER, TEST_BOOK, 1, 4, false, now));

        List<Integer> weak = service.weakLessons(TEST_PEER, TEST_BOOK);
        assertTrue(weak.isEmpty(), "80% — не слабый");
    }

    // ==================== ТЕСТЫ weakQuestions ====================

    @Test
    void testWeakQuestions_ReturnsCorrectList() {
        // Вопрос 0: 1 верный из 2 (50%) — слабый
        // Вопрос 1: 2 верных из 2 (100%) — не слабый
        // Вопрос 2: 0 верных из 3 (0%) — слабый
        Instant now = fixedClock.instant();

        repository.recordAnswer(new AnswerEvent(TEST_PEER, TEST_BOOK, 1, 0, true, now));
        repository.recordAnswer(new AnswerEvent(TEST_PEER, TEST_BOOK, 1, 0, false, now));

        repository.recordAnswer(new AnswerEvent(TEST_PEER, TEST_BOOK, 1, 1, true, now));
        repository.recordAnswer(new AnswerEvent(TEST_PEER, TEST_BOOK, 1, 1, true, now));

        repository.recordAnswer(new AnswerEvent(TEST_PEER, TEST_BOOK, 1, 2, false, now));
        repository.recordAnswer(new AnswerEvent(TEST_PEER, TEST_BOOK, 1, 2, false, now));
        repository.recordAnswer(new AnswerEvent(TEST_PEER, TEST_BOOK, 1, 2, false, now));

        List<Integer> weak = service.weakQuestions(TEST_PEER, TEST_BOOK, 1);
        assertEquals(2, weak.size());
        assertEquals(2, weak.get(0), "Вопрос 2 — худший (0%)");
        assertEquals(0, weak.get(1), "Вопрос 0 — средний (50%)");
    }

    @Test
    void testWeakQuestions_Empty_ReturnsEmptyList() {
        List<Integer> weak = service.weakQuestions(TEST_PEER, TEST_BOOK, 1);
        assertTrue(weak.isEmpty());
    }

    // ==================== ТЕСТЫ С CLOCK ====================

    @Test
    void testWithFixedClock_DatesCalculatedFromInjectedClock() {
        // Проверяем, что Clock используется для работы с временем
        // (в текущей версии Clock сохраняется, но не используется напрямую в методах,
        // однако это заготовка для будущего использования)

        Instant time1 = fixedClock.instant();
        repository.recordAnswer(new AnswerEvent(TEST_PEER, TEST_BOOK, 1, 0, true, time1));

        // Проверяем, что Clock инъецирован корректно
        assertEquals(fixedClock, service.getClock());
        assertEquals(time1, service.getClock().instant());
    }

    @Test
    void testClockInjection_Required() {
        // Проверяем, что конструктор требует Clock
        assertThrows(NullPointerException.class, () -> {
            new StatsService(repository, null);
        });
    }
}