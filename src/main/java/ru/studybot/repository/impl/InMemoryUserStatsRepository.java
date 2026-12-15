package ru.studybot.repository.impl;

import ru.studybot.model.AnswerEvent;
import ru.studybot.repository.UserStatsRepository;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * In-memory реализация {@link UserStatsRepository}.
 * <p>
 * Хранит все события ответов в оперативной памяти. Данные теряются при перезапуске бота.
 * Используется при {@code db.enabled=false} (требование п. 2 ТЗ проекта).
 * </p>
 * <p>
 * <b>Потокобезопасность:</b> используется {@link CopyOnWriteArrayList}, так как
 * запросы приходят из нескольких потоков пула обработки сообщений VK.
 * Это гарантирует, что чтение и запись не конфликтуют.
 * </p>
 * <p>
 * <b>Производительность:</b> для учебных целей достаточно. В продакшене при большом
 * количестве ответов лучше использовать базу данных (Pg-реализация).
 * </p>
 */
public class InMemoryUserStatsRepository implements UserStatsRepository {

    // CopyOnWriteArrayList обеспечивает потокобезопасность без явных блокировок.
    // Чтение происходит быстро (без синхронизации), запись — медленнее (копирование массива),
    // но для учебного проекта это приемлемо.
    private final List<AnswerEvent> allEvents = new CopyOnWriteArrayList<>();

    @Override
    public void recordAnswer(AnswerEvent event) {
        // Простое добавление в конец списка. CopyOnWriteArrayList гарантирует потокобезопасность.
        allEvents.add(Objects.requireNonNull(event, "AnswerEvent cannot be null"));
    }

    @Override
    public Map<Integer, int[]> lessonAccuracy(long peerId, String bookId) {
        Map<Integer, int[]> result = new HashMap<>();

        for (AnswerEvent event : allEvents) {
            if (event.getPeerId() == peerId && event.getBookId().equals(bookId)) {
                int lesson = event.getLessonNumber();
                int[] counts = result.computeIfAbsent(lesson, k -> new int[2]);
                counts[1]++; // всего ответов
                if (event.isCorrect()) {
                    counts[0]++; // верных ответов
                }
            }
        }

        return result;
    }

    @Override
    public Map<Integer, int[]> questionAccuracy(long peerId, String bookId, int lessonNumber) {
        Map<Integer, int[]> result = new HashMap<>();

        for (AnswerEvent event : allEvents) {
            if (event.getPeerId() == peerId
                    && event.getBookId().equals(bookId)
                    && event.getLessonNumber() == lessonNumber) {
                int question = event.getQuestionIndex();
                int[] counts = result.computeIfAbsent(question, k -> new int[2]);
                counts[1]++; // всего
                if (event.isCorrect()) {
                    counts[0]++; // верных
                }
            }
        }

        return result;
    }

    @Override
    public Instant lastAnswerAt(long peerId, String bookId) {
        Instant latest = null;

        for (AnswerEvent event : allEvents) {
            if (event.getPeerId() == peerId && event.getBookId().equals(bookId)) {
                if (latest == null || event.getAnsweredAt().isAfter(latest)) {
                    latest = event.getAnsweredAt();
                }
            }
        }

        return latest; // null, если ответов нет
    }

    @Override
    public List<AnswerEvent> findAnswers(long peerId, String bookId) {
        List<AnswerEvent> result = new ArrayList<>();

        for (AnswerEvent event : allEvents) {
            if (event.getPeerId() == peerId && event.getBookId().equals(bookId)) {
                result.add(event);
            }
        }

        return result;
    }
}