package ru.studybot.command;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ru.studybot.model.AnswerEvent;
import ru.studybot.model.Book;
import ru.studybot.model.Lesson;
import ru.studybot.model.Question;
import ru.studybot.model.QuestionType;
import ru.studybot.quiz.QuestionCodec;
import ru.studybot.repository.BookRepository;
import ru.studybot.repository.LessonRepository;
import ru.studybot.repository.UserProgressRepository;
import ru.studybot.repository.UserStatsRepository;
import ru.studybot.repository.impl.InMemoryBookRepository;
import ru.studybot.repository.impl.InMemoryLessonRepository;
import ru.studybot.repository.impl.InMemoryUserProgressRepository;
import ru.studybot.repository.impl.InMemoryUserStatsRepository;
import ru.studybot.stats.AdaptiveQuizService;
import ru.studybot.stats.StatsService;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

/**
 * Сквозной тест согласованности /quiz и /submit при адаптации (Задача 6, п. 8 ТЗ):
 * состав, показанный в /quiz, совпадает с составом, который оценит /submit.
 */
class AdaptiveQuizFlowTest {

    private static final long PEER = 900_000_005L;
    private static final Instant BASE = Instant.parse("2026-12-08T10:00:00Z");

    private UserStatsRepository statsRepo;
    private LessonRepository lessonRepo;
    private BookRepository bookRepo;
    private AdaptiveQuizService adaptiveQuiz;
    private QuizCommand quizCommand;
    private SubmitCommand submitCommand;
    private String bookId;

    @BeforeEach
    void setUp() {
        statsRepo = new InMemoryUserStatsRepository();
        lessonRepo = new InMemoryLessonRepository();
        bookRepo = new InMemoryBookRepository();
        UserProgressRepository progressRepo = new InMemoryUserProgressRepository();

        Clock clock = Clock.fixed(BASE, ZoneId.of("UTC"));
        StatsService statsService = new StatsService(statsRepo, clock);
        adaptiveQuiz = new AdaptiveQuizService(statsService);

        quizCommand = new QuizCommand(bookRepo, lessonRepo, adaptiveQuiz);
        submitCommand = new SubmitCommand(bookRepo, lessonRepo, progressRepo, statsRepo, clock, adaptiveQuiz);

        Book book = new Book("Тестовая книга");
        bookRepo.save(book);
        bookId = book.getId();

        lessonRepo.save(new Lesson(bookId, 1, "Определения",
                "Инкапсуляция — это сокрытие деталей реализации за интерфейсом. "
              + "Наследование — это механизм создания нового класса на основе существующего. "
              + "Абстракция — это выделение существенных характеристик объекта."));
    }

    /** Пул после /quiz: тест генерируется и сохраняется в урок. */
    private List<Question> poolAfterQuiz() {
        return QuestionCodec.fromJson(
                lessonRepo.findByBookId(bookId).get(0).getQuestions());
    }

    /** Ответ-заглушка по типу вопроса. */
    private String stubAnswer(Question q) {
        return q.getType() == QuestionType.SHORT_ANSWER ? "определение" : "1";
    }

    /** Слабый урок: /quiz показывает упрощённый состав, /submit принимает ровно его. */
    @Test
    void weakLesson_quizAndSubmitConsistent() {
        statsRepo.recordAnswer(new AnswerEvent(PEER, bookId, 1, 0, false, BASE));
        statsRepo.recordAnswer(new AnswerEvent(PEER, bookId, 1, 1, false, BASE));

        String quizOut = quizCommand.execute(new MessageContext(PEER, "Тестовая книга 1", List.of()));
        assumeFalse(quizOut.contains("не удалось составить вопросы"), "Генератор должен дать вопросы");

        List<Question> pool = poolAfterQuiz();
        List<Integer> idx = adaptiveQuiz.selectQuestionIndices(PEER, bookId, 1, pool);

        List<String> answers = new ArrayList<>();
        for (int i : idx) answers.add(stubAnswer(pool.get(i)));

        String submitOut = submitCommand.execute(
                new MessageContext(PEER, "Тестовая книга 1 | " + String.join("; ", answers), List.of()));

        assertFalse(submitOut.contains("Ответов:"), submitOut);
        assertTrue(submitOut.contains("Результаты теста"), submitOut);
    }

    /** Без статистики — полный состав: /submit принимает pool.size() ответов. */
    @Test
    void noStats_fullSetAccepted() {
        String quizOut = quizCommand.execute(new MessageContext(PEER, "Тестовая книга 1", List.of()));
        assumeFalse(quizOut.contains("не удалось составить вопросы"));

        List<Question> pool = poolAfterQuiz();
        List<String> answers = new ArrayList<>();
        for (Question q : pool) answers.add(stubAnswer(q));

        String submitOut = submitCommand.execute(
                new MessageContext(PEER, "Тестовая книга 1 | " + String.join("; ", answers), List.of()));

        assertFalse(submitOut.contains("Ответов:"), submitOut);
    }

    /** Легаси-конструктор: адаптация отключена даже при слабой статистике. */
    @Test
    void legacyConstructor_ignoresAdaptation() {
        statsRepo.recordAnswer(new AnswerEvent(PEER, bookId, 1, 0, false, BASE));
        statsRepo.recordAnswer(new AnswerEvent(PEER, bookId, 1, 1, false, BASE));

        SubmitCommand legacy = new SubmitCommand(bookRepo, lessonRepo,
                new InMemoryUserProgressRepository());

        String quizOut = quizCommand.execute(new MessageContext(PEER, "Тестовая книга 1", List.of()));
        assumeFalse(quizOut.contains("не удалось составить вопросы"));

        List<Question> pool = poolAfterQuiz();
        List<String> answers = new ArrayList<>();
        for (Question q : pool) answers.add(stubAnswer(q));

        String submitOut = legacy.execute(
                new MessageContext(PEER, "Тестовая книга 1 | " + String.join("; ", answers), List.of()));

        assertFalse(submitOut.contains("Ответов:"), submitOut);
    }
}
