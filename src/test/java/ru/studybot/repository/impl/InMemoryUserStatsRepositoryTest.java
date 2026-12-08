package ru.studybot.repository.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ru.studybot.model.AnswerEvent;
import ru.studybot.repository.UserStatsRepository;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Модульные тесты для {@link InMemoryUserStatsRepository} (Задача 6, п. 9.1 ТЗ).
 * <p>
 * Проверяют:
 * <ul>
 *     <li>Запись и чтение событий (round-trip).</li>
 *     <li>Изоляцию пользователей (данные одного не видны другому).</li>
 *     <li>Пустые запросы (нет ответов → пустая карта / null).</li>
 *     <li>Вопрос/урок вне диапазона не ломают репозиторий.</li>
 * </ul>
 * </p>
 * <p>
 * <b>Конвенция ТЗ (п. 9.3):</b> тестовые vk_id — из диапазона 800 000 000–800 999 999.
 * </p>
 * <p>
 * <b>Важно:</b> все тесты используют {@link Instant} напрямую, без {@code Instant.now()} —
 * момент времени задаётся явно через конструктор {@link AnswerEvent}.
 * </p>
 */
class InMemoryUserStatsRepositoryTest {

    // Тестовые peerId из диапазона разработчика 2 (800_000_000–800_999_999)
    private static final long TEST_PEER_1 = 800_000_001L;
    private static final long TEST_PEER_2 = 800_000_002L;
    private static final String TEST_BOOK_ID = "test-book-uuid";

    private UserStatsRepository repository;

    @BeforeEach
    void setUp() {
        // Каждый тест получает свежий репозиторий — изоляция гарантирована
        repository = new InMemoryUserStatsRepository();
    }

    // ==================== ТЕСТЫ ЗАПИСИ И ЧТЕНИЯ ====================

    @Test
    void testRecordAndFindAnswers_RoundTrip() {
        // Записываем несколько событий
        Instant now = Instant.parse("2026-12-08T10:00:00Z");
        AnswerEvent event1 = new AnswerEvent(TEST_PEER_1, TEST_BOOK_ID, 1, 0, true, now);
        AnswerEvent event2 = new AnswerEvent(TEST_PEER_1, TEST_BOOK_ID, 1, 1, false, now.plusSeconds(10));
        AnswerEvent event3 = new AnswerEvent(TEST_PEER_1, TEST_BOOK_ID, 2, 0, true, now.plusSeconds(20));

        repository.recordAnswer(event1);
        repository.recordAnswer(event2);
        repository.recordAnswer(event3);

        // Читаем обратно
        List<AnswerEvent> answers = repository.findAnswers(TEST_PEER_1, TEST_BOOK_ID);

        assertEquals(3, answers.size(), "Должны вернуться все три события");
        assertEquals(event1, answers.get(0));
        assertEquals(event2, answers.get(1));
        assertEquals(event3, answers.get(2));
    }

    @Test
    void testLessonAccuracy_CalculatesCorrectly() {
        Instant now = Instant.parse("2026-12-08T10:00:00Z");

        // Урок 1: 2 верных из 3 (точность 66%)
        repository.recordAnswer(new AnswerEvent(TEST_PEER_1, TEST_BOOK_ID, 1, 0, true, now));
        repository.recordAnswer(new AnswerEvent(TEST_PEER_1, TEST_BOOK_ID, 1, 1, true, now));
        repository.recordAnswer(new AnswerEvent(TEST_PEER_1, TEST_BOOK_ID, 1, 2, false, now));

        // Урок 2: 1 верный из 1 (точность 100%)
        repository.recordAnswer(new AnswerEvent(TEST_PEER_1, TEST_BOOK_ID, 2, 0, true, now));

        Map<Integer, int[]> accuracy = repository.lessonAccuracy(TEST_PEER_1, TEST_BOOK_ID);

        assertEquals(2, accuracy.size(), "Должны быть два урока");
        assertArrayEquals(new int[]{2, 3}, accuracy.get(1), "Урок 1: 2 верных из 3");
        assertArrayEquals(new int[]{1, 1}, accuracy.get(2), "Урок 2: 1 верный из 1");
    }

