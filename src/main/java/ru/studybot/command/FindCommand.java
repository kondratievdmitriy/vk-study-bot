package ru.studybot.command;

import ru.studybot.model.Book;
import ru.studybot.repository.BookRepository;
import ru.studybot.repository.LessonRepository;
import ru.studybot.source.BookSearchResult;
import ru.studybot.source.BookSourceProvider;

import java.util.ArrayList;
import java.util.List;

/**
 * Команда /find — поиск и загрузка материалов из внешних источников (Задача 7.3).
 * <p>
 * Состояние диалога не хранится: /find <запрос> — выдаёт объединённый список
 * результатов с нумерацией и пометкой источника; /find <запрос> N — скачивает
 * N-й результат и создаёт книгу через {@link BookImportService} (тот же
 * пайплайн деления на уроки, что и в /upload). Автор из результата поиска
 * сохраняется в отдельный столбец, название книги остаётся чистым.
 * </p>
 */
public class FindCommand implements Command {

    /** Максимум результатов с одного источника. */
    static final int LIMIT_PER_SOURCE = 5;

    private final LessonRepository lessonRepo;
    private final List<BookSourceProvider> providers;
    private final BookImportService importer;

    public FindCommand(BookRepository bookRepo, LessonRepository lessonRepo,
                       List<BookSourceProvider> providers, BookImportService importer) {
        this.lessonRepo = lessonRepo;
        this.providers = providers;
        this.importer = importer;
    }

    @Override
    public String getName() {
        return "find";
    }

    @Override
    public String getDescription() {
        return "Поиск книг во внешних источниках и загрузка как материала";
    }

    @Override
    public String getDetailedHelp() {
        return "/find <запрос> — поиск книг (Gutenberg, Викитека).\n"
                + "/find <запрос> N — загрузить N-й результат из списка как новую книгу.";
    }

    @Override
    public String execute(MessageContext context) {
        String args = context.args() == null ? "" : context.args().strip();
        if (args.isEmpty()) {
            return "⚠️ Использование: /find <запрос> — или /find <запрос> N — загрузить N-й результат.";
        }

        // Последний токен — число? Тогда это выбор результата из предыдущего поиска.
        String[] tokens = args.split("\\s+");
        Integer selection = null;
        String query;
        String last = tokens[tokens.length - 1];
        if (tokens.length >= 2 && last.matches("\\d{1,2}")) {
            selection = Integer.parseInt(last);
            query = join(tokens, 0, tokens.length - 1);
        } else {
            query = args;
        }

        List<BookSearchResult> results = searchAll(query);
        if (results.isEmpty()) {
            return "❌ По запросу «" + query + "» ничего не найдено, а источники недоступны.\n"
                    + "Попробуйте позже или загрузите свой файл: /upload.";
        }

        if (selection == null) {
            return formatResults(query, results);
        }
        if (selection < 1 || selection > results.size()) {
            return "⚠️ Результата №" + selection + " нет. В последнем поиске — " + results.size()
                    + " результатов. Повторите: /find " + query;
        }
        return importResult(results.get(selection - 1));
    }

    /** Поиск по всем провайдерам; сбой одного источника не мешает остальным. */
    private List<BookSearchResult> searchAll(String query) {
        List<BookSearchResult> results = new ArrayList<>();
        for (BookSourceProvider provider : providers) {
            try {
                results.addAll(provider.search(query, LIMIT_PER_SOURCE));
            } catch (Exception e) {
                // Отказоустойчивость: источник недоступен — ищем в остальных
            }
        }
        return results;
    }

    private String formatResults(String query, List<BookSearchResult> results) {
        StringBuilder sb = new StringBuilder();
        sb.append("🔎 Результаты по запросу «").append(query).append("»:\n\n");
        String lastSource = null;
        for (int i = 0; i < results.size(); i++) {
            BookSearchResult r = results.get(i);
            if (!r.getSourceName().equals(lastSource)) {
                sb.append("── ").append(r.getSourceName()).append(" ──\n");
                lastSource = r.getSourceName();
            }
            sb.append(i + 1).append(". ").append(r).append("\n");
        }
        sb.append("\nЗагрузить материал: /find ").append(query).append(" <номер из списка>\n");
        sb.append("⚠️ Повторяйте команду с тем же запросом — результаты стабильно упорядочены.");
        return sb.toString();
    }

    private String importResult(BookSearchResult result) {
        if (result.getDownloadUrl() == null) {
            return "❌ Для «" + result.getTitle() + "» нет открытого текста — выберите другой результат.";
        }
        String text;
        try {
            text = providerOf(result).download(result);
        } catch (Exception e) {
            text = null;
        }
        if (text == null || text.isBlank()) {
            return "❌ Не удалось скачать текст «" + result.getTitle() + "» ("
                    + result.getSourceName() + "). Попробуйте другой результат или /upload.";
        }
        Book book = importer.importText(result.getTitle(), result.getAuthor(), text);
        if (book == null) {
            return "❌ Из текста «" + result.getTitle() + "» не удалось выделить уроки. "
                    + "Возможно, он слишком короткий или неструктурированный.";
        }
        int lessonCount = lessonRepo.findByBookId(book.getId()).size();
        return "📚 Книга «" + book.getTitle() + "» загружена (" + result.getSourceName() + "): "
                + lessonCount + " урок(ов).\nНачать изучение: /learn " + book.getTitle();
    }

    private BookSourceProvider providerOf(BookSearchResult result) {
        for (BookSourceProvider provider : providers) {
            if (provider.getName().equals(result.getSourceName())) {
                return provider;
            }
        }
        throw new IllegalStateException("Нет провайдера для источника: " + result.getSourceName());
    }

    private static String join(String[] tokens, int from, int to) {
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < to; i++) {
            if (i > from) {
                sb.append(' ');
            }
            sb.append(tokens[i]);
        }
        return sb.toString();
    }
}
