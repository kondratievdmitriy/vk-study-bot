package ru.studybot.scheduler;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ru.studybot.model.UserProgress;
import ru.studybot.platform.Platform;
import ru.studybot.repository.UserProgressRepository;
import ru.studybot.repository.impl.InMemoryUserProgressRepository;


import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Модульные тесты для {@link ReminderScheduler} (Задача 5, п. 7 ТЗ).
 * <p>
 * <b>Что проверяют эти тесты:</b>
 * <ul>
 *     <li>Отправка напоминания, когда все условия выполнены
 *         (enabled=true, правильный день, время совпадает, lastSent=null).</li>
 *     <li>Пропуск, если enabled=false (пользователь написал /schedule off).</li>
 *     <li>Пропуск, если сегодня не входит в days.</li>
 *     <li>Пропуск, если время не совпадает с текущим.</li>
 *     <li>Пропуск, если lastSent уже равен сегодняшней дате (защита от дублей).</li>
 *     <li>Обновление lastSent ПОСЛЕ успешной отправки.</li>
 *     <li>Корректная обработка нескольких пользователей одновременно.</li>
 * </ul>
 * </p>
 * <p>
 * <b>Архитектурное решение:</b> вместо Mockito используется тестовая реализация
 * {@link TestPlatform}, которая запоминает все отправленные сообщения.
 * Это делает тесты проще, быстрее и не требует дополнительных зависимостей.
 * </p>
 * <p>
 * <b>Важно:</b> для работы этих тестов класс {@link ReminderScheduler} должен зависеть
 * от интерфейса {@link Platform}, а не от конкретного {@code VKPlatform}.
 * Это соответствует принципу Dependency Inversion (D из SOLID).
 * </p>
 */
class ReminderSchedulerTest {

    /**
     * Тестовый peerId из безопасного диапазона (согласно конвенции TEST_PEER_ID_BASE из ТЗ).
     * Если тесты случайно протечут в реальную БД, они не заденут реальных пользователей.
     */
    private static final long TEST_PEER_ID = 900_000_002L;

    private UserProgressRepository repository;
    private TestPlatform testPlatform;
    private ReminderScheduler scheduler;

    @BeforeEach
    void setUp() {
        // Используем реальный in-memory репозиторий — чисто, быстро, без моков
        repository = new InMemoryUserProgressRepository();
        testPlatform = new TestPlatform();
        scheduler = new ReminderScheduler(repository, testPlatform);
    }

    /**
     * Тестовая реализация {@link Platform}, которая запоминает все отправленные сообщения.
     * <p>
     * Используется вместо Mockito для проверки вызовов {@code sendMessage}.
     * В продакшене её не будет — она живёт только в тестах.
     * </p>
     */
    private static class TestPlatform implements Platform {
        final List<String> sentMessages = new ArrayList<>();
        final List<Long> sentToPeerIds = new ArrayList<>();

        @Override
        public void start() {
            // Не используется в тестах
        }

        @Override
        public void sendMessage(long peerId, String text) {
            sentMessages.add(text);
            sentToPeerIds.add(peerId);
        }

        
    }

    /**
     * Вспомогательный метод для создания JSON расписания с текущим временем и днём.
     * <p>
     * Это позволяет тестам быть независимыми от реального времени запуска:
     * мы всегда генерируем JSON, который "совпадает" с текущим моментом.
     * </p>
     *
     * @param enabled  значение поля enabled
     * @param lastSent значение поля lastSent (может быть null)
     * @return валидная JSON-строка расписания
     */
    private String createScheduleJson(boolean enabled, String lastSent) {
        String currentTime = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm"));
        String currentDay = LocalDate.now().getDayOfWeek().name(); // MONDAY, TUESDAY и т.д.

        return String.format(
                "{\"enabled\":%b,\"time\":\"%s\",\"days\":[\"%s\"],\"message\":\"Тестовое напоминание\",\"lastSent\":%s}",
                enabled,
                currentTime,
                currentDay,
                lastSent != null ? "\"" + lastSent + "\"" : "null"
        );
    }

    // ==================== ТЕСТЫ УСПЕШНОЙ ОТПРАВКИ ====================