    @Test
    void testQuestionAccuracy_CalculatesCorrectly() {
        Instant now = Instant.parse("2026-12-08T10:00:00Z");

        // Урок 1, вопрос 0: 1 верный из 2
        repository.recordAnswer(new AnswerEvent(TEST_PEER_1, TEST_BOOK_ID, 1, 0, true, now));
        repository.recordAnswer(new AnswerEvent(TEST_PEER_1, TEST_BOOK_ID, 1, 0, false, now));

        // Урок 1, вопрос 1: 2 верных из 2
        repository.recordAnswer(new AnswerEvent(TEST_PEER_1, TEST_BOOK_ID, 1, 1, true, now));
        repository.recordAnswer(new AnswerEvent(TEST_PEER_1, TEST_BOOK_ID, 1, 1, true, now));

        Map<Integer, int[]> accuracy = repository.questionAccuracy(TEST_PEER_1, TEST_BOOK_ID, 1);

        assertEquals(2, accuracy.size());
        assertArrayEquals(new int[]{1, 2}, accuracy.get(0), "Вопрос 0: 1 верный из 2");
        assertArrayEquals(new int[]{2, 2}, accuracy.get(1), "Вопрос 1: 2 верных из 2");
    }

    // ==================== ТЕСТЫ ИЗОЛЯЦИИ ПОЛЬЗОВАТЕЛЕЙ ====================

    @Test
    void testIsolationBetweenUsers() {
        Instant now = Instant.parse("2026-12-08T10:00:00Z");

        // Пользователь 1 отвечает
        repository.recordAnswer(new AnswerEvent(TEST_PEER_1, TEST_BOOK_ID, 1, 0, true, now));

        // Пользователь 2 отвечает
        repository.recordAnswer(new AnswerEvent(TEST_PEER_2, TEST_BOOK_ID, 1, 0, false, now));

        // Проверяем изоляцию
        List<AnswerEvent> peer1Answers = repository.findAnswers(TEST_PEER_1, TEST_BOOK_ID);
        List<AnswerEvent> peer2Answers = repository.findAnswers(TEST_PEER_2, TEST_BOOK_ID);

        assertEquals(1, peer1Answers.size(), "Пользователь 1 видит только свои ответы");
        assertEquals(1, peer2Answers.size(), "Пользователь 2 видит только свои ответы");
        assertTrue(peer1Answers.get(0).isCorrect(), "Ответ пользователя 1 — верный");
        assertFalse(peer2Answers.get(0).isCorrect(), "Ответ пользователя 2 — неверный");
    }

    // ==================== ТЕСТЫ ПУСТЫХ ЗАПРОСОВ ====================

    @Test
    void testEmptyQueries_ReturnEmptyOrNull() {
        // Нет ответов вообще
        assertTrue(repository.findAnswers(TEST_PEER_1, TEST_BOOK_ID).isEmpty());
        assertTrue(repository.lessonAccuracy(TEST_PEER_1, TEST_BOOK_ID).isEmpty());
        assertTrue(repository.questionAccuracy(TEST_PEER_1, TEST_BOOK_ID, 1).isEmpty());
        assertNull(repository.lastAnswerAt(TEST_PEER_1, TEST_BOOK_ID));
    }

    @Test
    void testQuestionOutOfRange_DoesNotBreak() {
        Instant now = Instant.parse("2026-12-08T10:00:00Z");
        repository.recordAnswer(new AnswerEvent(TEST_PEER_1, TEST_BOOK_ID, 1, 0, true, now));

        // Запрашиваем несуществующий урок/вопрос — должно вернуть пустую карту, не упасть
        Map<Integer, int[]> accuracy = repository.questionAccuracy(TEST_PEER_1, TEST_BOOK_ID, 999);
        assertTrue(accuracy.isEmpty(), "Несуществующий урок → пустая карта");
    }

    // ==================== ТЕСТЫ lastAnswerAt ====================

    @Test
    void testLastAnswerAt_ReturnsLatest() {
        Instant time1 = Instant.parse("2026-12-08T10:00:00Z");
        Instant time2 = Instant.parse("2026-12-08T11:00:00Z");
        Instant time3 = Instant.parse("2026-12-08T09:00:00Z");

        repository.recordAnswer(new AnswerEvent(TEST_PEER_1, TEST_BOOK_ID, 1, 0, true, time1));
        repository.recordAnswer(new AnswerEvent(TEST_PEER_1, TEST_BOOK_ID, 1, 1, false, time2));
        repository.recordAnswer(new AnswerEvent(TEST_PEER_1, TEST_BOOK_ID, 2, 0, true, time3));

        Instant last = repository.lastAnswerAt(TEST_PEER_1, TEST_BOOK_ID);
        assertEquals(time2, last, "Должен вернуться самый поздний момент");
    }
}