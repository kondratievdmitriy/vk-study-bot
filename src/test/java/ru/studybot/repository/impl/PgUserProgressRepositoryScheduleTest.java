package ru.studybot.repository.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import ru.studybot.db.Database;
import ru.studybot.model.UserProgress;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Интеграционные тесты расписания (задача 5) против реального PostgreSQL.
 * <p>
 * Колонка schedule_settings имеет тип JSONB: база канонизирует JSON
 * (переупорядочивает ключи, убирает пробелы). Поэтому все сравнения —
 * СЕМАНТИЧЕСКИЕ (через Jackson readTree), а не строковые: строковые
 * assertEquals против JSONB невозможны в принципе.
 * Пустая строка — не валидный JSON: JSONB-колонка обязана её отвергнуть,
 * и тест фиксирует это как контракт схемы, а не дефект.
 * </p>
 * <p>
 * Тестовые vk_id — из диапазона 900 000 000+; чистка в @AfterEach.
 * Если база недоступна — тесты пропускаются (assumeTrue), не ломая сборку.
 * </p>
 */
class PgUserProgressRepositoryScheduleTest {

    private static final long TEST_PEER_ID_BASE = 900_000_000L;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** Стандартный текст напоминания — тот же, что ставит ScheduleCommand. */
    private static final String DEFAULT_MESSAGE =
            "Пора заниматься! Используйте /learn, чтобы продолжить.";

    private static Connection connection;
    private final List<Long> createdPeerIds = new ArrayList<>();

    @BeforeAll
    static void connect() {
        try {
            connection = Database.getConnection();
        } catch (Exception e) {
            connection = null;
        }
        assumeTrue(connection != null,
                "PostgreSQL недоступен — интеграционные тесты расписания пропущены");
    }

    @AfterEach
    void cleanup() {
        if (connection == null) {
            return;
        }
        for (Long peerId : createdPeerIds) {
            try (PreparedStatement ps = connection.prepareStatement(
                    "DELETE FROM users WHERE vk_id = ?")) {
                ps.setLong(1, peerId);
                ps.executeUpdate();
            } catch (SQLException ignored) {
                // чистка не должна ломать результат теста
            }
        }
        createdPeerIds.clear();
    }

    /** Свежий тестовый vk_id: заранее чистим возможный остаток прошлых прогонов. */
    private long newPeerId() {
        long peerId = TEST_PEER_ID_BASE + new Random().nextInt(1_000_000);
        try (PreparedStatement ps = connection.prepareStatement(
                "DELETE FROM users WHERE vk_id = ?")) {
            ps.setLong(1, peerId);
            ps.executeUpdate();
        } catch (SQLException ignored) {
            // нет строки — не страшно
        }
        createdPeerIds.add(peerId);
        return peerId;
    }

    /** JSON расписания в формате задачи 5 со стандартным сообщением напоминания.
     *  Имя отличается от scheduleJsonWithMessage с первого аргумента,
     *  поэтому перегрузки не создают неоднозначности вызова. */
    private static String scheduleJson(String time, String... days) {
        return scheduleJsonWithMessage(time, DEFAULT_MESSAGE, days);
    }

