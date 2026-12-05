package ru.studybot.repository.impl;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ru.studybot.db.Database;
import ru.studybot.repository.UserProgressRepository;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Интеграционные тесты для методов расписания в {@link PgUserProgressRepository}
 * (Задача 5, п. 7 ТЗ).
 * <p>
 * <b>Что проверяют эти тесты:</b>
 * <ul>
 *     <li>{@code findScheduleSettings} возвращает {@code null} для нового пользователя.</li>
 *     <li>{@code saveScheduleSettings} сохраняет JSON и {@code findScheduleSettings}
 *         возвращает его без изменений (round-trip).</li>
 *     <li>Upsert-логика: повторный вызов {@code saveScheduleSettings} для того же
 *         {@code vk_id} обновляет колонку {@code schedule_settings}, не создавая
 *         дубликатов и не затирая другие поля (progress, current_book_id и т.д.).</li>
 *     <li>Очистка тестовых данных в {@code @AfterEach} — база не накапливает мусор.</li>
 * </ul>
 * </p>
 * <p>
 * <b>Требования ТЗ (п. 7):</b>
 * <ul>
 *     <li>Тестовые vk_id — только из диапазона 900 000 000+ (конвенция TEST_PEER_ID_BASE).</li>
 *     <li>Чистка в {@code @AfterEach}.</li>
 *     <li>Тесты добавляются поверх существующих из Задачи 4, не ломая их.</li>
 * </ul>
 * </p>
 * <p>
 * <b>Важно:</b> эти тесты требуют работающую PostgreSQL. Если БД недоступна,
 * тесты упадут с понятной ошибкой. В CI/CD они должны запускаться только
 * при наличии тестовой БД (обычно это настраивается через профили Maven).
 * </p>
 */
class PgUserProgressRepositoryScheduleTest {

    /**
     * Базовый ID для тестовых пользователей (согласно конвенции из ТЗ, п. 7).
     * Все тестовые vk_id должны быть >= этого значения, чтобы очистка через
     * {@code DELETE FROM users WHERE vk_id >= TEST_PEER_ID_BASE} не задела
     * реальных пользователей.
     */
    private static final long TEST_PEER_ID_BASE = 900_000_000L;

    /** Тестовый peerId для проверки сохранения/чтения. */
    private static final long TEST_PEER_ID_1 = TEST_PEER_ID_BASE + 1;

    /** Второй тестовый peerId для проверки upsert-логики. */
    private static final long TEST_PEER_ID_2 = TEST_PEER_ID_BASE + 2;

    private UserProgressRepository repository;

    @BeforeEach
    void setUp() {
        repository = new PgUserProgressRepository();
        // Гарантируем чистоту перед каждым тестом (на случай, если предыдущий тест упал)
        cleanup();
    }

    @AfterEach
    void tearDown() {
        // ОБЯЗАТЕЛЬНАЯ ОЧИСТКА: удаляем тестовые данные, чтобы база не накапливала мусор.
        // Это требование п. 7 ТЗ: "чистка в @AfterEach — база не должна накапливать мусор".
        cleanup();
    }

