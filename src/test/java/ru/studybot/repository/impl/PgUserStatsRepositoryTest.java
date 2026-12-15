package ru.studybot.repository.impl;

import org.junit.jupiter.api.*;
import ru.studybot.db.Database;
import ru.studybot.model.AnswerEvent;
import ru.studybot.repository.UserStatsRepository;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Интеграционные тесты для {@link PgUserStatsRepository} (Задача 6, п. 9.1 ТЗ).
 * <p>
 * Проверяют:
 * <ul>
 *     <li>Round-trip Instant через TIMESTAMPTZ (время сохраняется и читается без потерь).</li>
 *     <li>Изоляцию пользователей (данные одного не видны другому).</li>
 *     <li>Пустые запросы (нет ответов → пустая карта / null).</li>
 *     <li>Точность после нескольких записей.</li>
 *     <li>Чистку в {@code @AfterEach} — база не накапливает мусор.</li>
 * </ul>
 * </p>
 * <p>
 * <b>Конвенция ТЗ (п. 9.3):</b> тестовые vk_id — из диапазона 800 000 000–800 999 999.
 * </p>
 * <p>
 * <b>Важно:</b> тесты используют {@code assumeTrue} при недоступной БД — сборку не ломают.
 * Перед каждым тестом создаётся тестовый пользователь в таблице {@code users}, чтобы
 * внешний ключ {@code fk_answer_log_user} не нарушался.
 * </p>
 */
class PgUserStatsRepositoryTest {

    // Тестовые peerId из диапазона разработчика 2 (800_000_000–800_999_999)
    private static final long TEST_PEER_1 = 800_000_101L;
    private static final long TEST_PEER_2 = 800_000_102L;
    private static final String TEST_BOOK_ID = "test-book-pg-stats";

    private UserStatsRepository repository;

    @BeforeAll
    static void checkDatabaseAvailability() {
        // Пропускаем все тесты, если БД недоступна (не ломаем сборку)
        try (Connection c = Database.getConnection()) {
            // Если подключение успешно — продолжаем
        } catch (Exception e) {
            Assumptions.assumeTrue(false, "PostgreSQL недоступна, тесты пропускаются");
        }
    }

    @BeforeEach
    void setUp() {
        repository = new PgUserStatsRepository();
        // Гарантируем чистоту перед тестом
        cleanup();
        // Создаём тестовых пользователей в users, чтобы FK не нарушался
        createTestUser(TEST_PEER_1);
        createTestUser(TEST_PEER_2);
    }

    @AfterEach
    void tearDown() {
        // ОБЯЗАТЕЛЬНАЯ ОЧИСТКА: удаляем тестовые данные
        cleanup();
    }

    /**
     * Удаляет все тестовые записи из answer_log и users.
     */
    private void cleanup() {
        try (Connection c = Database.getConnection()) {
            // Сначала удаляем из answer_log (из-за FK)
            try (PreparedStatement ps = c.prepareStatement(
                    "DELETE FROM answer_log WHERE vk_id >= 800000000 AND vk_id < 801000000")) {
                ps.executeUpdate();
            }
            // Затем удаляем из users
            try (PreparedStatement ps = c.prepareStatement(
                    "DELETE FROM users WHERE vk_id >= 800000000 AND vk_id < 801000000")) {
                ps.executeUpdate();
            }
        } catch (SQLException e) {
            throw new RuntimeException("Не удалось очистить тестовые данные из БД", e);
        }
    }

    /**
     * Создаёт тестового пользователя в таблице users.
     */
    private void createTestUser(long peerId) {
        try (Connection c = Database.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO users (vk_id) VALUES (?) ON CONFLICT (vk_id) DO NOTHING")) {
            ps.setLong(1, peerId);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new RuntimeException("Не удалось создать тестового пользователя", e);
        }
    }

    // ==================== ТЕСТЫ ROUND-TRIP ====================

    @Test
    void testRecordAndFindAnswers_RoundTrip() {
        Instant time1 = Instant.parse("2026-12-08T10:00:00Z");
        Instant time2 = Instant.parse("2026-12-08T11:30:00Z");

        AnswerEvent event1 = new AnswerEvent(TEST_PEER_1, TEST_BOOK_ID, 1, 0, true, time1);
        AnswerEvent event2 = new AnswerEvent(TEST_PEER_1, TEST_BOOK_ID, 1, 1, false, time2);

        repository.recordAnswer(event1);
        repository.recordAnswer(event2);

        List<AnswerEvent> answers = repository.findAnswers(TEST_PEER_1, TEST_BOOK_ID);

        assertEquals(2, answers.size());
        assertEquals(event1.getPeerId(), answers.get(0).getPeerId());
        assertEquals(event1.getBookId(), answers.get(0).getBookId());
        assertEquals(event1.getLessonNumber(), answers.get(0).getLessonNumber());
        assertEquals(event1.getQuestionIndex(), answers.get(0).getQuestionIndex());
        assertEquals(event1.isCorrect(), answers.get(0).isCorrect());
        // Round-trip Instant через TIMESTAMPTZ
        assertEquals(time1, answers.get(0).getAnsweredAt());
        assertEquals(time2, answers.get(1).getAnsweredAt());
    }