    /** JSON расписания с явным текстом сообщения — нужен тесту LargeJson
     *  (нельзя класть произвольную строку на позицию дней). */
    private static String scheduleJsonWithMessage(String time, String message, String... days) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("enabled", true);
        node.put("time", time);
        ArrayNode arr = node.putArray("days");
        for (String d : days) {
            arr.add(d);
        }
        node.put("message", message);
        node.putNull("lastSent");
        return node.toString();
    }

    /** Семантическое сравнение JSON: jsonb канонизирует текст
     *  (переупорядочивает ключи, убирает пробелы), поэтому строки
     *  сравнивать нельзя — сравниваем структуру. */
    private static void assertSameJson(String expected, String actual) {
        try {
            assertEquals(MAPPER.readTree(expected), MAPPER.readTree(actual),
                    "JSON расписания исказился при хранении в JSONB");
        } catch (Exception e) {
            fail("Не удалось разобрать JSON: " + e.getMessage());
        }
    }

    /** findScheduleSettings для несуществующего пользователя — null. */
    @Test
    void testFindScheduleSettings_ReturnsNull_WhenUserDoesNotExist() {
        PgUserProgressRepository repo = new PgUserProgressRepository();
        assertNull(repo.findScheduleSettings(newPeerId()));
    }

    /** Пользователь есть (прогресс сохранён), расписания нет — null. */
    @Test
    void testFindScheduleSettings_ReturnsNull_WhenUserExistsButNoSchedule() {
        PgUserProgressRepository repo = new PgUserProgressRepository();
        long peerId = newPeerId();
        repo.save(new UserProgress(peerId));
        assertNull(repo.findScheduleSettings(peerId));
    }

    /** JSON сохраняется и читается без семантических потерь. */
    @Test
    void testSaveAndFindScheduleSettings_RoundTrip() {
        PgUserProgressRepository repo = new PgUserProgressRepository();
        long peerId = newPeerId();
        String json = scheduleJson("19:00", "MONDAY");
        repo.saveScheduleSettings(peerId, json);
        assertSameJson(json, repo.findScheduleSettings(peerId));
    }

    /** Upsert создаёт строку пользователя, если его ещё нет. */
    @Test
    void testSaveScheduleSettings_CreatesNewUser_WhenNotExists() {
        PgUserProgressRepository repo = new PgUserProgressRepository();
        long peerId = newPeerId();
        String json = scheduleJson("10:00", "FRIDAY");
        assertNull(repo.findByPeerId(peerId), "перед сохранением пользователя быть не должно");
        repo.saveScheduleSettings(peerId, json);
        assertNotNull(repo.findByPeerId(peerId), "upsert должен создать строку пользователя");
        assertSameJson(json, repo.findScheduleSettings(peerId));
    }

    /** Повторный save обновляет schedule_settings, не создавая дубль. */
    @Test
    void testSaveScheduleSettings_UpsertBehavior_UpdatesExisting() {
        PgUserProgressRepository repo = new PgUserProgressRepository();
        long peerId = newPeerId();
        repo.saveScheduleSettings(peerId, scheduleJson("19:00", "MONDAY"));
        String updated = scheduleJson("10:00", "MONDAY");
        repo.saveScheduleSettings(peerId, updated);

        assertSameJson(updated, repo.findScheduleSettings(peerId));
        long rows = repo.findAll().stream().filter(p -> p.getPeerId() == peerId).count();
        assertEquals(1, rows, "upsert не должен плодить дубли пользователя");
    }

    /** Сохранение расписания не затирает progress и текущую позицию.
     *  bookId не задан намеренно: колонка current_book_id — внешний ключ
     *  на books, «висячая» ссылка упала бы с FK-нарушением до всех проверок. */
    @Test
    void testSaveScheduleSettings_DoesNotOverwriteOtherFields() {
        PgUserProgressRepository repo = new PgUserProgressRepository();
        long peerId = newPeerId();

        UserProgress progress = new UserProgress(peerId);
        progress.setCurrentLessonNumber(5);
        progress.setStatus(UserProgress.Status.STUDYING);
        progress.incrementAttempts();
        repo.save(progress);

        repo.saveScheduleSettings(peerId, scheduleJson("19:00", "MONDAY"));

        UserProgress restored = repo.findByPeerId(peerId);
        assertNotNull(restored);
        assertEquals(5, restored.getCurrentLessonNumber(), "current_lesson затёрт расписанием");
        assertEquals(UserProgress.Status.STUDYING, restored.getStatus(), "progress затёрт расписанием");
        assertEquals(1, restored.getAttemptsForLesson(5), "счётчик попыток потерялся");
        assertSameJson(scheduleJson("19:00", "MONDAY"), repo.findScheduleSettings(peerId));
    }

    /** Расписания разных пользователей независимы. */
    @Test
    void testSaveScheduleSettings_MultipleUsers_Independent() {
        PgUserProgressRepository repo = new PgUserProgressRepository();
        long peerA = newPeerId();
        long peerB = newPeerId();
        String jsonA = scheduleJson("09:00", "MONDAY");
        String jsonB = scheduleJson("20:00", "FRIDAY");

        repo.saveScheduleSettings(peerA, jsonA);
        repo.saveScheduleSettings(peerB, jsonB);

        assertSameJson(jsonA, repo.findScheduleSettings(peerA));
        assertSameJson(jsonB, repo.findScheduleSettings(peerB));
    }

    /** Пустая строка — не валидный JSON: JSONB-колонка обязана её отвергнуть.
     *  Это контракт схемы, а не дефект: команда /schedule сохраняет только
     *  JSON, собранный Jackson'ом, пустая строка до базы не доходит. */
    @Test
    void testSaveScheduleSettings_EmptyJson() {
        PgUserProgressRepository repo = new PgUserProgressRepository();
        long peerId = newPeerId();
        assertThrows(IllegalStateException.class,
                () -> repo.saveScheduleSettings(peerId, ""),
                "JSONB обязан отвергнуть пустую строку — это не валидный JSON");
    }

    /** Большой JSON (сообщение ~100 КБ) сохраняется без потерь.
     *  Кастомное сообщение идёт через scheduleJsonWithMessage: во время
     *  варгс-вызова длинная строка не должна попадать на позицию дней. */
    @Test
    void testSaveScheduleSettings_LargeJson() {
        PgUserProgressRepository repo = new PgUserProgressRepository();
        long peerId = newPeerId();
        String json = scheduleJsonWithMessage("12:00", "x".repeat(100_000), "MONDAY");
        repo.saveScheduleSettings(peerId, json);
        assertSameJson(json, repo.findScheduleSettings(peerId));
    }
}
