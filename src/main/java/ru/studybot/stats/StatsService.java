package ru.studybot.stats;

import ru.studybot.repository.UserStatsRepository;

import java.time.Clock;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Сервис расчёта статистики усвоения материала (Задача 6, п. 6 ТЗ).
 * <p>
 * Чистая бизнес-логика без базы данных и без VK — принимает репозиторий и {@link Clock}.
 * Отвечает на вопросы:
 * <ul>
 *     <li>Какая точность у конкретного урока?</li>
 *     <li>Какие уроки являются "слабыми местами" пользователя?</li>
 *     <li>Какие вопросы внутри урока стоит повторить?</li>
 * </ul>
 * </p>
 * <p>
 * <b>Правила определения "слабого места" (контракт, зафиксированный в ТЗ):</b>
 * <ul>
 *     <li>Урок/вопрос считается слабым, если выполнено <b>оба</b> условия:
 *         количество попыток &gt;= {@link #MIN_ATTEMPTS} И точность &lt; {@link #WEAK_THRESHOLD}.</li>
 *     <li>Одна неудачная попытка — это случайность, а не слабое место.
 *         Этот аргумент важен на защите проекта.</li>
 *     <li>Слабые места сортируются от худшего к лучшему (по возрастанию точности).</li>
 * </ul>
 * </p>
 * <p>
 * <b>Инъекция Clock:</b> согласно обязательному требованию преподавателя,
 * всё, что зависит от времени, использует {@link Clock} через конструктор.
 * В текущей версии Clock сохраняется для будущего использования
 * (например, для метода "давно не повторял"), но в тестах можно задавать
 * фиксированное время через {@code Clock.fixed(...)}.
 * </p>
 * <p>
 * <b>Известное ограничение (п. 12 ТЗ):</b> статистика привязана к
 * (book_id, lesson_number, question_index). Если книга перезагружается через /upload
 * с тем же book_id, но с другим количеством вопросов в уроке, старые ответы могут
 * не совпасть с новыми вопросами по индексам. Обработка этого случая — на этапе
 * интеграции (разработчик 1).
 * </p>
 */
public class StatsService {

    /**
     * Порог точности: урок считается слабым, если точность строго ниже этого значения.
     * Значение 0.6 означает 60% — стандартный порог "удовлетворительно".
     */
    public static final double WEAK_THRESHOLD = 0.6;

    /**
     * Минимальное количество попыток: урок считается слабым только если
     * пользователь ответил хотя бы столько раз. Одна неудачная попытка — случайность.
     */
    public static final int MIN_ATTEMPTS = 2;

    private final UserStatsRepository repository;
    private final Clock clock;

    /**
     * Конструктор с инъекцией зависимостей.
     *
     * @param repository репозиторий событий ответов
     * @param clock      часы для работы с временем (в продуктиве — Clock.systemDefaultZone(),
     *                   в тестах — Clock.fixed(...))
     */
    public StatsService(UserStatsRepository repository, Clock clock) {
        this.repository = Objects.requireNonNull(repository, "repository cannot be null");
        this.clock = Objects.requireNonNull(clock, "clock cannot be null");
    }

    /**
     * Точность конкретного урока: доля верных ответов в диапазоне [0..1].
     * <p>
     * Если ответов нет — возвращается {@link OptionalDouble#empty()}.
     * </p>
     *
     * @param peerId       идентификатор пользователя
     * @param bookId       идентификатор книги
     * @param lessonNumber номер урока
     * @return точность урока или empty, если ответов нет
     */
    public OptionalDouble lessonAccuracy(long peerId, String bookId, int lessonNumber) {
        Map<Integer, int[]> lessonMap = repository.lessonAccuracy(peerId, bookId);
        int[] counts = lessonMap.get(lessonNumber);

        if (counts == null || counts[1] == 0) {
            return OptionalDouble.empty();
        }

        double accuracy = (double) counts[0] / counts[1];
        return OptionalDouble.of(accuracy);
    }

    /**
     * Слабые уроки книги: точность &lt; {@link #WEAK_THRESHOLD} при попытках &gt;= {@link #MIN_ATTEMPTS}.
     * <p>
     * Результат отсортирован от худшего к лучшему (по возрастанию точности).
     * Это позволяет пользователю видеть, какие уроки стоит повторить в первую очередь.
     * </p>
     *
     * @param peerId идентификатор пользователя
     * @param bookId идентификатор книги
     * @return список номеров слабых уроков, отсортированный от худшего к лучшему
     */
    public List<Integer> weakLessons(long peerId, String bookId) {
        Map<Integer, int[]> lessonMap = repository.lessonAccuracy(peerId, bookId);

        return lessonMap.entrySet().stream()
                .filter(entry -> {
                    int[] counts = entry.getValue();
                    int total = counts[1];
                    int correct = counts[0];
                    // Урок слабый, если попыток >= MIN_ATTEMPTS И точность < WEAK_THRESHOLD
                    return total >= MIN_ATTEMPTS && (double) correct / total < WEAK_THRESHOLD;
                })
                .sorted((e1, e2) -> {
                    // Сортировка от худшего к лучшему (по возрастанию точности)
                    double acc1 = (double) e1.getValue()[0] / e1.getValue()[1];
                    double acc2 = (double) e2.getValue()[0] / e2.getValue()[1];
                    return Double.compare(acc1, acc2);
                })
                .map(Map.Entry::getKey)
                .collect(Collectors.toList());
    }

    /**
     * Слабые вопросы внутри урока: по той же паре правил, что и для уроков.
     * <p>
     * Результат отсортирован от худшего к лучшему.
     * </p>
     *
     * @param peerId       идентификатор пользователя
     * @param bookId       идентификатор книги
     * @param lessonNumber номер урока
     * @return список индексов слабых вопросов, отсортированный от худшего к лучшему
     */
    public List<Integer> weakQuestions(long peerId, String bookId, int lessonNumber) {
        Map<Integer, int[]> questionMap = repository.questionAccuracy(peerId, bookId, lessonNumber);

        return questionMap.entrySet().stream()
                .filter(entry -> {
                    int[] counts = entry.getValue();
                    int total = counts[1];
                    int correct = counts[0];
                    return total >= MIN_ATTEMPTS && (double) correct / total < WEAK_THRESHOLD;
                })
                .sorted((e1, e2) -> {
                    double acc1 = (double) e1.getValue()[0] / e1.getValue()[1];
                    double acc2 = (double) e2.getValue()[0] / e2.getValue()[1];
                    return Double.compare(acc1, acc2);
                })
                .map(Map.Entry::getKey)
                .collect(Collectors.toList());
    }

    /**
     * Возвращает инъецированный Clock (для тестов и отладки).
     */
    public Clock getClock() {
        return clock;
    }
}