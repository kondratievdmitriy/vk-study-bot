package ru.studybot.repository.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import ru.studybot.db.Database;
import ru.studybot.model.LessonScore;
import ru.studybot.model.UserProgress;
import ru.studybot.repository.UserProgressRepository;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * PostgreSQL-реализация хранилища прогресса пользователей (задача 4 + задача 5).
 * <p>
 * Структура columns по схеме БД: vk_id — идентификатор пользователя,
 * current_book_id/current_lesson — текущая позиция, progress — JSONB,
 * в котором хранятся статус изучения, статус последнего теста
 * и счётчик попыток по урокам.
 * Поле schedule_settings (JSONB) добавлено для задачи 5.
 * </p>
 */
public class PgUserProgressRepository implements UserProgressRepository {

    // ==================== ЗАДАЧА 4: Прогресс обучения ====================

    private static final String FIND_BY_PEER_SQL = """
            SELECT vk_id, current_book_id, current_lesson, progress
            FROM users WHERE vk_id = ?
            """;

    private static final String SAVE_SQL = """
            INSERT INTO users (vk_id, current_book_id, current_lesson, progress)
            VALUES (?, ?, ?, ?::jsonb)
            ON CONFLICT (vk_id) DO UPDATE
                SET current_book_id = EXCLUDED.current_book_id,
                    current_lesson = EXCLUDED.current_lesson,
                    progress = EXCLUDED.progress
            """;

    private static final String FIND_ALL_SQL = """
            SELECT vk_id, current_book_id, current_lesson, progress
            FROM users ORDER BY vk_id
            """;

    // ==================== ЗАДАЧА 5: Расписание напоминаний ====================

    // ==================== ЗАДАЧА 5: Расписание напоминаний ====================

    /**
     * Upsert для настроек расписания.
     * Если пользователя нет — создаст строку. Если есть — обновит ТОЛЬКО schedule_settings.
     * ФИКС интеграции: параметр явно приводится к jsonb (?::jsonb) — PostgreSQL
     * не делает неявного приведения varchar → jsonb, без приведения INSERT падает
     * с «column "schedule_settings" is of type jsonb but expression is of type character varying».
     * Тот же приём уже используется в SAVE_SQL для колонки progress.
     */
    private static final String SAVE_SCHEDULE_SQL = """
            INSERT INTO users (vk_id, schedule_settings)
            VALUES (?, ?::jsonb)
            ON CONFLICT (vk_id) DO UPDATE
            SET schedule_settings = EXCLUDED.schedule_settings
            """;


    private static final String FIND_SCHEDULE_SQL = """
            SELECT schedule_settings FROM users WHERE vk_id = ?
            """;

    private final ObjectMapper mapper = new ObjectMapper();

    // ==================== МЕТОДЫ ЗАДАЧИ 4 ====================

    @Override
    public UserProgress findByPeerId(long peerId) {
        try (Connection c = Database.getConnection();
             PreparedStatement ps = c.prepareStatement(FIND_BY_PEER_SQL)) {
            ps.setLong(1, peerId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? mapRow(rs) : null;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось найти прогресс пользователя", e);
        }
    }

    @Override
    public void save(UserProgress progress) {
        try (Connection c = Database.getConnection();
             PreparedStatement ps = c.prepareStatement(SAVE_SQL)) {
            ps.setLong(1, progress.getPeerId());
            ps.setString(2, progress.getBookId());
            ps.setInt(3, progress.getCurrentLessonNumber());
            ps.setString(4, serializeProgress(progress));
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось сохранить прогресс пользователя", e);
        }
    }

    @Override
    public List<UserProgress> findAll() {
        try (Connection c = Database.getConnection();
             PreparedStatement ps = c.prepareStatement(FIND_ALL_SQL);
             ResultSet rs = ps.executeQuery()) {
            List<UserProgress> result = new ArrayList<>();
            while (rs.next()) {
                result.add(mapRow(rs));
            }
            return result;
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось прочитать прогресс пользователей", e);
        }
    }

    // ==================== МЕТОДЫ ЗАДАЧИ 5 (НОВЫЕ) ====================

    @Override
    public void saveScheduleSettings(long peerId, String scheduleJson) {
        try (Connection c = Database.getConnection();
             PreparedStatement ps = c.prepareStatement(SAVE_SCHEDULE_SQL)) {
            ps.setLong(1, peerId);
            ps.setString(2, scheduleJson); // Сохраняем JSON как есть, без парсинга
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось сохранить настройки расписания для peerId=" + peerId, e);
        }
    }

    @Override
    public String findScheduleSettings(long peerId) {
        try (Connection c = Database.getConnection();
             PreparedStatement ps = c.prepareStatement(FIND_SCHEDULE_SQL)) {
            ps.setLong(1, peerId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return rs.getString("schedule_settings");
                }
                return null; // Пользователь есть, но настроек нет
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось найти настройки расписания для peerId=" + peerId, e);
        }
    }

    // ==================== ВСПОМОГАТЕЛЬНЫЕ МЕТОДЫ (Задача 4) ====================

    private String serializeProgress(UserProgress progress) {
        try {
            ObjectNode node = mapper.createObjectNode();
            node.put("status", progress.getStatus().name());
            if (progress.getLastLessonStatus() != null) {
                node.put("lastLessonStatus", progress.getLastLessonStatus().name());
            }
            ObjectNode attempts = node.putObject("attempts");
            for (Map.Entry<Integer, Integer> e : progress.getAttemptsPerLesson().entrySet()) {
                attempts.put(String.valueOf(e.getKey()), e.getValue());
            }
            return mapper.writeValueAsString(node);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("Не удалось сериализовать прогресс", e);
        }
    }

    private UserProgress mapRow(ResultSet rs) throws SQLException {
        UserProgress progress = new UserProgress(rs.getLong("vk_id"));
        progress.setBookId(rs.getString("current_book_id"));
        progress.setCurrentLessonNumber(rs.getInt("current_lesson"));

        String json = rs.getString("progress");
        if (json != null && !json.isBlank()) {
            try {
                JsonNode node = mapper.readTree(json);
                if (node.hasNonNull("status")) {
                    progress.setStatus(UserProgress.Status.valueOf(node.get("status").asText()));
                }
                if (node.hasNonNull("lastLessonStatus")) {
                    progress.setLastLessonStatus(
                            LessonScore.Status.valueOf(node.get("lastLessonStatus").asText()));
                }
                JsonNode attempts = node.get("attempts");
                if (attempts != null && attempts.isObject()) {
                    attempts.fields().forEachRemaining(e ->
                            progress.getAttemptsPerLesson()
                                    .put(Integer.parseInt(e.getKey()), e.getValue().asInt()));
                }
            } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
                throw new IllegalStateException("Повреждённый JSON прогресса пользователя", e);
            }
        }
        return progress;
    }
}