package ru.studybot.command;

import ru.studybot.model.Book;
import ru.studybot.model.UserProgress;
import ru.studybot.repository.BookRepository;
import ru.studybot.repository.UserProgressRepository;
import ru.studybot.repository.UserStatsRepository;
import ru.studybot.stats.StatsService;

import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;

/**
 * Команда просмотра статистики усвоения материала (Задача 6, п. 7 ТЗ).
 * <p>
 * <b>Форматы вызова:</b>
 * <ul>
 *     <li>{@code /stats} — статистика по текущей книге пользователя.</li>
 *     <li>{@code /stats НазваниеКниги} — статистика по указанной книге.</li>
 * </ul>
 * </p>
 * <p>
 * <b>Вывод:</b>
 * <ul>
 *     <li>Таблица "урок → попытки, точность%" по всем урокам, по которым есть ответы.</li>
 *     <li>Блок "Слабые места" со списком уроков и подсказкой "напишите /learn, чтобы повторить урок N".</li>
 * </ul>
 * </p>
 * <p>
 * <b>Обработка ошибок:</b>
 * <ul>
 *     <li>Нет текущей книги и не указано название — понятная подсказка.</li>
 *     <li>Книга не найдена по названию — понятное сообщение.</li>
 *     <li>Нет ответов по книге — сообщение "пока нет статистики".</li>
 * </ul>
 * </p>
 * <p>
 * <b>ФИКС интеграции:</b> {@code getName()} возвращает "stats" без слеша —
 * {@code Bot.processMessage} срезает "/" ДО поиска в реестре, и имя со слешем
 * делало команду недостижимой (та же ловушка, что была у /schedule).
 * </p>
 */
public class StatsCommandTest implements Command {

    private final UserStatsRepository statsRepository;
    private final UserProgressRepository progressRepository;
    private final BookRepository bookRepository;
    private final StatsService statsService;

    public StatsCommandTest(UserStatsRepository statsRepository,
                        UserProgressRepository progressRepository,
                        BookRepository bookRepository,
                        StatsService statsService) {
        this.statsRepository = statsRepository;
        this.progressRepository = progressRepository;
        this.bookRepository = bookRepository;
        this.statsService = statsService;
    }

    @Override
    public String getName() {
        return "stats"; // без слеша: слеш срезается в Bot до поиска в реестре
    }

    @Override
    public String getDescription() {
        return "Посмотреть статистику усвоения материала и слабые места";
    }

    @Override
    public String getDetailedHelp() {
        return "Статистика усвоения материала:\n" +
               "  /stats              - статистика по текущей книге\n" +
               "  /stats Название     - статистика по указанной книге";
    }

    @Override
    public String execute(MessageContext context) {
        long peerId = context.peerId();
        String args = context.args() != null ? context.args().trim() : "";

        // Определяем bookId: либо из аргументов (по названию), либо из текущего прогресса
        String bookId;
        String bookTitle;

        if (args.isEmpty()) {
            // Берём текущую книгу пользователя
            UserProgress progress = progressRepository.findByPeerId(peerId);
            if (progress == null || progress.getBookId() == null || progress.getBookId().isBlank()) {
                return "📚 У вас нет текущей книги. Начните обучение командой /learn или укажите название книги: /stats НазваниеКниги";
            }
            bookId = progress.getBookId();
            // Находим книгу для получения названия через findAll() + фильтрацию
            // В BookRepository нет метода findById, поэтому ищем по списку
            Book book = findBookById(bookId);
            bookTitle = (book != null) ? book.getTitle() : "Неизвестная книга";
        } else {
            // Ищем книгу по названию (точное совпадение, регистронезависимо)
            Book foundBook = bookRepository.findByTitle(args);
            // Если findByTitle не нашёл — пробуем поиск по всем книгам с equalsIgnoreCase
            if (foundBook == null) {
                foundBook = bookRepository.findAll().stream()
                        .filter(b -> b.getTitle() != null && b.getTitle().equalsIgnoreCase(args))
                        .findFirst()
                        .orElse(null);
            }
            if (foundBook == null) {
                return "📚 Книга \"" + args + "\" не найдена. Проверьте название и попробуйте снова.";
            }
            bookId = foundBook.getId(); // В Book геттер называется getId(), а не getBookId()
            bookTitle = foundBook.getTitle();
        }

        // Получаем точность по урокам
        Map<Integer, int[]> lessonMap = statsRepository.lessonAccuracy(peerId, bookId);

        if (lessonMap.isEmpty()) {
            return "📊 По книге \"" + bookTitle + "\" пока нет статистики. Пройдите уроки командой /learn, чтобы появились данные.";
        }

        // Формируем таблицу статистики
        StringBuilder sb = new StringBuilder();
        sb.append("📊 Статистика по книге: ").append(bookTitle).append("\n\n");

        // Сортируем уроки по номеру для удобства чтения
        lessonMap.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(entry -> {
                    int lessonNumber = entry.getKey();
                    int[] counts = entry.getValue();
                    int correct = counts[0];
                    int total = counts[1];
                    double accuracy = (total > 0) ? (double) correct / total * 100 : 0;
                    sb.append("  • Урок ").append(lessonNumber).append(": ")
                            .append(total).append(" попыток, точность ")
                            .append(String.format("%.0f", accuracy)).append("%\n");
                });

        // Находим слабые места
        List<Integer> weakLessons = statsService.weakLessons(peerId, bookId);

        if (!weakLessons.isEmpty()) {
            sb.append("\n⚠️ Слабые места (стоит повторить):\n");
            for (int lessonNumber : weakLessons) {
                OptionalDouble accuracy = statsService.lessonAccuracy(peerId, bookId, lessonNumber);
                String accStr = accuracy.isPresent()
                        ? String.format("%.0f%%", accuracy.getAsDouble() * 100)
                        : "—";
                sb.append("  • Урок ").append(lessonNumber)
                        .append(" (точность ").append(accStr).append(")\n");
            }
            sb.append("\n💡 Напишите /learn, чтобы повторить слабые уроки.");
        } else {
            sb.append("\n✅ Слабых мест не обнаружено. Отличная работа!");
        }

        return sb.toString();
    }

    /**
     * Ищет книгу по ID через findAll() + фильтрацию.
     * <p>
     * В {@link BookRepository} нет метода {@code findById}, поэтому
     * используем {@code findAll()} и стрим для поиска.
     * Для учебного проекта с небольшим количеством книг это приемлемо.
     * </p>
     *
     * @param bookId идентификатор книги
     * @return найденная книга или null, если не найдена
     */
    private Book findBookById(String bookId) {
        return bookRepository.findAll().stream()
                .filter(b -> bookId.equals(b.getId())) // В Book геттер называется getId()
                .findFirst()
                .orElse(null);
    }
}
