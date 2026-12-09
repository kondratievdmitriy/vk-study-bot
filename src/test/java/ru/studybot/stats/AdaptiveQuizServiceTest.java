package ru.studybot.stats;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ru.studybot.model.AnswerEvent;
import ru.studybot.model.Lesson;
import ru.studybot.model.Question;
import ru.studybot.model.QuestionType;
import ru.studybot.quiz.QuestionGenerator;
import ru.studybot.repository.UserStatsRepository;
import ru.studybot.repository.impl.InMemoryUserStatsRepository;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

/**
 * Модульные тесты адаптации сложности теста (Задача 6, п. 8 ТЗ).
 * Время — Clock.fixed; vk_id из диапазона разработчика 1 (п. 9.3 ТЗ).
 */
class AdaptiveQuizServiceTest {

    private static final long PEER = 900_000_004L;
    private static final String BOOK = "quiz-adaptive-book";
    private static final Instant BASE = Instant.parse("2026-12-08T10:00:00Z");

    private UserStatsRepository statsRepo;
    private AdaptiveQuizService service;
    private List<Question> pool;

    @BeforeEach
    void setUp() {
        statsRepo = new InMemoryUserStatsRepository();
        StatsService statsService =
                new StatsService(statsRepo, Clock.fixed(BASE, ZoneId.of("UTC")));
        service = new AdaptiveQuizService(statsService);

        QuestionGenerator generator = new QuestionGenerator();
        Lesson lesson = new Lesson(BOOK, 1, "Определения",
                "Инкапсуляция — это сокрытие деталей реализации за интерфейсом. "
              + "Полиморфизм — это способность объектов разных классов отвечать на один и тот же вызов по-разному. "
              + "Наследование — это механизм создания нового класса на основе существующего. "
              + "Абстракция — это выделение существенных характеристик объекта.");
        pool = generator.generate(lesson, List.of(lesson));
        assumeFalse(pool == null || pool.isEmpty(),
                "Генератор должен собрать вопросы из определений вида «X — это Y»");
    }

    private List<Integer> allIndices() {
        List<Integer> all = new ArrayList<>();
        for (int i = 0; i < pool.size(); i++) all.add(i);
        return all;
    }

    /** Статистики нет — адаптация не активна, полный состав. */
    @Test
    void noStats_returnsFullPool() {
        assertEquals(allIndices(), service.selectQuestionIndices(PEER, BOOK, 1, pool));
    }

    /** Точность в норме (100%) — полный состав, включая вопросы «на понимание». */
    @Test
    void strongAccuracy_returnsFullPool() {
        statsRepo.recordAnswer(new AnswerEvent(PEER, BOOK, 1, 0, true, BASE));
        statsRepo.recordAnswer(new AnswerEvent(PEER, BOOK, 1, 1, true, BASE));
        assertEquals(allIndices(), service.selectQuestionIndices(PEER, BOOK, 1, pool));
    }

    /** Ровно 60% — порог достигнут, полный состав (сравнение >=). */
    @Test
    void boundarySixtyPercent_returnsFullPool() {
        statsRepo.recordAnswer(new AnswerEvent(PEER, BOOK, 1, 0, true, BASE));
        statsRepo.recordAnswer(new AnswerEvent(PEER, BOOK, 1, 1, true, BASE));
        statsRepo.recordAnswer(new AnswerEvent(PEER, BOOK, 1, 2, true, BASE));
        statsRepo.recordAnswer(new AnswerEvent(PEER, BOOK, 1, 3, false, BASE));
        statsRepo.recordAnswer(new AnswerEvent(PEER, BOOK, 1, 4, false, BASE));
        assertEquals(allIndices(), service.selectQuestionIndices(PEER, BOOK, 1, pool));
    }

    /**
     * Слабый урок — из теста убраны вопросы «на понимание» (SHORT_ANSWER).
     * Если генератор по этому тексту не дал кратких ответов, состав совпадёт
     * с полным — инварианты (нет SHORT_ANSWER, порядок пула сохранён) всё равно выполняются.
     */
    @Test
    void weakAccuracy_dropsComprehensionQuestions() {
        statsRepo.recordAnswer(new AnswerEvent(PEER, BOOK, 1, 0, false, BASE));
        statsRepo.recordAnswer(new AnswerEvent(PEER, BOOK, 1, 1, false, BASE));

        List<Integer> selected = service.selectQuestionIndices(PEER, BOOK, 1, pool);

        List<Integer> expectedWithoutShort = new ArrayList<>();
        for (int i = 0; i < pool.size(); i++) {
            if (pool.get(i).getType() != QuestionType.SHORT_ANSWER) expectedWithoutShort.add(i);
        }
        assertEquals(expectedWithoutShort, selected);
        // порядок пула сохранён (индексы строго возрастают)
        for (int i = 1; i < selected.size(); i++) {
            assertTrue(selected.get(i) > selected.get(i - 1));
        }
    }

    /** Обёртка selectQuestions согласована с selectQuestionIndices. */
    @Test
    void selectQuestions_matchesIndices() {
        statsRepo.recordAnswer(new AnswerEvent(PEER, BOOK, 1, 0, false, BASE));
        List<Integer> idx = service.selectQuestionIndices(PEER, BOOK, 1, pool);
        List<Question> selected = service.selectQuestions(PEER, BOOK, 1, pool);
        assertEquals(idx.size(), selected.size());
        for (int i = 0; i < idx.size(); i++) {
            assertSame(pool.get(idx.get(i)), selected.get(i));
        }
    }

    /** Пустой пул — пустая выборка, без ошибок. */
    @Test
    void emptyPool_returnsEmptySelection() {
        assertTrue(service.selectQuestionIndices(PEER, BOOK, 1, new ArrayList<>()).isEmpty());
    }
}