    /**
     * Удаляет все тестовые записи из таблицы users.
     * <p>
     * Используем {@code WHERE vk_id >= TEST_PEER_ID_BASE}, чтобы не задеть реальных
     * пользователей. Это безопаснее, чем {@code TRUNCATE} или {@code DELETE} без условий.
     * </p>
     */
    private void cleanup() {
        try (Connection c = Database.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "DELETE FROM users WHERE vk_id >= ?")) {
            ps.setLong(1, TEST_PEER_ID_BASE);
            ps.executeUpdate();
        } catch (SQLException e) {
            // Если БД недоступна, тесты всё равно должны честно упасть с понятной ошибкой
            throw new RuntimeException("Не удалось очистить тестовые данные из БД", e);
        }
    }

    // ==================== ТЕСТЫ ЧТЕНИЯ ====================

    @Test
    void testFindScheduleSettings_ReturnsNull_WhenUserDoesNotExist() {
        // Пользователя вообще нет в таблице users
        String result = repository.findScheduleSettings(TEST_PEER_ID_1);
        assertNull(result, "Для несуществующего пользователя должно возвращаться null");
    }

    @Test
    void testFindScheduleSettings_ReturnsNull_WhenUserExistsButNoSchedule() {
        // Создаём пользователя без расписания (через обычный save)
        ru.studybot.model.UserProgress progress = new ru.studybot.model.UserProgress(TEST_PEER_ID_1);
        progress.setBookId("test_book");
        progress.setCurrentLessonNumber(1);
        repository.save(progress);

        // Расписание не задано — должно быть null
        String result = repository.findScheduleSettings(TEST_PEER_ID_1);
        assertNull(result, "Для пользователя без расписания должно возвращаться null");
    }

    // ==================== ТЕСТЫ СОХРАНЕНИЯ И ROUND-TRIP ====================

    @Test
    void testSaveAndFindScheduleSettings_RoundTrip() {
        // JSON, который мы сохраняем (типичный формат из команды /schedule)
        String expectedJson = "{\"enabled\":true,\"time\":\"19:00\",\"days\":[\"MONDAY\",\"WEDNESDAY\"],"
                + "\"message\":\"Пора заниматься!\",\"lastSent\":null}";

        // Сохраняем
        repository.saveScheduleSettings(TEST_PEER_ID_1, expectedJson);

        // Читаем обратно
        String actualJson = repository.findScheduleSettings(TEST_PEER_ID_1);

        // Проверяем round-trip: JSON должен сохраниться без изменений
        assertNotNull(actualJson, "После сохранения JSON не должен быть null");
        assertEquals(expectedJson, actualJson, "JSON должен сохраниться и прочитаться без изменений");
    }

    @Test
    void testSaveScheduleSettings_CreatesNewUser_WhenNotExists() {
        // Пользователя нет в БД, но мы сохраняем расписание
        String json = "{\"enabled\":true,\"time\":\"10:00\",\"days\":[\"FRIDAY\"],\"message\":\"test\",\"lastSent\":null}";

        repository.saveScheduleSettings(TEST_PEER_ID_1, json);

        // Должно сработать как INSERT (создание новой строки)
        String result = repository.findScheduleSettings(TEST_PEER_ID_1);
        assertNotNull(result);
        assertEquals(json, result);
    }

    // ==================== ТЕСТЫ UPSERT ====================

    @Test
    void testSaveScheduleSettings_UpsertBehavior_UpdatesExisting() {
        String json1 = "{\"enabled\":true,\"time\":\"10:00\",\"days\":[\"MONDAY\"],\"message\":\"test1\",\"lastSent\":null}";
        String json2 = "{\"enabled\":false,\"time\":\"18:30\",\"days\":[\"TUESDAY\",\"THURSDAY\"],\"message\":\"test2\",\"lastSent\":\"2026-12-05\"}";

        // Первое сохранение (INSERT)
        repository.saveScheduleSettings(TEST_PEER_ID_1, json1);
        assertEquals(json1, repository.findScheduleSettings(TEST_PEER_ID_1));

        // Второе сохранение того же пользователя (UPDATE через ON CONFLICT)
        repository.saveScheduleSettings(TEST_PEER_ID_1, json2);

        // Должен вернуться новый JSON, а не старый
        String result = repository.findScheduleSettings(TEST_PEER_ID_1);
        assertEquals(json2, result, "Upsert должен обновить schedule_settings, а не создать дубликат");
    }

    @Test
    void testSaveScheduleSettings_DoesNotOverwriteOtherFields() {
        // Сначала создаём пользователя с полным прогрессом обучения
        ru.studybot.model.UserProgress progress = new ru.studybot.model.UserProgress(TEST_PEER_ID_1);
        progress.setBookId("java_in_action");
        progress.setCurrentLessonNumber(5);
        progress.setStatus(ru.studybot.model.UserProgress.Status.STUDYING);
        repository.save(progress);

        // Теперь сохраняем расписание (через отдельный метод)
        String scheduleJson = "{\"enabled\":true,\"time\":\"19:00\",\"days\":[\"MONDAY\"],\"message\":\"test\",\"lastSent\":null}";
        repository.saveScheduleSettings(TEST_PEER_ID_1, scheduleJson);

        // Проверяем, что прогресс обучения НЕ затёрся
        ru.studybot.model.UserProgress loaded = repository.findByPeerId(TEST_PEER_ID_1);
        assertNotNull(loaded);
        assertEquals("java_in_action", loaded.getBookId(), "current_book_id не должен измениться");
        assertEquals(5, loaded.getCurrentLessonNumber(), "current_lesson не должен измениться");
        assertEquals(ru.studybot.model.UserProgress.Status.STUDYING, loaded.getStatus(), "status не должен измениться");

        // И расписание при этом сохранилось
        assertEquals(scheduleJson, repository.findScheduleSettings(TEST_PEER_ID_1));
    }

    // ==================== ТЕСТЫ НЕСКОЛЬКИХ ПОЛЬЗОВАТЕЛЕЙ ====================

    @Test
    void testSaveScheduleSettings_MultipleUsers_Independent() {
        String json1 = "{\"enabled\":true,\"time\":\"09:00\",\"days\":[\"MONDAY\"],\"message\":\"user1\",\"lastSent\":null}";
        String json2 = "{\"enabled\":false,\"time\":\"20:00\",\"days\":[\"FRIDAY\"],\"message\":\"user2\",\"lastSent\":\"2026-12-01\"}";

        repository.saveScheduleSettings(TEST_PEER_ID_1, json1);
        repository.saveScheduleSettings(TEST_PEER_ID_2, json2);

        // Каждый пользователь должен иметь своё независимое расписание
        assertEquals(json1, repository.findScheduleSettings(TEST_PEER_ID_1));
        assertEquals(json2, repository.findScheduleSettings(TEST_PEER_ID_2));
    }

    // ==================== ТЕСТЫ ГРАНИЧНЫХ СЛУЧАЕВ ====================

    @Test
    void testSaveScheduleSettings_EmptyJson() {
        // Пустая строка — допустимый случай (например, сброс настроек)
        repository.saveScheduleSettings(TEST_PEER_ID_1, "");

        String result = repository.findScheduleSettings(TEST_PEER_ID_1);
        assertEquals("", result, "Пустая строка должна сохраниться как есть");
    }

    @Test
    void testSaveScheduleSettings_LargeJson() {
        // Большой JSON с множеством полей (проверка, что нет проблем с размером)
        StringBuilder sb = new StringBuilder();
        sb.append("{\"enabled\":true,\"time\":\"12:00\",\"days\":[");
        for (int i = 0; i < 50; i++) {
            sb.append("\"MONDAY\"");
            if (i < 49) sb.append(",");
        }
        sb.append("],\"message\":\"").append("A".repeat(1000)).append("\",\"lastSent\":null}");
        String largeJson = sb.toString();

        repository.saveScheduleSettings(TEST_PEER_ID_1, largeJson);

        String result = repository.findScheduleSettings(TEST_PEER_ID_1);
        assertEquals(largeJson, result, "Большой JSON должен сохраниться без потерь");
    }
}