    @Test
    void testCheckAndSendReminders_SendsWhenAllConditionsMet() {
        // Условия: enabled=true, сегодня правильный день, время совпадает, lastSent=null
        UserProgress user = new UserProgress(TEST_PEER_ID);
        repository.save(user);
        repository.saveScheduleSettings(TEST_PEER_ID, createScheduleJson(true, null));

        // Вызываем приватный метод через рефлексию
        invokeCheckAndSend();

        // Проверяем, что сообщение отправлено ровно один раз
        assertEquals(1, testPlatform.sentMessages.size());
        assertEquals("Тестовое напоминание", testPlatform.sentMessages.get(0));
        assertEquals(TEST_PEER_ID, testPlatform.sentToPeerIds.get(0));

        // Проверяем, что lastSent обновился на сегодня
        String updatedJson = repository.findScheduleSettings(TEST_PEER_ID);
        assertTrue(updatedJson.contains("\"lastSent\":\"" + LocalDate.now() + "\""));
    }

    @Test
    void testCheckAndSendReminders_UpdatesLastSentAfterSend() {
        // Проверяем, что lastSent обновляется ПОСЛЕ успешной отправки (п. 4 ТЗ)
        UserProgress user = new UserProgress(TEST_PEER_ID);
        repository.save(user);
        repository.saveScheduleSettings(TEST_PEER_ID, createScheduleJson(true, null));

        invokeCheckAndSend();

        String updatedJson = repository.findScheduleSettings(TEST_PEER_ID);
        assertNotNull(updatedJson);
        assertTrue(updatedJson.contains("\"lastSent\":\"" + LocalDate.now() + "\""));
    }

    // ==================== ТЕСТЫ ПРОПУСКА (РАЗНЫЕ УСЛОВИЯ) ====================

    @Test
    void testCheckAndSendReminders_SkipsWhenAlreadySentToday() {
        // Условия: lastSent = сегодня (уже отправляли — защита от дублей, п. 4 ТЗ)
        UserProgress user = new UserProgress(TEST_PEER_ID);
        repository.save(user);
        repository.saveScheduleSettings(TEST_PEER_ID, createScheduleJson(true, LocalDate.now().toString()));

        invokeCheckAndSend();

        // Сообщение НЕ должно быть отправлено
        assertEquals(0, testPlatform.sentMessages.size());
    }

    @Test
    void testCheckAndSendReminders_SkipsWhenDisabled() {
        // Условия: enabled=false (пользователь написал /schedule off)
        UserProgress user = new UserProgress(TEST_PEER_ID);
        repository.save(user);
        repository.saveScheduleSettings(TEST_PEER_ID, createScheduleJson(false, null));

        invokeCheckAndSend();

        assertEquals(0, testPlatform.sentMessages.size());
    }

    @Test
    void testCheckAndSendReminders_SkipsWhenNoSchedule() {
        // Условия: у пользователя нет настроек расписания
        UserProgress user = new UserProgress(TEST_PEER_ID);
        repository.save(user);

        invokeCheckAndSend();

        assertEquals(0, testPlatform.sentMessages.size());
    }

    @Test
    void testCheckAndSendReminders_SkipsWhenWrongDay() {
        // Условия: сегодня не тот день недели
        UserProgress user = new UserProgress(TEST_PEER_ID);
        repository.save(user);

        // Создаём расписание на "завтра" (гарантированно не сегодня)
        String tomorrow = LocalDate.now().plusDays(1).getDayOfWeek().name();
        String json = String.format(
                "{\"enabled\":true,\"time\":\"%s\",\"days\":[\"%s\"],\"message\":\"test\",\"lastSent\":null}",
                LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm")),
                tomorrow
        );
        repository.saveScheduleSettings(TEST_PEER_ID, json);

        invokeCheckAndSend();

        assertEquals(0, testPlatform.sentMessages.size());
    }

    @Test
    void testCheckAndSendReminders_SkipsWhenWrongTime() {
        // Условия: время не совпадает (ставим время, которое точно не сейчас)
        UserProgress user = new UserProgress(TEST_PEER_ID);
        repository.save(user);

        // Ставим время, которое гарантированно не совпадёт с текущим (+2 часа)
        String wrongTime = LocalTime.now().plusHours(2).format(DateTimeFormatter.ofPattern("HH:mm"));
        String currentDay = LocalDate.now().getDayOfWeek().name();
        String json = String.format(
                "{\"enabled\":true,\"time\":\"%s\",\"days\":[\"%s\"],\"message\":\"test\",\"lastSent\":null}",
                wrongTime,
                currentDay
        );
        repository.saveScheduleSettings(TEST_PEER_ID, json);

        invokeCheckAndSend();

        assertEquals(0, testPlatform.sentMessages.size());
    }

