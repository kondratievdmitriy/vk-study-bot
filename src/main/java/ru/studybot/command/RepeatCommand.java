package ru.studybot.command;

import ru.studybot.model.Book;
import ru.studybot.model.Lesson;
import ru.studybot.model.UserProgress;
import ru.studybot.repository.BookRepository;
import ru.studybot.repository.LessonRepository;
import ru.studybot.repository.UserProgressRepository;
import ru.studybot.stats.AdaptiveLearningService;
import ru.studybot.stats.StatsService;

import java.util.List;


/**
 * Команда /repeat — повторение слабых мест по данным статистики (Задача 6, п. 8 ТЗ).
 * <p>
 * Показывает худший урок (первый в weakLessons), его блок и список слабых вопросов.
 * Если слабых мест нет, но пользователь давно не отвечал (lastAnswerAt + 7 дней) —
 * предлагает освежить материал. Данные отсутствуют — честно об этом говорит.
 * </p>
 */
public class RepeatCommand implements Command {

    private final StatsService stats;
    private final AdaptiveLearningService adaptive;
    private final BookRepository bookRepo;
    private final LessonRepository lessonRepo;
    private final UserProgressRepository progressRepo;

    public RepeatCommand(StatsService stats, AdaptiveLearningService adaptive,
                         BookRepository bookRepo, LessonRepository lessonRepo,
                         UserProgressRepository progressRepo) {
        this.stats = stats;
        this.adaptive = adaptive;
        this.bookRepo = bookRepo;
        this.lessonRepo = lessonRepo;
        this.progressRepo = progressRepo;
    }

    @Override
    public String getName() {
        return "repeat"; // без слеша: Bot срезает "/" до поиска в реестре
    }

    @Override
    public String getDescription() {
        return "Повторение слабых уроков и вопросов";
    }

    @Override
    public String getDetailedHelp() {
        return "/repeat — показывает слабый урок и вопросы, которые стоит повторить.\n"
                + "Данные берутся из статистики ответов (/stats).";
    }

    @Override
    public String execute(MessageContext context) {
        long peerId = context.peerId();

        UserProgress progress = progressRepo.findByPeerId(peerId);
        if (progress == null || progress.getBookId() == null || progress.getBookId().isBlank()) {
            return "📖 Сначала начните изучение книги: /learn <название>. "
                    + "Повторять пока нечего.";
        }
        String bookId = progress.getBookId();

        List<Integer> weakLessons = stats.weakLessons(peerId, bookId);

        if (weakLessons.isEmpty()) {
            if (adaptive.shouldSuggestRepeat(peerId, bookId)) {
                return "✅ Слабых мест не найдено. Но вы давно не отвечали (больше недели) —\n"
                        + "стоит освежить материал: напишите /learn.";
            }
            return "✅ Слабых мест не найдено — так держать! 💪";
        }

        int worst = weakLessons.get(0);
        Lesson lesson = lessonRepo.findByBookId(bookId).stream()
                .filter(l -> l.getLessonNumber() == worst)
                .findFirst()
                .orElse(null);

        if (lesson == null) {
            // Урок мог быть перезаписан повторным /upload (п. 12 ТЗ)
            return "⚠️ Слабый урок №" + worst + " не найден — возможно, книга была перезагружена.\n"
                    + "Статистика сбросится вместе с новыми ответами.";
        }

        StringBuilder sb = new StringBuilder();
        sb.append("🔁 Повторение слабого урока\n\n");
        sb.append("📖 Урок ").append(lesson.getLessonNumber())
                .append(": «").append(lesson.getTopic()).append("»\n\n");
        sb.append(lesson.getContent()).append("\n\n");
        sb.append("────────────────────\n");

        List<Integer> weakQuestions = stats.weakQuestions(peerId, bookId, worst);
        if (!weakQuestions.isEmpty()) {
            sb.append("⚠️ Обратите внимание на вопросы: ");
            for (int i = 0; i < weakQuestions.size(); i++) {
                if (i > 0) sb.append(", ");
                sb.append(weakQuestions.get(i) + 1); // индекс с 0 → номер с 1, как в /quiz
            }
            sb.append("\n");
        }

        // Подсказка с готовой командой: /quiz требует «название книги номер урока»
        String title = "название книги";
        for (Book b : bookRepo.findAll()) {
            if (b.getId().equals(bookId)) {
                title = b.getTitle();
                break;
            }
        }
        sb.append("Когда будете готовы, пройдите тест: /quiz ")
                .append(title).append(" ").append(worst).append("\n");
        sb.append("💡 После сдачи теста /next сам вернёт вас дальше, если точность подтянется.");

        return sb.toString();
    }
}
