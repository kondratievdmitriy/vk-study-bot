package ru.studybot.command;

import org.junit.jupiter.api.Test;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import ru.studybot.repository.BookRepository;
import ru.studybot.repository.LessonRepository;
import ru.studybot.repository.impl.InMemoryBookRepository;
import ru.studybot.repository.impl.InMemoryLessonRepository;
import ru.studybot.splitter.TextSplitter;

/**
 * Модульные тесты /upload: текстовый сценарий загрузки (название | текст),
 * разбиение по заголовкам, перезапись при повторной загрузке и обработка
 * ошибок формата. Файловый сценарий проверяется только на обработке ошибки —
 * недоступный URL, чтобы тест не зависел от сети.
 */
class UploadCommandTest {

    private final BookRepository bookRepo = new InMemoryBookRepository();
    private final LessonRepository lessonRepo = new InMemoryLessonRepository();
    private final UploadCommand command =
            new UploadCommand(bookRepo, lessonRepo, new TextSplitter());

    /** Книга и хотя бы один урок сохраняются в оба репозитория. */
    @Test
    void execute_successfullySavesBookAndLessons() {
        String args = "Java ООП|Основы ООП. Инкапсуляция — это сокрытие деталей реализации. "
                + "Полиморфизм позволяет переопределять методы.";
        String result = command.execute(new MessageContext(99999L, args, List.of()));

        assertTrue(result.contains("Материал успешно загружен"));
        assertEquals(1, bookRepo.findAll().size());
        assertNotNull(bookRepo.findByTitle("Java ООП"));
        assertTrue(lessonRepo.findAll().size() >= 1);
    }

    /** Заголовки «Глава N: …» становятся темами уроков с нумерацией с 1. */
    @Test
    void execute_splitsTextByChapterHeadings() {
        String args = "Учебник|"
                + "Вводный абзац о книге.\n\n"
                + "Глава 1: Основы\n"
                + "Текст первой главы с изложением материала основ.\n\n"
                + "Глава 2: Продвинутые темы\n"
                + "Текст второй главы с более сложным материалом.";
        String result = command.execute(new MessageContext(99999L, args, List.of()));

        assertTrue(result.contains("Материал успешно загружен"));
        assertEquals(2, lessonRepo.findAll().size());
        assertEquals("Глава 1: Основы", lessonRepo.findAll().get(0).getTopic());
        assertEquals(1, lessonRepo.findAll().get(0).getLessonNumber());
        assertEquals(2, lessonRepo.findAll().get(1).getLessonNumber());
    }

    /** Регрессия: повторная загрузка перезаписывает уроки книги, а не дублирует;
     *  книга в репозитории остаётся одна. */
    @Test
    void execute_replacesLessonsOnReupload() {
        // Регрессия: повторная загрузка книги перезаписывает уроки, а не дублирует их.
        // Заголовок — на отдельной строке: строка «Глава N: ... Текст...» целиком
        // совпадает с шаблоном заголовка, и весь текст ушёл бы в тему урока.
        command.execute(new MessageContext(99999L,
                "Книга|Глава 1: Начало.\nТекст первой главы.", List.of()));
        assertEquals(1, bookRepo.findAll().size());
        assertEquals(1, lessonRepo.findAll().size());

        command.execute(new MessageContext(99999L,
                "Книга|Глава 2: Продолжение.\nТекст второй главы.", List.of()));

        assertEquals(1, bookRepo.findAll().size());
        assertEquals(1, lessonRepo.findAll().size(), "Старые уроки должны быть удалены");
        assertEquals("Глава 2: Продолжение.", lessonRepo.findAll().get(0).getTopic());
        assertEquals(1, lessonRepo.findAll().get(0).getLessonNumber());
    }

    /** Текст без разделителя «|» — внятная ошибка формата. */
    @Test
    void execute_handlesInvalidFormat() {
        String result = command.execute(new MessageContext(99999L, "Только название без разделителя", List.of()));
        assertTrue(result.contains("Ошибка: неверный формат"));
    }

    /** Пустой аргумент — подсказка по использованию. */
    @Test
    void execute_returnsErrorOnEmptyArgs() {
        String result = command.execute(new MessageContext(99999L, "", List.of()));
        assertTrue(result.contains("Использование"));
    }

    /** Файловый сценарий: недоступный URL даёт сообщение об ошибке чтения,
     *  а не необработанное исключение. localhost:1 отклоняется мгновенно. */
    @Test
    void execute_withFakeAttachmentReturnsErrorMessage() {
        MessageContext context = new MessageContext(99999L, "Книга", List.of("http://localhost:1/file.pdf"));
        String result = command.execute(context);
        assertTrue(result.contains("Не удалось"));
    }

    @Test
    void parseTitleAndAuthor_extractsAuthorFromBrackets() {
        assertArrayEquals(new String[]{"Горе от ума", "Грибоедов"},
                UploadCommand.parseTitleAndAuthor("Горе от ума (Грибоедов)"));
        assertArrayEquals(new String[]{"Стихотворения (1832)", null},
                UploadCommand.parseTitleAndAuthor("Стихотворения (1832)"));
        assertArrayEquals(new String[]{"Java ООП", null},
                UploadCommand.parseTitleAndAuthor("Java ООП"));
    }

}
