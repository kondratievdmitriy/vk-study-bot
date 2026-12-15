package ru.studybot.repository.impl;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import ru.studybot.db.Database;
import ru.studybot.model.Book;
import ru.studybot.model.Lesson;
import ru.studybot.model.LessonScore;
import ru.studybot.model.UserProgress;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Интеграционные тесты PostgreSQL-репозиториев (задача 4).
 * <p>
 * Требуют запущенной базы из db.url в config.properties. Если база
 * недоступна — тесты пропускаются, не падают: сборка не должна ломаться
 * на машине без PostgreSQL, а существующие тесты от БД не зависят.
 * </p>
 * <p>
 * ЧИСТКА ПОСЛЕ ТЕСТОВ: каждый тест регистрирует созданные им книги
 * и пользователей, а {@link #cleanup()} после каждого теста удаляет их
 * из базы. Тесты работают с реальной базой и не должны оставлять
 * в ней мусор: уроки удаляются каскадом (ON DELETE CASCADE),
 * прогресс пользователей остаётся, но без ссылки на книгу.
 * </p>
 */
class PgRepositoryTest {

    /** Диапазон vk_id для тестовых пользователей — заведомо вне реальных VK-идентификаторов. */
    private static final long TEST_PEER_ID_BASE = 900_000_000L;

    private static Connection connection;

    /** Названия книг, созданных текущим тестом, — удаляются в cleanup(). */
    private final List<String> createdBookTitles = new ArrayList<>();

    /** vk_id тестового пользователя текущего теста, если он создавался. */
    private Long createdPeerId;

    /** vk_id пользователей многопользовательских тестов — чистятся в cleanup(). */
    private final List<Long> createdPeerIds = new ArrayList<>();

    @BeforeAll
    static void connect() {
        try {
            connection = Database.getConnection();
        } catch (Exception e) {
            connection = null; // база недоступна — тесты пропустятся
        }
        assumeTrue(connection != null,
                "PostgreSQL недоступен — интеграционные тесты репозиториев пропущены");
    }

    /** Удаляет созданные тестом книги (каскадом — уроки) и тестовых пользователей. */
    @AfterEach
    void cleanup() {
        if (connection == null) {
            return;
        }
        for (String title : createdBookTitles) {
            try (PreparedStatement ps = connection.prepareStatement(
                    "DELETE FROM books WHERE title = ?")) {
                ps.setString(1, title);
                ps.executeUpdate();
            } catch (SQLException ignored) {
                // чистка не должна ломать результат теста: если удаление не вышло,
                // строка останется, но следующий запуск тестов создаст новые книги
            }
        }
        createdBookTitles.clear();

        if (createdPeerId != null) {
            try (PreparedStatement ps = connection.prepareStatement(
                    "DELETE FROM users WHERE vk_id = ?")) {
                ps.setLong(1, createdPeerId);
                ps.executeUpdate();
            } catch (SQLException ignored) {
                // см. выше
            }
            createdPeerId = null;
        }

        for (Long peerId : createdPeerIds) {
            try (PreparedStatement ps = connection.prepareStatement(
                    "DELETE FROM users WHERE vk_id = ?")) {
                ps.setLong(1, peerId);
                ps.executeUpdate();
            } catch (SQLException ignored) {
                // см. выше
            }
        }
        createdPeerIds.clear();
    }

    /** Создаёт книгу, регистрирует её для последующей чистки и сохраняет в базу. */
    private Book createBook(String title) {
        createdBookTitles.add(title);
        Book book = new Book(title);
        new PgBookRepository().save(book);
        return book;
    }

    /** Генерирует тестовый vk_id и регистрирует его для чистки в cleanup(). */
    private long newTestPeerId() {
        long peerId = TEST_PEER_ID_BASE + new Random().nextInt(1_000_000);
        createdPeerIds.add(peerId);
        return peerId;
    }

    /** Запускает задачи параллельно и собирает все непредвиденные исключения.
     *  Без Thread.sleep — проверка состояния, а не «повезёт-не-повезёт». */
    private static List<Throwable> runParallel(List<Callable<Void>> tasks) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
        List<Throwable> errors = new ArrayList<>();
        for (Callable<Void> task : tasks) {
            pool.submit(() -> {
                try {
                    task.call();
                } catch (Throwable t) {
                    synchronized (errors) {
                        errors.add(t);
                    }
                }
                return null;
            });
        }
        pool.shutdown();
        assertTrue(pool.awaitTermination(60, TimeUnit.SECONDS),
                "Потоки не завершились за 60 секунд");
        return errors;
    }

    /** Рекурсивно ищет SQLException в цепочке cause — Pg-репозитории
     *  оборачивают его в IllegalStateException. */
    private static SQLException findSqlException(Throwable t) {
        Throwable cur = t;
        while (cur != null) {
            if (cur instanceof SQLException e) {
                return e;
            }
            cur = cur.getCause();
        }
        return null;
    }

    /** Сохранение, поиск по названию и upsert книги; id восстанавливается из базы. */
    @Test
    void bookSaveFindAndUpdate() {
        PgBookRepository repo = new PgBookRepository();
        Book book = createBook("Тестовая книга " + UUID.randomUUID());
        String title = book.getTitle();

        book.setAuthor("Автор");
        book.setTotalLessons(11);
        repo.save(book);

        Book found = repo.findByTitle(title);
        assertNotNull(found);
        assertEquals("Автор", found.getAuthor());
        assertEquals(11, found.getTotalLessons());
        assertEquals(book.getId(), found.getId(), "id должен восстанавливаться из базы");

        // Повторный save — upsert: та же книга, обновлённые поля
        book.setTotalLessons(12);
        repo.save(book);
        assertEquals(12, repo.findByTitle(title).getTotalLessons());

        // Дублей не появляется
        assertEquals(1, repo.findAll().stream().filter(b -> title.equals(b.getTitle())).count());
    }

    /** Upsert уроков по паре (book_id, lesson_number) и сортировка findByBookId по номеру. */
    @Test
    void lessonSaveUpsertAndFindByBookId() {
        PgLessonRepository lessonRepo = new PgLessonRepository();
        Book book = createBook("Книга для уроков " + UUID.randomUUID());

        Lesson lesson = new Lesson(book.getId(), 1, "1. Тестовый раздел.", "RLE — это алгоритм сжатия.");
        lesson.setQuestions("[{\"type\":\"SHORT_ANSWER\"}]");
        lessonRepo.save(lesson);

        // Upsert: тот же (book_id, lesson_number) — обновление, а не дубль
        lesson.setQuestions("[{\"type\":\"TRUE_FALSE\"}]");
        lessonRepo.save(lesson);

        List<Lesson> found = lessonRepo.findByBookId(book.getId());
        assertEquals(1, found.size(), "upsert не должен плодить дубли уроков");
        assertEquals("1. Тестовый раздел.", found.get(0).getTopic());
        assertTrue(found.get(0).getQuestions().contains("TRUE_FALSE"));

        // Сортировка по номеру урока
        lessonRepo.save(new Lesson(book.getId(), 2, "2. Второй.", "Хаффман — это кодирование."));
        List<Lesson> sorted = lessonRepo.findByBookId(book.getId());
        assertEquals(2, sorted.size());
        assertEquals(1, sorted.get(0).getLessonNumber());
        assertEquals(2, sorted.get(1).getLessonNumber());
    }

    /** Уникальное ограничение БД отвергает прямой INSERT с дублирующим номером урока. */
    @Test
    void duplicateLessonNumberInSameBookRejectedByDatabase() {
        PgLessonRepository lessonRepo = new PgLessonRepository();
        Book book = createBook("Книга для конфликта " + UUID.randomUUID());
        lessonRepo.save(new Lesson(book.getId(), 1, "1. Первый.", "Текст"));

        // Прямой INSERT с другим id, но тем же (book_id, lesson_number):
        // уникальное ограничение БД должно отклонить его
        assertThrows(SQLException.class, () -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO lessons (lesson_id, book_id, lesson_number, content) VALUES (?, ?, 1, 'дубль')")) {
                ps.setString(1, UUID.randomUUID().toString());
                ps.setString(2, book.getId());
                ps.executeUpdate();
            }
        });
    }

    /** Прогресс ссылается на реальную книгу (FK users → books); round trip
     *  сохраняет все поля и попытки по урокам; повторный save обновляет строку. */
    @Test
    void userProgressRoundTrip() {
        PgUserProgressRepository repo = new PgUserProgressRepository();
        long peerId = TEST_PEER_ID_BASE + new Random().nextInt(1_000_000);
        createdPeerId = peerId;

        assertNull(repo.findByPeerId(peerId), "нового пользователя быть не должно");

        // Прогресс ссылается на реально существующую книгу:
        // users.current_book_id — внешний ключ на books, и база
        // корректно отклоняет «висячие» ссылки (проверено падением
        // предыдущей версии этого теста).
        Book book = createBook("Книга для прогресса " + UUID.randomUUID());

        UserProgress progress = new UserProgress(peerId);
        progress.setBookId(book.getId());
        progress.setCurrentLessonNumber(2);
        progress.setStatus(UserProgress.Status.STUDYING);
        progress.setLastLessonStatus(LessonScore.Status.CONDITIONALLY_PASSED);
        progress.incrementAttempts();
        progress.incrementAttempts();
        progress.getAttemptsPerLesson().put(1, 3);
        repo.save(progress);

        UserProgress restored = repo.findByPeerId(peerId);
        assertNotNull(restored);
        assertEquals(progress.getBookId(), restored.getBookId());
        assertEquals(2, restored.getCurrentLessonNumber());
        assertEquals(UserProgress.Status.STUDYING, restored.getStatus());
        assertEquals(LessonScore.Status.CONDITIONALLY_PASSED, restored.getLastLessonStatus());
        assertEquals(2, restored.getAttemptsForLesson(2));
        assertEquals(3, restored.getAttemptsForLesson(1));

        // save того же пользователя — обновление, а не дубль
        progress.setLastLessonStatus(LessonScore.Status.PASSED);
        repo.save(progress);
        assertEquals(1, repo.findAll().stream().filter(p -> p.getPeerId() == peerId).count());
        assertEquals(LessonScore.Status.PASSED, repo.findByPeerId(peerId).getLastLessonStatus());
    }

    /** Pg-путь: неизвестное название книги даёт null, а не исключение —
     *  команду /learn с опечаткой пользователь получит как внятный отказ. */
    @Test
    void findByTitleUnknownReturnsNull() {
        assertNull(new PgBookRepository().findByTitle("Нет такой книги " + UUID.randomUUID()));
    }

    /** Урок без сгенерированных вопросов (NULL в JSONB) корректно
     *  проходит сохранение и чтение — null не ломает mapRow. */
    @Test
    void lessonWithoutQuestionsSurvivesRoundTrip() {
        PgLessonRepository repo = new PgLessonRepository();
        Book book = createBook("Книга без вопросов " + UUID.randomUUID());
        Lesson lesson = new Lesson(book.getId(), 1, "1. Пустой.", "Короткий текст.");
        repo.save(lesson);
        Lesson restored = repo.findByBookId(book.getId()).get(0);
        assertNull(restored.getQuestions());
        assertEquals("1. Пустой.", restored.getTopic());
    }

    /** deleteByBookId удаляет только уроки своей книги, не задевая чужие. */
    @Test
    void deleteByBookIdRemovesOnlyOwnLessons() {
        PgLessonRepository repo = new PgLessonRepository();
        Book bookA = createBook("Книга А " + UUID.randomUUID());
        Book bookB = createBook("Книга Б " + UUID.randomUUID());
        repo.save(new Lesson(bookA.getId(), 1, "1. А.", "Текст А"));
        repo.save(new Lesson(bookB.getId(), 1, "1. Б.", "Текст Б"));

        repo.deleteByBookId(bookA.getId());

        assertTrue(repo.findByBookId(bookA.getId()).isEmpty());
        assertEquals(1, repo.findByBookId(bookB.getId()).size(), "Чужие уроки не задеты");
    }

    // ── Многопользовательский режим: параллельные запись, чтение и удаление ──

    /** Четыре пользователя параллельно пишут и читают только свои строки:
     *  изоляция по vk_id не нарушается, пул соединений не перемешивает запросы.
     *  Автоматизированная версия живого эксперимента из лога (два пользователя
     *  одновременно изучают разные книги). */
    @Test
    void concurrentUsersReadAndWriteOnlyOwnRows() throws Exception {
        PgUserProgressRepository repo = new PgUserProgressRepository();
        Book book = createBook("Изоляция " + UUID.randomUUID());

        List<Long> peers = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            peers.add(newTestPeerId());
        }

        List<Callable<Void>> tasks = new ArrayList<>();
        for (long peerId : peers) {
            tasks.add(() -> {
                for (int lesson = 1; lesson <= 25; lesson++) {
                    UserProgress p = new UserProgress(peerId);
                    p.setBookId(book.getId());
                    p.setCurrentLessonNumber(lesson);
                    repo.save(p);

                    UserProgress read = repo.findByPeerId(peerId);
                    assertNotNull(read, "Строка пользователя исчезла во время записи");
                    assertEquals(lesson, read.getCurrentLessonNumber(),
                            "Пользователь " + peerId + " увидел чужую или свою старую запись");
                }
                return null;
            });
        }
        List<Throwable> errors = runParallel(tasks);
        assertTrue(errors.isEmpty(), "Ошибки при параллельной работе пользователей: " + errors);
    }

    /** Параллельные запись и чтение одного пользователя: single-statement upsert
     *  атомарен, поэтому читатель видит только целостные состояния — старое
     *  или новое, никогда не смесь (например, урок 7 при пустом progress). */
    @Test
    void concurrentReadWriteSameUserNeverSeesPartialState() throws Exception {
        PgUserProgressRepository repo = new PgUserProgressRepository();
        Book book = createBook("Атомарность " + UUID.randomUUID());
        long peerId = newTestPeerId();

        AtomicBoolean writerDone = new AtomicBoolean(false);
        List<Throwable> errors = runParallel(List.of(
                () -> {
                    for (int lesson = 1; lesson <= 50; lesson++) {
                        UserProgress p = new UserProgress(peerId);
                        p.setBookId(book.getId());
                        p.setCurrentLessonNumber(lesson);
                        repo.save(p);
                    }
                    writerDone.set(true);
                    return null;
                },
                () -> {
                    while (!writerDone.get()) {
                        UserProgress p = repo.findByPeerId(peerId);
                        if (p != null) {
                            int lesson = p.getCurrentLessonNumber();
                            assertTrue(lesson >= 1 && lesson <= 50,
                                    "Повреждённое состояние: урок " + lesson
                                            + " при progress " + p.getAttemptsPerLesson().keySet());
                        }
                    }
                    return null;
                }));
        assertTrue(errors.isEmpty(), "Ошибки при параллельных чтении/записи: " + errors);
    }

    /** Восемь потоков одновременно сохраняют один и тот же урок:
     *  upsert по (book_id, lesson_number) сводит всё к одной строке,
     *  ни один поток не падает с duplicate key. */
    @Test
    void concurrentSameLessonUpsertsYieldSingleRow() throws Exception {
        PgLessonRepository repo = new PgLessonRepository();
        Book book = createBook("Гонка уроков " + UUID.randomUUID());

        List<String> contents = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            contents.add("Вариант содержимого №" + i);
        }
        List<Callable<Void>> tasks = new ArrayList<>();
        for (String content : contents) {
            tasks.add(() -> {
                repo.save(new Lesson(book.getId(), 1, "1. Тема.", content));
                return null;
            });
        }
        List<Throwable> errors = runParallel(tasks);

        assertTrue(errors.isEmpty(), "Upsert урока не выдержал гонку: " + errors);
        List<Lesson> rows = repo.findByBookId(book.getId());
        assertEquals(1, rows.size(), "Дубли урока после параллельной записи");
        assertTrue(contents.contains(rows.get(0).getContent()),
                "В базе оказалось содержимое, которое никто не записывал");
    }

    /** Удаление книги при параллельной записи прогресса: допустимы ровно два
     *  исхода — запись прошла до удаления (ON DELETE SET NULL обнулит ссылку)
     *  или запись упала с FK-нарушением (SQLSTATE 23503). Любая другая
     *  ошибка — дефект. */
    @Test
    void concurrentSaveAgainstDeletedBookFailsCleanly() throws Exception {
        PgUserProgressRepository repo = new PgUserProgressRepository();
        Book book = createBook("Удаление под нагрузкой " + UUID.randomUUID());
        long peerId = newTestPeerId();

        List<Throwable> errors = runParallel(List.of(
                () -> {
                    // Удаляем книгу напрямую (репозиторий книг не имеет delete —
                    // сценарий «книга исчезла из базы» проверяем на уровне SQL)
                    try (PreparedStatement ps = connection.prepareStatement(
                            "DELETE FROM books WHERE book_id = ?")) {
                        ps.setString(1, book.getId());
                        ps.executeUpdate();
                    }
                    return null;
                },
                () -> {
                    for (int i = 0; i < 20; i++) {
                        UserProgress p = new UserProgress(peerId);
                        p.setBookId(book.getId());
                        p.setCurrentLessonNumber(1);
                        repo.save(p);
                    }
                    return null;
                }));

        // Каждая ошибка — только FK-нарушение, завёрнутое репозиторием
        for (Throwable t : errors) {
            SQLException sql = findSqlException(t);
            assertNotNull(sql, "Непредвиденная ошибка не-SQL природы: " + t);
            assertEquals("23503", sql.getSQLState(),
                    "Ожидалось FK-нарушение, получено: " + sql.getSQLState() + " — " + sql.getMessage());
        }

        // Итог согласован: пользователь либо не создался, либо остался без книги
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT current_book_id FROM users WHERE vk_id = ?")) {
            ps.setLong(1, peerId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    assertNull(rs.getString("current_book_id"),
                            "Ссылка на удалённую книгу не обнулилась (ON DELETE SET NULL)");
                }
            }
        }
    }
}
