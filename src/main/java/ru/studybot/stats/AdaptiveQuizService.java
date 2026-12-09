package ru.studybot.stats;

import ru.studybot.model.Question;
import ru.studybot.model.QuestionType;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalDouble;

/**
 * Адаптация сложности теста (Задача 6, п. 8 ТЗ): слабый урок — больше базовых вопросов.
 * <p>
 * Пул вопросов урока (Lesson.questions) общий для всех пользователей и не меняется.
 * Адаптация — это выборка из пула под конкретного пользователя по его статистике:
 * точность урока ниже порога — из теста убираются вопросы «на понимание»
 * (краткие ответы), остаются базовые (с вариантами).
 * </p>
 * <p>
 * Выборка детерминирована: /quiz и /submit вызывают сервис с одними и теми же
 * данными статистики, поэтому состав показанного теста совпадает с оцениваемым.
 * questionIndex в журнале — позиция в пуле (не в выборке), семантика
 * weakQuestions в /repeat сохраняется.
 * </p>
 */
public class AdaptiveQuizService {

    /** Порог слабости урока: точность ниже 60% — упрощённый состав теста. */
    public static final double WEAK_THRESHOLD = 0.60;

    private final StatsService stats;

    public AdaptiveQuizService(StatsService stats) {
        this.stats = stats;
    }

    /**
     * Индексы вопросов пула, входящие в тест пользователя (в порядке пула).
     * <ul>
     *     <li>Нет данных или точность ≥ порога — полный состав.</li>
     *     <li>Слабый урок — без SHORT_ANSWER (вопросы «на понимание»).</li>
     *     <li>Если пул состоит только из таких вопросов — полный состав:
     *     тест не может быть пустым.</li>
     * </ul>
     */
    public List<Integer> selectQuestionIndices(long peerId, String bookId,
                                               int lessonNumber, List<Question> pool) {
        List<Integer> all = new ArrayList<>();
        if (pool == null || pool.isEmpty()) {
            return all;
        }
        for (int i = 0; i < pool.size(); i++) {
            all.add(i);
        }

        OptionalDouble accuracy = stats.lessonAccuracy(peerId, bookId, lessonNumber);
        if (accuracy.isEmpty() || accuracy.getAsDouble() >= WEAK_THRESHOLD) {
            return all;
        }

        List<Integer> simplified = new ArrayList<>();
        for (int i : all) {
            if (pool.get(i).getType() != QuestionType.SHORT_ANSWER) {
                simplified.add(i);
            }
        }
        return simplified.isEmpty() ? all : simplified;
    }

    /** Удобная обёртка: готовый список вопросов вместо индексов. */
    public List<Question> selectQuestions(long peerId, String bookId,
                                          int lessonNumber, List<Question> pool) {
        List<Question> selected = new ArrayList<>();
        for (int i : selectQuestionIndices(peerId, bookId, lessonNumber, pool)) {
            selected.add(pool.get(i));
        }
        return selected;
    }
}
