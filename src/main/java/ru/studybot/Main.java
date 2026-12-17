package ru.studybot;

import ru.studybot.bot.Bot;
import ru.studybot.command.AboutCommand;
import ru.studybot.command.AuthorCommand;
import ru.studybot.command.BookImportService;
import ru.studybot.command.CommandRegistry;
import ru.studybot.command.FindCommand;
import ru.studybot.command.HelpCommand;
import ru.studybot.command.LearnCommand;
import ru.studybot.command.NextCommand;
import ru.studybot.command.QuizCommand;
import ru.studybot.command.RepeatCommand;
import ru.studybot.command.ScheduleCommand;
import ru.studybot.command.StatsCommand;
import ru.studybot.command.SubmitCommand;
import ru.studybot.command.TextSplitterBookImportService;
import ru.studybot.command.UploadCommand;
import ru.studybot.platform.Platform;
import ru.studybot.platform.matrix.MatrixPlatform;
import ru.studybot.platform.vk.VKPlatform;
import ru.studybot.repository.BookRepository;
import ru.studybot.repository.LessonRepository;
import ru.studybot.repository.UserProgressRepository;
import ru.studybot.repository.UserStatsRepository;
import ru.studybot.repository.impl.InMemoryBookRepository;
import ru.studybot.repository.impl.InMemoryLessonRepository;
import ru.studybot.repository.impl.InMemoryUserProgressRepository;
import ru.studybot.repository.impl.InMemoryUserStatsRepository;
import ru.studybot.repository.impl.PgBookRepository;
import ru.studybot.repository.impl.PgLessonRepository;
import ru.studybot.repository.impl.PgUserProgressRepository;
import ru.studybot.repository.impl.PgUserStatsRepository;
import ru.studybot.scheduler.ReminderScheduler;
import ru.studybot.source.GutendexProvider;
import ru.studybot.source.WikisourceProvider;
import ru.studybot.splitter.TextSplitter;
import ru.studybot.stats.AdaptiveLearningService;
import ru.studybot.stats.AdaptiveQuizService;
import ru.studybot.stats.StatsService;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;

/**
 * Точка входа в приложение (Entry Point).
 */
public class Main {
    public static void main(String[] args) {
        String token = BotConfig.get("vk.access.token");
        int groupId = Integer.parseInt(BotConfig.get("vk.group.id"));

        if (token == null || token.isBlank()) {
            System.err.println("Не задана переменная окружения VK_TOKEN");
            System.exit(1);
        }

        CommandRegistry registry = new CommandRegistry();

        boolean useDb = Boolean.parseBoolean(BotConfig.get("db.enabled"));
        BookRepository bookRepo;
        LessonRepository lessonRepo;
        UserProgressRepository progressRepo;
        if (useDb) {
            bookRepo = new PgBookRepository();
            lessonRepo = new PgLessonRepository();
            progressRepo = new PgUserProgressRepository();
            System.out.println("Хранилище: PostgreSQL (" + BotConfig.get("db.url") + ")");
        } else {
            bookRepo = new InMemoryBookRepository();
            lessonRepo = new InMemoryLessonRepository();
            progressRepo = new InMemoryUserProgressRepository();
            System.out.println("Хранилище: in-memory (db.enabled=false)");
        }

        // === ЗАДАЧА 6: статистика и адаптация ===
        UserStatsRepository statsRepo = useDb
                ? new PgUserStatsRepository()
                : new InMemoryUserStatsRepository();

        // Все, что зависит от времени, получает Clock через конструктор (п. 3 ТЗ)
        Clock clock = Clock.systemDefaultZone();
        StatsService statsService = new StatsService(statsRepo, clock);
        AdaptiveLearningService adaptive =
                new AdaptiveLearningService(statsService, statsRepo, clock);
        AdaptiveQuizService adaptiveQuiz = new AdaptiveQuizService(statsService);

        // === ЗАДАЧА 7.3: внешние источники материалов ===
        BookImportService bookImportService =
                new TextSplitterBookImportService(bookRepo, lessonRepo, new TextSplitter());

        // Регистрируем команды (HelpCommand читает реестр динамически)
        registry.register(new AuthorCommand());
        registry.register(new AboutCommand());
        registry.register(new HelpCommand(registry));
        registry.register(new UploadCommand(bookRepo, lessonRepo, new TextSplitter()));
        registry.register(new FindCommand(bookRepo, lessonRepo,
                List.of(new GutendexProvider(), new WikisourceProvider()), bookImportService));
        registry.register(new LearnCommand(bookRepo, lessonRepo, progressRepo, adaptive));
        registry.register(new QuizCommand(bookRepo, lessonRepo, adaptiveQuiz));
        registry.register(new SubmitCommand(bookRepo, lessonRepo, progressRepo, statsRepo, clock, adaptiveQuiz));
        registry.register(new NextCommand(bookRepo, lessonRepo, progressRepo, adaptive));
        registry.register(new ScheduleCommand(progressRepo));
        registry.register(new StatsCommand(statsRepo, progressRepo, bookRepo, statsService));
        registry.register(new RepeatCommand(statsService, adaptive, bookRepo, lessonRepo, progressRepo));

        Bot bot = new Bot(registry);

        // === ЗАДАЧА 7.1: две платформы одновременно ===
        // platform.start() — блокирующий цикл (long polling у VK, /sync у Matrix),
        // поэтому каждая платформа живёт в своём потоке-демоне. Если обе запустить
        // в главном потоке подряд, вторая никогда не стартует.
        List<Platform> platforms = new ArrayList<>();
        platforms.add(new VKPlatform(token, groupId, bot));
        String matrixToken = BotConfig.get("matrix.access.token");
        if (matrixToken != null && !matrixToken.isBlank()) {
            platforms.add(new MatrixPlatform(matrixToken,
                    BotConfig.get("matrix.user.id"), bot));
            System.out.println("Matrix-платформа подключена (/sync)");
        } else {
            System.out.println("matrix.access.token не задан — Matrix отключён, работает только VK");
        }

        for (Platform p : platforms) {
            Thread t = new Thread(p::start, p.getClass().getSimpleName());
            t.setDaemon(true);
            t.start();
        }
        System.out.println("Платформы запущены: VK"
                + (platforms.size() > 1 ? " + Matrix" : ""));

        // Планировщику напоминаний пока шлём через VK; Matrix поддержан
        // через сохранённый маппинг комнат в sendMessage.
        ReminderScheduler scheduler = new ReminderScheduler(progressRepo, platforms.get(0), clock);
        scheduler.start();

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            System.out.println("Завершение работы бота...");
            scheduler.stop();
        }));

        try {
            Thread.currentThread().join(); // главный поток спит, демоны работают
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
