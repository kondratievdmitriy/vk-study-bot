package ru.studybot.command;

import ru.studybot.model.AnswerEvent;
import ru.studybot.model.Book;
import ru.studybot.model.Lesson;
import ru.studybot.model.LessonScore;
import ru.studybot.model.Question;
import ru.studybot.model.QuestionResult;
import ru.studybot.model.QuestionType;
import ru.studybot.model.UserProgress;
import ru.studybot.quiz.AnswerEvaluator;
import ru.studybot.quiz.QuestionCodec;
import ru.studybot.quiz.QuestionGenerator;
import ru.studybot.repository.BookRepository;
import ru.studybot.repository.LessonRepository;
import ru.studybot.repository.UserProgressRepository;
import ru.studybot.repository.UserStatsRepository;
import ru.studybot.repository.impl.InMemoryUserStatsRepository;
import ru.studybot.stats.AdaptiveQuizService;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Команда /submit — принимает ответы на тест и оценивает усвоение урока.
 * <p>
 * Формат: /submit <название книги> <номер урока> | <ответы через ;>
 * Количество ответов должно совпадать с числом вопросов. Ответы выравниваются
 * по номерам вопросов: первый элемент — на вопрос 1 и т. д.
 * </p>
 * <p>
 * После оценки результат записывается в прогресс пользователя
 * ({@code lastLessonStatus} в {@link UserProgress}) — его читает
 * {@link NextCommand}, чтобы решить: пускать дальше или возвращать к повторению.
 * </p>
 * <p>
 * ИНТЕГРАЦИЯ СО СТАТИСТИКОЙ (Задача 6): каждое событие ответа фиксируется
 * в журнале {@link UserStatsRepository}. Порядок вызовов по контракту
 * интерфейса (п. 5.1 ТЗ): события пишутся ДО обновления прогресса.
 * </p>
 * <p>
 * АДАПТАЦИЯ (Задача 6, п. 8 ТЗ): при активном AdaptiveQuizService оценивается
 * тот же состав теста, что показал /quiz (общий сервис, общая статистика).
 * questionIndex в журнале — позиция вопроса в пуле, а не в выборке —
 * семантика weakQuestions сохраняется.
 * </p>
 */
public class SubmitCommand implements Command {

    private final BookRepository bookRepo;
    private final LessonRepository lessonRepo;
    private final UserProgressRepository progressRepo;
    private final UserStatsRepository statsRepo;
    private final Clock clock;
    private final AnswerEvaluator evaluator;
    private final QuestionGenerator generator;
    /** null — адаптация отключена (совместимость прежних конструкторов и тестов). */
    private final AdaptiveQuizService adaptiveQuiz;

    /** Совместимый конструктор: статистика пишется в изолированный in-memory
     *  журнал — поведение команд прежнее, существующие тесты не меняются. */
    public SubmitCommand(BookRepository bookRepo, LessonRepository lessonRepo,
                         UserProgressRepository progressRepo) {
        this(bookRepo, lessonRepo, progressRepo,
                new InMemoryUserStatsRepository(), Clock.systemDefaultZone(),
                new AnswerEvaluator(), new QuestionGenerator(), null);
    }

    public SubmitCommand(BookRepository bookRepo, LessonRepository lessonRepo,
                         UserProgressRepository progressRepo,
                         UserStatsRepository statsRepo, Clock clock) {
        this(bookRepo, lessonRepo, progressRepo, statsRepo, clock,
                new AnswerEvaluator(), new QuestionGenerator(), null);
    }

    public SubmitCommand(BookRepository bookRepo, LessonRepository lessonRepo,
                         UserProgressRepository progressRepo,
                         UserStatsRepository statsRepo, Clock clock,
                         AdaptiveQuizService adaptiveQuiz) {
        this(bookRepo, lessonRepo, progressRepo, statsRepo, clock,
                new AnswerEvaluator(), new QuestionGenerator(), adaptiveQuiz);
    }

    public SubmitCommand(BookRepository bookRepo, LessonRepository lessonRepo,
                         UserProgressRepository progressRepo,
                         UserStatsRepository statsRepo, Clock clock,
                         AnswerEvaluator evaluator, QuestionGenerator generator) {
        this(bookRepo, lessonRepo, progressRepo, statsRepo, clock,
                evaluator, generator, null);
    }

