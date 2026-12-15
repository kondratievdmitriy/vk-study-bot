package ru.studybot.model;

import java.time.Instant;
import java.util.Objects;

/**
 * Одно событие ответа пользователя на вопрос.
 * <p>
 * Фиксирует факт ответа: какой пользователь (peerId), на какой вопрос (questionIndex)
 * какого урока (lessonNumber) какой книги (bookId), был ли ответ правильным (correct),
 * и в какой момент времени это произошло (answeredAt).
 * </p>
 * <p>
 * <b>Иммутабельный класс:</b> все поля final, нет сеттеров. Создаётся один раз
 * и передаётся в репозиторий для сохранения.
 * </p>
 * <p>
 * <b>Важно для тестов:</b> поле answeredAt получается из java.time.Clock,
 * а не из реальных часов. Это позволяет тестам использовать Clock.fixed(...)
 * для проверки логики без ожидания реального времени.
 * </p>
 * <p>
 * <b>Известное ограничение (задокументировано в ТЗ п. 12):</b>
 * статистика привязана к (book_id, lesson_number, question_index).
 * Если книга перезагружается через /upload с тем же book_id, но с другим
 * количеством вопросов в уроке, старые ответы могут не совпасть с новыми
 * вопросами по индексам. Обработка этого случая — на этапе интеграции
 * (разработчик 1).
 * </p>
 */
public class AnswerEvent {

    private final long peerId;          // vk_id пользователя
    private final String bookId;        // идентификатор книги
    private final int lessonNumber;     // номер урока (блока)
    private final int questionIndex;    // индекс вопроса в уроке, с 0
    private final boolean correct;      // верно ли ответил
    private final Instant answeredAt;   // момент ответа (из Clock)

    /**
     * Канонический конструктор.
     *
     * @param peerId        идентификатор пользователя VK
     * @param bookId        идентификатор книги
     * @param lessonNumber  номер урока (начинается с 1)
     * @param questionIndex индекс вопроса в уроке (начинается с 0)
     * @param correct       true, если ответ правильный
     * @param answeredAt    момент ответа (получен из Clock.instant())
     */
    public AnswerEvent(long peerId, String bookId, int lessonNumber, int questionIndex, boolean correct, Instant answeredAt) {
        this.peerId = peerId;
        this.bookId = Objects.requireNonNull(bookId, "bookId cannot be null");
        this.lessonNumber = lessonNumber;
        this.questionIndex = questionIndex;
        this.correct = correct;
        this.answeredAt = Objects.requireNonNull(answeredAt, "answeredAt cannot be null");
    }

    // === Геттеры ===

    public long getPeerId() {
        return peerId;
    }

    public String getBookId() {
        return bookId;
    }

    public int getLessonNumber() {
        return lessonNumber;
    }

    public int getQuestionIndex() {
        return questionIndex;
    }

    public boolean isCorrect() {
        return correct;
    }

    public Instant getAnsweredAt() {
        return answeredAt;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        AnswerEvent that = (AnswerEvent) o;
        return peerId == that.peerId &&
                lessonNumber == that.lessonNumber &&
                questionIndex == that.questionIndex &&
                correct == that.correct &&
                Objects.equals(bookId, that.bookId) &&
                Objects.equals(answeredAt, that.answeredAt);
    }

    @Override
    public int hashCode() {
        return Objects.hash(peerId, bookId, lessonNumber, questionIndex, correct, answeredAt);
    }

    @Override
    public String toString() {
        return "AnswerEvent{" +
                "peerId=" + peerId +
                ", bookId='" + bookId + '\'' +
                ", lesson=" + lessonNumber +
                ", question=" + questionIndex +
                ", correct=" + correct +
                ", answeredAt=" + answeredAt +
                '}';
    }
}