    // ==================== ТЕСТЫ ИЗОЛЯЦИИ ====================

    @Test
    void testIsolationBetweenUsers() {
        Instant now = Instant.parse("2026-12-08T10:00:00Z");

        repository.recordAnswer(new AnswerEvent(TEST_PEER_1, TEST_BOOK_ID, 1, 0, true, now));
        repository.recordAnswer(new AnswerEvent(TEST_PEER_2, TEST_BOOK_ID, 1, 0, false, now));

        List<AnswerEvent> peer1Answers = repository.findAnswers(TEST_PEER_1, TEST_BOOK_ID);
        List<AnswerEvent> peer2Answers = repository.findAnswers(TEST_PEER_2, TEST_BOOK_ID);

        assertEquals(1, peer1Answers.size());
        assertEquals(1, peer2Answers.size());
        assertTrue(peer1Answers.get(0).isCorrect());
        assertFalse(peer2Answers.get(0).isCorrect());
    }

    // ==================== ТЕСТЫ ПУСТЫХ ЗАПРОСОВ ====================

    @Test
    void testEmptyQueries_ReturnEmptyOrNull() {
        assertTrue(repository.findAnswers(TEST_PEER_1, TEST_BOOK_ID).isEmpty());
        assertTrue(repository.lessonAccuracy(TEST_PEER_1, TEST_BOOK_ID).isEmpty());
        assertTrue(repository.questionAccuracy(TEST_PEER_1, TEST_BOOK_ID, 1).isEmpty());
        assertNull(repository.lastAnswerAt(TEST_PEER_1, TEST_BOOK_ID));
    }

    // ==================== ТЕСТЫ ТОЧНОСТИ ====================

    @Test
    void testLessonAccuracy_AfterMultipleRecords() {
        Instant now = Instant.parse("2026-12-08T10:00:00Z");

        // Урок 1: 2 верных из 3
        repository.recordAnswer(new AnswerEvent(TEST_PEER_1, TEST_BOOK_ID, 1, 0, true, now));
        repository.recordAnswer(new AnswerEvent(TEST_PEER_1, TEST_BOOK_ID, 1, 1, true, now));
        repository.recordAnswer(new AnswerEvent(TEST_PEER_1, TEST_BOOK_ID, 1, 2, false, now));

        // Урок 2: 1 верный из 1
        repository.recordAnswer(new AnswerEvent(TEST_PEER_1, TEST_BOOK_ID, 2, 0, true, now));

        Map<Integer, int[]> accuracy = repository.lessonAccuracy(TEST_PEER_1, TEST_BOOK_ID);

        assertEquals(2, accuracy.size());
        assertArrayEquals(new int[]{2, 3}, accuracy.get(1));
        assertArrayEquals(new int[]{1, 1}, accuracy.get(2));
    }

    @Test
    void testQuestionAccuracy_AfterMultipleRecords() {
        Instant now = Instant.parse("2026-12-08T10:00:00Z");

        // Вопрос 0: 1 верный из 2
        repository.recordAnswer(new AnswerEvent(TEST_PEER_1, TEST_BOOK_ID, 1, 0, true, now));
        repository.recordAnswer(new AnswerEvent(TEST_PEER_1, TEST_BOOK_ID, 1, 0, false, now));

        // Вопрос 1: 2 верных из 2
        repository.recordAnswer(new AnswerEvent(TEST_PEER_1, TEST_BOOK_ID, 1, 1, true, now));
        repository.recordAnswer(new AnswerEvent(TEST_PEER_1, TEST_BOOK_ID, 1, 1, true, now));

        Map<Integer, int[]> accuracy = repository.questionAccuracy(TEST_PEER_1, TEST_BOOK_ID, 1);

        assertEquals(2, accuracy.size());
        assertArrayEquals(new int[]{1, 2}, accuracy.get(0));
        assertArrayEquals(new int[]{2, 2}, accuracy.get(1));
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
        assertEquals(time2, last);
    }
}