package ru.studybot.repository.impl;

import ru.studybot.db.Database;
import ru.studybot.model.AnswerEvent;
import ru.studybot.repository.UserStatsRepository;

import java.sql.*;
import java.time.Instant;
import java.util.*;

/**
 * PostgreSQL-реализация {@link UserStatsRepository} (Задача 6).
 * <p>
 * Хранит журнал ответов в таблице {@code answer_log}. Журнал только дописывается
 * (INSERT без upsert), так как каждое событие ответа уникально.
 * </p>
 * <p>
 * <b>Работа с временем:</b> согласно требованию ТЗ, время пишется через
 * {@code setTimestamp(i, Timestamp.from(event.getAnsweredAt()))} и читается через
 * {@code rs.getTimestamp(...).toInstant()}. Колонка {@code answered_at} имеет тип
 * {@code TIMESTAMPTZ}, что сохраняет момент корректно независимо от часовой зоны.
 * </p>
 * <p>
 * <b>Производительность:</b> индекс {@code idx_answer_log_user(vk_id, book_id, lesson_number)}
 * ускоряет запросы точности по урокам и вопросам.
 * </p>
 * <p>
 * <b>Известное ограничение (п. 12 ТЗ):</b> статистика привязана к
 * (book_id, lesson_number, question_index). Если книга перезагружается через /upload
 * с тем же book_id, но с другим количеством вопросов в уроке, старые ответы могут
 * не совпасть с новыми вопросами по индексам.
 * </p>
 */
public class PgUserStatsRepository implements UserStatsRepository {

    private static final String INSERT_SQL = """
            INSERT INTO answer_log (vk_id, book_id, lesson_number, question_index, is_correct, answered_at)
            VALUES (?, ?, ?, ?, ?, ?)
            """;

    private static final String SELECT_LESSON_ACCURACY_SQL = """
            SELECT lesson_number, 
                   COUNT(*) FILTER (WHERE is_correct) AS correct_count,
                   COUNT(*) AS total_count
            FROM answer_log
            WHERE vk_id = ? AND book_id = ?
            GROUP BY lesson_number
            """;

    private static final String SELECT_QUESTION_ACCURACY_SQL = """
            SELECT question_index,
                   COUNT(*) FILTER (WHERE is_correct) AS correct_count,
                   COUNT(*) AS total_count
            FROM answer_log
            WHERE vk_id = ? AND book_id = ? AND lesson_number = ?
            GROUP BY question_index
            """;

    private static final String SELECT_LAST_ANSWER_AT_SQL = """
            SELECT MAX(answered_at) AS last_answered_at
            FROM answer_log
            WHERE vk_id = ? AND book_id = ?
            """;

    private static final String SELECT_ANSWERS_SQL = """
            SELECT vk_id, book_id, lesson_number, question_index, is_correct, answered_at
            FROM answer_log
            WHERE vk_id = ? AND book_id = ?
            ORDER BY answered_at
            """;

    @Override
    public void recordAnswer(AnswerEvent event) {
        try (Connection c = Database.getConnection();
             PreparedStatement ps = c.prepareStatement(INSERT_SQL)) {
            ps.setLong(1, event.getPeerId());
            ps.setString(2, event.getBookId());
            ps.setInt(3, event.getLessonNumber());
            ps.setInt(4, event.getQuestionIndex());
            ps.setBoolean(5, event.isCorrect());
            // TIMESTAMPTZ сохраняет момент корректно независимо от зоны
            ps.setTimestamp(6, Timestamp.from(event.getAnsweredAt()));
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось записать событие ответа", e);
        }
    }

    @Override
    public Map<Integer, int[]> lessonAccuracy(long peerId, String bookId) {
        Map<Integer, int[]> result = new HashMap<>();

        try (Connection c = Database.getConnection();
             PreparedStatement ps = c.prepareStatement(SELECT_LESSON_ACCURACY_SQL)) {
            ps.setLong(1, peerId);
            ps.setString(2, bookId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    int lessonNumber = rs.getInt("lesson_number");
                    int correctCount = rs.getInt("correct_count");
                    int totalCount = rs.getInt("total_count");
                    result.put(lessonNumber, new int[]{correctCount, totalCount});
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось получить точность по урокам", e);
        }

        return result;
    }

    @Override
    public Map<Integer, int[]> questionAccuracy(long peerId, String bookId, int lessonNumber) {
        Map<Integer, int[]> result = new HashMap<>();

        try (Connection c = Database.getConnection();
             PreparedStatement ps = c.prepareStatement(SELECT_QUESTION_ACCURACY_SQL)) {
            ps.setLong(1, peerId);
            ps.setString(2, bookId);
            ps.setInt(3, lessonNumber);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    int questionIndex = rs.getInt("question_index");
                    int correctCount = rs.getInt("correct_count");
                    int totalCount = rs.getInt("total_count");
                    result.put(questionIndex, new int[]{correctCount, totalCount});
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось получить точность по вопросам", e);
        }

        return result;
    }

    @Override
    public Instant lastAnswerAt(long peerId, String bookId) {
        try (Connection c = Database.getConnection();
             PreparedStatement ps = c.prepareStatement(SELECT_LAST_ANSWER_AT_SQL)) {
            ps.setLong(1, peerId);
            ps.setString(2, bookId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    Timestamp ts = rs.getTimestamp("last_answered_at");
                    return ts != null ? ts.toInstant() : null;
                }
                return null;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось получить дату последнего ответа", e);
        }
    }

    @Override
    public List<AnswerEvent> findAnswers(long peerId, String bookId) {
        List<AnswerEvent> result = new ArrayList<>();

        try (Connection c = Database.getConnection();
             PreparedStatement ps = c.prepareStatement(SELECT_ANSWERS_SQL)) {
            ps.setLong(1, peerId);
            ps.setString(2, bookId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long vkId = rs.getLong("vk_id");
                    String bookIdResult = rs.getString("book_id");
                    int lessonNumber = rs.getInt("lesson_number");
                    int questionIndex = rs.getInt("question_index");
                    boolean isCorrect = rs.getBoolean("is_correct");
                    Instant answeredAt = rs.getTimestamp("answered_at").toInstant();

                    result.add(new AnswerEvent(vkId, bookIdResult, lessonNumber, questionIndex, isCorrect, answeredAt));
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Не удалось получить журнал ответов", e);
        }

        return result;
    }
}