    public SubmitCommand(BookRepository bookRepo, LessonRepository lessonRepo,
                         UserProgressRepository progressRepo,
                         UserStatsRepository statsRepo, Clock clock,
                         AnswerEvaluator evaluator, QuestionGenerator generator,
                         AdaptiveQuizService adaptiveQuiz) {
        this.bookRepo = bookRepo;
        this.lessonRepo = lessonRepo;
        this.progressRepo = progressRepo;
        this.statsRepo = statsRepo;
        this.clock = clock;
        this.evaluator = evaluator;
        this.generator = generator;
        this.adaptiveQuiz = adaptiveQuiz;
    }

    @Override
    public String getName() {
        return "submit";
    }

    @Override
    public String getDescription() {
        return "Отправка ответов на тест по уроку";
    }

    @Override
    public String getDetailedHelp() {
        return "/submit <название книги> <номер урока> | <ответы через ;>\n"
                + "Число ответов должно совпадать с числом вопросов теста.\n"
                + "Для вопросов с вариантами пишите номер варианта, для кратких ответов — текст.";
    }

    @Override
    public String execute(MessageContext context) {
        String args = context.args() == null ? "" : context.args().strip();
        int separator = args.indexOf('|');
        if (separator == -1) {
            return "⚠️ Использование: /submit <название книги> <номер урока> | <ответы через ;>";
        }
        String[] titleAndNumber = QuizCommand.splitTitleAndNumber(args.substring(0, separator).strip());
        if (titleAndNumber == null) {
            return "⚠️ Использование: /submit <название книги> <номер урока> | <ответы через ;>";
        }
        Book book = bookRepo.findByTitle(titleAndNumber[0]);
        if (book == null) {
            return "❌ Книга \"" + titleAndNumber[0] + "\" не найдена.";
        }
        Lesson lesson = lessonRepo.findByBookId(book.getId()).stream()
                .filter(l -> l.getLessonNumber() == Integer.parseInt(titleAndNumber[1]))
                .findFirst().orElse(null);
        if (lesson == null) {
            return "❌ Урок №" + titleAndNumber[1] + " не найден в книге \"" + book.getTitle() + "\".";
        }

        List<Question> pool = QuestionCodec.fromJson(lesson.getQuestions());
        if (pool.isEmpty()) {
            pool = generator.generate(lesson, lessonRepo.findByBookId(book.getId()));
            if (pool.isEmpty()) {
                return "⚠️ По этому уроку не удалось составить вопросы. "
                        + "Генератор ищет определения вида «X — это Y» — возможно, в тексте их нет.";
            }
            lesson.setQuestions(QuestionCodec.toJson(pool));
            lessonRepo.save(lesson);
        }

        // АДАПТАЦИЯ СЛОЖНОСТИ (Задача 6, п. 8 ТЗ): состав теста для пользователя
        // выбирается из пула по его статистике — тем же сервисом, что и в /quiz.
        // poolIndices — позиции в пуле: они же пишутся в журнал как questionIndex.
        List<Question> testQuestions = new ArrayList<>();
        List<Integer> poolIndices = new ArrayList<>();
        if (adaptiveQuiz != null) {
            for (int idx : adaptiveQuiz.selectQuestionIndices(
                    context.peerId(), lesson.getBookId(), lesson.getLessonNumber(), pool)) {
                poolIndices.add(idx);
                testQuestions.add(pool.get(idx));
            }
        } else {
            for (int i = 0; i < pool.size(); i++) {
                poolIndices.add(i);
                testQuestions.add(pool.get(i));
            }
        }

        String[] answerParts = args.substring(separator + 1).split(";");
        List<String> answers = new ArrayList<>();
        for (String part : answerParts) {
            answers.add(part.strip());
        }
        if (answers.size() != testQuestions.size()) {
            String message = "⚠️ Ответов: " + answers.size() + ", а вопросов: " + testQuestions.size()
                    + ". Ответьте на все вопросы через \";\".";
            if (adaptiveQuiz != null) {
                message += "\nСостав теста зависит от вашей статистики — актуальный состав покажет /quiz.";
            }
            return message;
        }

        List<QuestionResult> results = new ArrayList<>();
        for (int i = 0; i < testQuestions.size(); i++) {
            results.add(evaluator.evaluate(testQuestions.get(i), answers.get(i)));
        }
        LessonScore score = evaluator.evaluateLesson(testQuestions, results);

        // ИНТЕГРАЦИЯ СО СТАТИСТИКОЙ (Задача 6): события пишутся ДО обновления
        // прогресса (порядок вызовов по п. 5.1 ТЗ). questionIndex — позиция
        // в пуле, момент времени — из инъецированного Clock.
        Instant now = clock.instant();
        for (int i = 0; i < results.size(); i++) {
            statsRepo.recordAnswer(new AnswerEvent(
                    context.peerId(), lesson.getBookId(),
                    lesson.getLessonNumber(), poolIndices.get(i),
                    results.get(i).isCorrect(), now));
        }

        // ИНТЕГРАЦИЯ С ПЛАНОМ: результат теста попадает в прогресс пользователя,
        // иначе /next не сможет определить, пустили пользователя дальше или нет.
        updateProgress(context.peerId(), lesson, score);

        return formatResult(lesson, testQuestions, results, score);
    }

