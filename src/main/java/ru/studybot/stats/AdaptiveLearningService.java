package ru.studybot.stats;

import ru.studybot.repository.UserStatsRepository;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * Адаптивная логика поверх статистики (Задача 6, часть разработчика 1).
 * <p>
 * Отвечает на два вопроса:
 * <ul>
 *     <li>Куда двигаться дальше: если урок слабый ({@link StatsService#weakLessons}),
 *     он повторяется до порога, а не пропускается (п. 8 ТЗ).</li>
 *     <li>Пора ли предложить повторение: если пользователь не отвечал
 *     дольше {@link #REPEAT_AFTER} — подсказка «давно не повторял».</li>
 * </ul>
 * </p>
 * <p>
 * Время — только через инъецированный {@link Clock} (тот же принцип, что
 * в ReminderScheduler): в продуктиве системные часы, в тестах Clock.fixed.
 * {@code lastAnswerAt} читается напрямую из {@link UserStatsRepository},
 * так как StatsService по ТЗ не правится разработчиком 1.
 * </p>
 */
public class AdaptiveLearningService {

    /** Порог «давно не повторял»: 7 дней с последнего ответа по книге. */
    public static final Duration REPEAT_AFTER = Duration.ofDays(7);

    private final StatsService stats;
    private final UserStatsRepository statsRepo;
    private final Clock clock;

    public AdaptiveLearningService(StatsService stats, UserStatsRepository statsRepo, Clock clock) {
        this.stats = Objects.requireNonNull(stats, "stats cannot be null");
        this.statsRepo = Objects.requireNonNull(statsRepo, "statsRepo cannot be null");
        this.clock = Objects.requireNonNull(clock, "clock cannot be null");
    }

    /**
     * Слабый ли урок по накопленной статистике (weakLessons).
     * Один вызов — один проход по журналу; для учебного проекта достаточно.
     */
    public boolean isWeakLesson(long peerId, String bookId, int lessonNumber) {
        return stats.weakLessons(peerId, bookId).contains(lessonNumber);
    }

    /**
     * Номер следующего урока: слабый текущий — повторяется до порога
     * (номер не меняется), иначе обычный переход вперёд.
     */
    public int nextLessonNumber(long peerId, String bookId, int currentLessonNumber) {
        if (isWeakLesson(peerId, bookId, currentLessonNumber)) {
            return currentLessonNumber;
        }
        return currentLessonNumber + 1;
    }

    /**
     * Подсказка «давно не повторял»: true, если с последнего ответа по книге
     * прошло больше {@link #REPEAT_AFTER}. Ответов нет — false (не навязываем
     * повторение тому, кто ещё ничего не изучал).
     */
    public boolean shouldSuggestRepeat(long peerId, String bookId) {
        Instant last = statsRepo.lastAnswerAt(peerId, bookId);
        if (last == null) {
            return false;
        }
        return Duration.between(last, clock.instant()).compareTo(REPEAT_AFTER) > 0;
    }
}
