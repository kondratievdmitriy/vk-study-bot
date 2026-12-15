package ru.studybot.repository;

import ru.studybot.model.AnswerEvent;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Репозиторий событий ответов пользователя (Задача 6).
 * <p>
 * Хранит журнал ответов: каждый ответ на вопрос фиксируется как отдельное событие.
 * Используется для расчёта статистики (точность, слабые места) и адаптации обучения.
 * </p>
 * <p>
 * <b>Контракт API (согласован между разработчиками):</b>
 * <ul>
 *     <li>{@link #recordAnswer(AnswerEvent)} — запись события. Ответы пишутся ДО обновления
 *         прогресса пользователя (порядок вызовов определяет разработчик 1 при интеграции).</li>
 *     <li>{@link #lessonAccuracy(long, String)} — точность по каждому уроку книги.</li>
 *     <li>{@link #questionAccuracy(long, String, int)} — точность по каждому вопросу урока.</li>
 *     <li>{@link #lastAnswerAt(long, String)} — дата последнего ответа (для "давно не повторял").</li>
 *     <li>{@link #findAnswers(long, String)} — полный журнал (для тестов и отладки).</li>
 * </ul>
 * </p>
 * <p>
 * <b>Важно:</b> изменение подписей методов — только по согласованию между разработчиками
 * с фиксацией в ТЗ.
 * </p>
 */
public interface UserStatsRepository {

    /**
     * Записывает одно событие ответа в журнал.
     * <p>
     * Ответы пишутся ДО обновления прогресса пользователя — порядок вызовов
     * определяет разработчик 1 при интеграции.
     * </p>
     *
     * @param event событие ответа (иммутабельный объект)
     */
    void recordAnswer(AnswerEvent event);

    /**
     * Точность по каждому уроку книги: урок → [верных, всего] за всё время.
     * <p>
     * Уроки без ответов в карте отсутствуют.
     * </p>
     *
     * @param peerId идентификатор пользователя
     * @param bookId идентификатор книги
     * @return карта: номер урока → массив из двух элементов [верных, всего]
     */
    Map<Integer, int[]> lessonAccuracy(long peerId, String bookId);

    /**
     * Точность по каждому вопросу урока: вопрос → [верных, всего].
     *
     * @param peerId       идентификатор пользователя
     * @param bookId       идентификатор книги
     * @param lessonNumber номер урока
     * @return карта: индекс вопроса → массив [верных, всего]
     */
    Map<Integer, int[]> questionAccuracy(long peerId, String bookId, int lessonNumber);

    /**
     * Дата последнего ответа пользователя по книге.
     * <p>
     * Используется для подсказки "давно не повторял".
     * </p>
     *
     * @param peerId идентификатор пользователя
     * @param bookId идентификатор книги
     * @return момент последнего ответа или null, если ответов нет
     */
    Instant lastAnswerAt(long peerId, String bookId);

    /**
     * Полный журнал ответов пользователя по книге.
     * <p>
     * Предназначен для тестов и отладки.
     * </p>
     *
     * @param peerId идентификатор пользователя
     * @param bookId идентификатор книги
     * @return список событий ответа в порядке добавления
     */
    List<AnswerEvent> findAnswers(long peerId, String bookId);
}