    /**
     * Записывает результат теста в прогресс пользователя.
     * <p>
     * Прогресс привязывается к сданному уроку: если пользователь ещё не начинал
     * книгу (/learn не вызывался) — прогресс создаётся на этот урок; если изучает
     * другую книгу — прогресс переключается. Счётчик попыток инкрементируется
     * для урока, по которому сдан тест. При провале статус меняется на
     * REPEATING — /next вернёт пользователя к повторению.
     * </p>
     */
    private void updateProgress(long peerId, Lesson lesson, LessonScore score) {
        UserProgress progress = progressRepo.findByPeerId(peerId);
        if (progress == null) {
            progress = new UserProgress(peerId);
        }
        progress.setBookId(lesson.getBookId());
        progress.setCurrentLessonNumber(lesson.getLessonNumber());
        progress.setStatus(score.getStatus() == LessonScore.Status.FAILED
                ? UserProgress.Status.REPEATING
                : UserProgress.Status.STUDYING);
        progress.setLastLessonStatus(score.getStatus());
        progress.incrementAttempts();
        progressRepo.save(progress);
    }

    private String formatResult(Lesson lesson, List<Question> questions,
                                List<QuestionResult> results, LessonScore score) {
        StringBuilder sb = new StringBuilder();
        sb.append("Результаты теста по уроку ").append(lesson.getLessonNumber())
                .append(": «").append(lesson.getTopic()).append("»\n\n");
        for (int i = 0; i < questions.size(); i++) {
            QuestionResult r = results.get(i);
            sb.append(questions.get(i).getQuestionNumber()).append(". ");
            if (r.isCorrect()) {
                sb.append("✅ Верно (").append(r.getScore()).append(" б.)\n");
            } else {
                sb.append("❌ Неверно. Правильный ответ: ").append(r.getCorrectAnswer()).append("\n");
            }
        }
        sb.append("\nИтог: ").append(score.getTotalScore()).append(" из ").append(score.getMaxTotalScore())
                .append(" б. (").append(score.percent()).append("%)\n");
        // Пояснение весов: краткий ответ даёт 2 балла, остальные — по 1,
        // поэтому «из N» может не совпадать с числом вопросов.
        boolean hasShortAnswer = questions.stream()
                .anyMatch(q -> q.getType() == QuestionType.SHORT_ANSWER);
        if (hasShortAnswer) {
            sb.append("(Краткий ответ оценивается в 2 балла, вопросы с вариантами — в 1.)\n");
        }
        sb.append("\n");

        switch (score.getStatus()) {
            case PASSED -> sb.append("🎉 Урок засчитан! Переходите к следующему блоку: /next.");
            case CONDITIONALLY_PASSED -> sb.append("⚠️ Урок засчитан частично. Разбор ошибок выше; "
                    + "рекомендуем перечитать блок, затем /next.");
            case FAILED -> sb.append("📖 Урок не засчитан. Вернитесь к повторению материала: "
                    + "/learn выдаст этот блок снова.");
        }
        return sb.toString();
    }
}
