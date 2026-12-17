package ru.studybot.command;

import ru.studybot.DocumentReader;
import ru.studybot.FileDownloader;
import ru.studybot.model.Book;
import ru.studybot.model.Lesson;
import ru.studybot.repository.BookRepository;
import ru.studybot.repository.LessonRepository;
import ru.studybot.splitter.TextSplitter;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Команда /upload — единая точка загрузки учебного материала.
 * <p>
 * Два сценария:
 * 1. С файлом: /upload Название книги + прикреплённый файл (TXT, PDF, DOCX).
 *    Файл скачивается, читается, текст разбивается на блоки-уроки.
 * 2. С текстом: /upload Название книги | Текст материала (первая «|» — разделитель).
 *    Текст разбивается на блоки-уроки.
 * </p>
 * <p>
 * АВТОР: если название указано в виде «Название (Автор)», скобочная часть
 * сохраняется в столбец author (та же схема, что и в /find для материалов
 * из внешних источников). Год в скобках («Стихотворения (1832)») автором
 * не считается. Если скобок нет — автор остаётся пустым.
 * </p>
 * <p>
 * Деление и сохранение выполняет {@link TextSplitterBookImportService} —
 * тот же пайплайн, что использует /find для материалов из внешних источников.
 * </p>
 */
public class UploadCommand implements Command {

    private static final Logger LOG = Logger.getLogger(UploadCommand.class.getName());

    private final BookImportService importService;
    private final LessonRepository lessonRepo;

    /** Основной конструктор (используется в Main). */
    public UploadCommand(BookRepository bookRepo, LessonRepository lessonRepo) {
        this(new TextSplitterBookImportService(bookRepo, lessonRepo, new TextSplitter()), lessonRepo);
    }

    /** Конструктор с явным сплиттером — для тестов. */
    public UploadCommand(BookRepository bookRepo, LessonRepository lessonRepo, TextSplitter splitter) {
        this(new TextSplitterBookImportService(bookRepo, lessonRepo, splitter), lessonRepo);
    }

    /** Конструктор с готовым сервисом импорта. */
    public UploadCommand(BookImportService importService, LessonRepository lessonRepo) {
        this.importService = importService;
        this.lessonRepo = lessonRepo;
    }

    @Override
    public String getName() {
        return "upload";
    }

    @Override
    public String getDescription() {
        return "Загрузка учебного материала (файлом или текстом)";
    }

    @Override
    public String getDetailedHelp() {
        return "/upload <Название> + прикреплённый файл — загрузка из файла (TXT, PDF, DOCX).\n"
                + "/upload <Название> | <Текст> — загрузка текстом.\n"
                + "Автор можно указать в скобках: «Название (Автор)» — сохранится в карточку книги.\n"
                + "Текст автоматически разбивается на блоки-уроки.\n"
                + "Повторная загрузка книги перезаписывает её уроки.\n"
                + "Пример: /upload Java ООП (Иванов) | Глава 1: Инкапсуляция — это сокрытие деталей реализации...";
    }

    @Override
    public String execute(MessageContext context) {
        List<String> attachments = context.attachmentUrls();
        if (attachments != null && !attachments.isEmpty()) {
            return uploadFromFile(attachments.get(0), context.args());
        }
        return uploadFromText(context.args());
    }

    /** Сценарий 1: материал приходит файлом. Аргументы — название книги (опционально). */
    private String uploadFromFile(String fileUrl, String args) {
        String bookTitle = (args != null && !args.isBlank()) ? args.strip() : titleFromUrl(fileUrl);
        String[] parts = parseTitleAndAuthor(bookTitle);
        try {
            Path tempFile = FileDownloader.downloadFile(fileUrl);
            String text = DocumentReader.readFile(tempFile.toString());
            Files.deleteIfExists(tempFile);
            return saveMaterial(parts[0], parts[1], text);
        } catch (IllegalArgumentException e) {
            return "❌ Ошибка: " + e.getMessage();
        } catch (Exception e) {
            // Реальная причина ошибки больше не глотается —
            // без этого стектрейса любая ошибка (включая падение в сплиттере)
            // выглядела как «файл не читается»
            LOG.log(Level.WARNING, "Ошибка при обработке файла: " + fileUrl, e);
            return "❌ Не удалось прочитать файл. Убедитесь, что это TXT, PDF или DOCX.";
        }
    }

    /** Сценарий 2: материал приходит текстом в формате «Название книги | Текст». */
    private String uploadFromText(String args) {
        if (args == null || args.isBlank()) {
            return "⚠️ Использование: /upload <Название книги> | <Текст> "
                    + "или прикрепите файл (TXT, PDF, DOCX) к сообщению.";
        }
        // split возвращает String[] — массив частей, разделённых первой «|»
        String[] parts = args.split("\\|", 2);
        if (parts.length < 2 || parts[1].isBlank()) {
            return "Ошибка: неверный формат. Используйте: Название книги | Текст (разделитель |)";
        }
        String[] titleAndAuthor = parseTitleAndAuthor(parts[0].strip());
        return saveMaterial(titleAndAuthor[0], titleAndAuthor[1], parts[1].strip());
    }

    /** Общая логика: деление на уроки через общий сервис и формирование ответа. */
    private String saveMaterial(String bookTitle, String author, String text) {
        Book book = importService.importText(bookTitle, author, text);
        if (book == null) {
            return "Ошибка: не удалось извлечь текст материала.";
        }
        // Уроки уже сохранены в importText — берём их для итогового сообщения
        List<Lesson> lessons = lessonRepo.findByBookId(book.getId());
        int first = lessons.get(0).getLessonNumber();
        int last = lessons.get(lessons.size() - 1).getLessonNumber();
        return "Материал успешно загружен!\n"
                + "Книга: " + bookTitle + "\n"
                + "Уроков: " + lessons.size() + "\n"
                + "Номера уроков: " + first + "–" + last;
    }

    /**
     * Разбирает аргумент команды на название и автора: «Название (Автор)».
     * Возвращает массив из двух элементов: [0] — название, [1] — автор или null.
     * Скобки с годом («Стихотворения (1832)») автором не считаются.
     */
    static String[] parseTitleAndAuthor(String input) {
        if (input == null) {
            return new String[]{null, null};
        }
        String value = input.strip();
        if (value.endsWith(")")) {
            int open = value.lastIndexOf('(');
            if (open > 0) {
                String inner = value.substring(open + 1, value.length() - 1).strip();
                boolean isYear = inner.matches("\\d{1,4}(\\s*г(ода?)?\\.?.*)?");
                if (!inner.isEmpty() && !isYear) {
                    return new String[]{value.substring(0, open).strip(), inner};
                }
            }
        }
        return new String[]{value, null};
    }

    /** Если пользователь не указал название книги — берём имя файла. */
    private String titleFromUrl(String fileUrl) {
        String path = fileUrl;
        int query = path.indexOf('?');
        if (query != -1) path = path.substring(0, query);
        int slash = path.lastIndexOf('/');
        String name = slash != -1 ? path.substring(slash + 1) : path;
        int dot = name.lastIndexOf('.');
        return dot != -1 ? name.substring(0, dot) : name;
    }
}