    // ==================== ТЕСТЫ НЕСКОЛЬКИХ ПОЛЬЗОВАТЕЛЕЙ ====================

    @Test
    void testCheckAndSendReminders_MultipleUsers() {
        // Проверяем, что планировщик корректно обрабатывает нескольких пользователей
        long peerId1 = TEST_PEER_ID;
        long peerId2 = TEST_PEER_ID + 1;

        UserProgress user1 = new UserProgress(peerId1);
        UserProgress user2 = new UserProgress(peerId2);
        repository.save(user1);
        repository.save(user2);

        // У первого пользователя условия выполнены, у второго — lastSent=сегодня
        repository.saveScheduleSettings(peerId1, createScheduleJson(true, null));
        repository.saveScheduleSettings(peerId2, createScheduleJson(true, LocalDate.now().toString()));

        invokeCheckAndSend();

        // Должно быть отправлено только одному пользователю (первому)
        assertEquals(1, testPlatform.sentMessages.size());
        assertEquals(peerId1, testPlatform.sentToPeerIds.get(0));
    }

    @Test
    void testCheckAndSendReminders_AllUsersGetReminders() {
        // Проверяем, что все符合条件的 пользователя получают напоминания
        long peerId1 = TEST_PEER_ID;
        long peerId2 = TEST_PEER_ID + 1;
        long peerId3 = TEST_PEER_ID + 2;

        for (long id : new long[]{peerId1, peerId2, peerId3}) {
            repository.save(new UserProgress(id));
            repository.saveScheduleSettings(id, createScheduleJson(true, null));
        }

        invokeCheckAndSend();

        // Все три должны получить напоминания
        assertEquals(3, testPlatform.sentMessages.size());
        assertTrue(testPlatform.sentToPeerIds.contains(peerId1));
        assertTrue(testPlatform.sentToPeerIds.contains(peerId2));
        assertTrue(testPlatform.sentToPeerIds.contains(peerId3));
    }

    // ==================== ТЕСТЫ УСТОЙЧИВОСТИ К ОШИБКАМ ====================

    @Test
    void testCheckAndSendReminders_ContinuesOnError() {
        // Проверяем, что ошибка у одного пользователя не ломает цикл для остальных
        long peerId1 = TEST_PEER_ID;
        long peerId2 = TEST_PEER_ID + 1;

        repository.save(new UserProgress(peerId1));
        repository.save(new UserProgress(peerId2));

        // У первого — валидное расписание
        repository.saveScheduleSettings(peerId1, createScheduleJson(true, null));
        // У второго — битый JSON (невалидный)
        repository.saveScheduleSettings(peerId2, "{invalid json}");

        invokeCheckAndSend();

        // Первый пользователь должен получить сообщение, несмотря на ошибку у второго
        assertEquals(1, testPlatform.sentMessages.size());
        assertEquals(peerId1, testPlatform.sentToPeerIds.get(0));
    }

    // ==================== ВСПОМОГАТЕЛЬНЫЕ МЕТОДЫ ====================

    /**
     * Вспомогательный метод для вызова приватного метода {@code checkAndSendReminders}
     * через рефлексию.
     * <p>
     * <b>Почему рефлексия?</b> Метод {@code checkAndSendReminders} объявлен как {@code private},
     * потому что он не должен вызываться извне — его запускает только {@link java.util.concurrent.ScheduledExecutorService}.
     * Но для тестирования нам нужно вызвать его напрямую, чтобы не ждать 30 секунд.
     * </p>
     * <p>
     * <b>Альтернатива:</b> можно изменить модификатор на package-private (убрать {@code private}),
     * и тогда тест сможет вызывать его напрямую: {@code scheduler.checkAndSendReminders();}.
     * Это компромисс между инкапсуляцией и тестируемостью.
     * </p>
     */
    private void invokeCheckAndSend() {
        try {
            java.lang.reflect.Method method = ReminderScheduler.class.getDeclaredMethod("checkAndSendReminders");
            method.setAccessible(true);
            method.invoke(scheduler);
        } catch (Exception e) {
            throw new RuntimeException("Не удалось вызвать checkAndSendReminders через рефлексию", e);
        }
    }
}