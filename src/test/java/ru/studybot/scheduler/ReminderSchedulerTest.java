package ru.studybot.scheduler;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ru.studybot.model.UserProgress;
import ru.studybot.platform.Platform;
import ru.studybot.repository.UserProgressRepository;
import ru.studybot.repository.impl.InMemoryUserProgressRepository;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Модульные тесты для {@link ReminderScheduler} (Задача 5, п. 7 ТЗ +
 * техдолг по замечанию преподавателя: проверка дня и времени напоминания).
 * <p>
 * <b>Ключевой принцип:</b> все проверки времени — на фиксированных часах
 * ({@link Clock#fixed}). Тест «телепортируется» в любую выбранную точку:
 * понедельник 19:00, воскресенье 19:00, минута до/после. Ни один тест
 * не ждёт реального времени — весь файл выполняется за десятки миллисекунд.
 * Рефлексия не нужна: планировщик открывает публичный {@code tick()}.
 * </p>
 * <p>
 * 2026-12-06 — воскресенье, 2026-12-07 — понедельник.
 * </p>
 * <p>
 * <b>Архитектурное решение:</b> вместо Mockito используется тестовая реализация
 * {@link TestPlatform}, которая запоминает все отправленные сообщения.
 * Это делает тесты проще, быстрее и не требует дополнительных зависимостей.
 * </p>
 */
class ReminderSchedulerTest {

    private static final long TEST_PEER_ID = 900_000_002L;

    /** Понедельник 19:00 — базовая точка всех сценариев. */
    private static final LocalDateTime MONDAY_19_00 = LocalDateTime.of(2026, 12, 7, 19, 0);

    private UserProgressRepository repository;
    private TestPlatform testPlatform;

    /**
     * Тестовая реализация {@link Platform}, которая запоминает все отправленные сообщения.
     * В продакшене её не будет — она живёт только в тестах.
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

    @BeforeEach
    void setUp() {
        repository = new InMemoryUserProgressRepository();
        testPlatform = new TestPlatform();
        // Профиль пользователя обязан существовать, как после /learn
        repository.save(new UserProgress(TEST_PEER_ID));
    }

    /** Фиксированные часы, застрявшие на выбранной точке времени. */
    private static Clock clock(LocalDateTime at) {
        return Clock.fixed(at.toInstant(ZoneOffset.UTC), ZoneOffset.UTC);
    }

    private ReminderScheduler scheduler(LocalDateTime now) {
        return new ReminderScheduler(repository, testPlatform, clock(now));
    }

    /** Записывает расписание в репозиторий от имени команды /schedule. */
    private void saveSchedule(long peerId, String time, String days, String lastSent) throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        ObjectNode node = mapper.createObjectNode();
        node.put("enabled", true);
        node.put("time", time);
        var daysArray = node.putArray("days");
        for (String d : days.split(",")) {
            daysArray.add(d.trim());
        }
        node.put("message", "Тестовое напоминание");
        if (lastSent != null) {
            node.put("lastSent", lastSent);
        } else {
            node.putNull("lastSent");
        }
        repository.saveScheduleSettings(peerId, node.toString());
    }

    /** Выключает напоминания так, как это делает команда /schedule off. */
    private void disableSchedule(long peerId) throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        ObjectNode node = (ObjectNode) mapper.readTree(repository.findScheduleSettings(peerId));
        node.put("enabled", false);
        repository.saveScheduleSettings(peerId, node.toString());
    }

    // ==================== ТОЧНЫЙ ДЕНЬ И ВРЕМЯ ====================

    @Test
    void testCheckAndSendReminders_SendsWhenAllConditionsMet() throws Exception {
        // enabled=true, понедельник в days, время 19:00, lastSent=null → отправка
        saveSchedule(TEST_PEER_ID, "19:00", "MONDAY", null);

        scheduler(MONDAY_19_00).tick();

        assertEquals(1, testPlatform.sentMessages.size());
        assertEquals("Тестовое напоминание", testPlatform.sentMessages.get(0));
        assertEquals(TEST_PEER_ID, testPlatform.sentToPeerIds.get(0));
    }

    @Test
    void testCheckAndSendReminders_UpdatesLastSentAfterSend() throws Exception {
        // lastSent обновляется ПОСЛЕ успешной отправки — датой из Clock, не из системных часов
        saveSchedule(TEST_PEER_ID, "19:00", "MONDAY", null);

        scheduler(MONDAY_19_00).tick();

        String updatedJson = repository.findScheduleSettings(TEST_PEER_ID);
        assertNotNull(updatedJson);
        assertTrue(updatedJson.contains("\"lastSent\":\"2026-12-07\""),
                "lastSent должен зафиксировать дату отправки из инъецированного Clock");
    }

    /** Минута до назначенного времени: день тот же, время ещё не наступило — тишина. */
    @Test
    void testCheckAndSendReminders_NoReminderMinuteBefore() throws Exception {
        saveSchedule(TEST_PEER_ID, "19:00", "MONDAY", null);

        scheduler(MONDAY_19_00.minusMinutes(1)).tick();

        assertTrue(testPlatform.sentMessages.isEmpty(), "в 18:59 напоминания быть не должно");
    }

    /** Минута после назначенного времени: окно уже прошло — тишина. */
    @Test
    void testCheckAndSendReminders_NoReminderMinuteAfter() throws Exception {
        saveSchedule(TEST_PEER_ID, "19:00", "MONDAY", null);

        scheduler(MONDAY_19_00.plusMinutes(1)).tick();

        assertTrue(testPlatform.sentMessages.isEmpty(), "в 19:01 напоминания быть не должно");
    }

    /** Другое время того же дня (21:35 при расписании 19:00) — тишина. */
    @Test
    void testCheckAndSendReminders_SkipsWhenWrongTime() throws Exception {
        saveSchedule(TEST_PEER_ID, "19:00", "MONDAY", null);

        scheduler(MONDAY_19_00.plusHours(2).plusMinutes(35)).tick();

        assertTrue(testPlatform.sentMessages.isEmpty());
    }

    // ==================== ПРОВЕРКА ДНЯ НЕДЕЛИ ====================

    /** Вторник 19:00: время совпадает, но день не входит в days — тишина. */
    @Test
    void testCheckAndSendReminders_SkipsWhenWrongDay() throws Exception {
        String tomorrow = MONDAY_19_00.plusDays(1).getDayOfWeek().name(); // TUESDAY
        saveSchedule(TEST_PEER_ID, "19:00", tomorrow, null);

        scheduler(MONDAY_19_00).tick();

        assertTrue(testPlatform.sentMessages.isEmpty());
    }

    /** Воскресенье 19:00 при расписании «пн»: напоминание приходит только в указанный день. */
    @Test
    void testCheckAndSendReminders_NoReminderOnUnscheduledDayEvenAtSameTime() throws Exception {
        saveSchedule(TEST_PEER_ID, "19:00", "MONDAY", null);

        scheduler(LocalDateTime.of(2026, 12, 6, 19, 0)).tick(); // воскресенье

        assertTrue(testPlatform.sentMessages.isEmpty());
    }

    // ==================== СОСТОЯНИЯ РАСПИСАНИЯ ====================

    @Test
    void testCheckAndSendReminders_SkipsWhenDisabled() throws Exception {
        saveSchedule(TEST_PEER_ID, "19:00", "MONDAY", null);
        disableSchedule(TEST_PEER_ID);

        scheduler(MONDAY_19_00).tick();

        assertTrue(testPlatform.sentMessages.isEmpty(), "после /schedule off напоминаний нет");
    }

    @Test
    void testCheckAndSendReminders_SkipsWhenNoSchedule() {
        // У пользователя нет настроек расписания вовсе
        scheduler(MONDAY_19_00).tick();

        assertTrue(testPlatform.sentMessages.isEmpty());
    }

    // ==================== ЗАЩИТА ОТ ДУБЛЕЙ (lastSent) ====================

    /** lastSent = сегодня: повторный тик в ту же минуту НЕ шлёт второе напоминание. */
    @Test
    void testCheckAndSendReminders_SkipsWhenAlreadySentToday() throws Exception {
        saveSchedule(TEST_PEER_ID, "19:00", "MONDAY", "2026-12-07");

        scheduler(MONDAY_19_00).tick();

        assertTrue(testPlatform.sentMessages.isEmpty());
    }

    /** lastSent = вчера: в понедельник напоминание приходит. */
    @Test
    void testCheckAndSendReminders_ResendNextDayWhenLastSentYesterday() throws Exception {
        saveSchedule(TEST_PEER_ID, "19:00", "MONDAY", "2026-12-06");

        scheduler(MONDAY_19_00).tick();

        assertEquals(1, testPlatform.sentMessages.size());
    }

    // ==================== НЕСКОЛЬКО ПОЛЬЗОВАТЕЛЕЙ ====================

    @Test
    void testCheckAndSendReminders_MultipleUsers() throws Exception {
        long peerId2 = TEST_PEER_ID + 1;
        repository.save(new UserProgress(peerId2));

        // Первый: условия выполнены. Второй: уже получал напоминание сегодня.
        saveSchedule(TEST_PEER_ID, "19:00", "MONDAY", null);
        saveSchedule(peerId2, "19:00", "MONDAY", "2026-12-07");

        scheduler(MONDAY_19_00).tick();

        assertEquals(1, testPlatform.sentMessages.size());
        assertEquals(TEST_PEER_ID, testPlatform.sentToPeerIds.get(0));
    }

    @Test
    void testCheckAndSendReminders_AllUsersGetReminders() throws Exception {
        long peerId2 = TEST_PEER_ID + 1;
        long peerId3 = TEST_PEER_ID + 2;
        repository.save(new UserProgress(peerId2));
        repository.save(new UserProgress(peerId3));

        saveSchedule(TEST_PEER_ID, "19:00", "MONDAY", null);
        saveSchedule(peerId2, "19:00", "MONDAY", null);
        saveSchedule(peerId3, "19:00", "MONDAY", null);

        scheduler(MONDAY_19_00).tick();

        assertEquals(3, testPlatform.sentMessages.size());
        assertTrue(testPlatform.sentToPeerIds.contains(TEST_PEER_ID));
        assertTrue(testPlatform.sentToPeerIds.contains(peerId2));
        assertTrue(testPlatform.sentToPeerIds.contains(peerId3));
    }

    // ==================== УСТОЙЧИВОСТЬ К ОШИБКАМ ====================

    @Test
    void testCheckAndSendReminders_ContinuesOnError() throws Exception {
        long peerId2 = TEST_PEER_ID + 1;
        repository.save(new UserProgress(peerId2));

        // У первого — валидное расписание, у второго — битый JSON
        saveSchedule(TEST_PEER_ID, "19:00", "MONDAY", null);
        repository.saveScheduleSettings(peerId2, "{invalid json}");

        scheduler(MONDAY_19_00).tick();

        // Первый пользователь получил сообщение, несмотря на ошибку у второго
        assertEquals(1, testPlatform.sentMessages.size());
        assertEquals(TEST_PEER_ID, testPlatform.sentToPeerIds.get(0));
    }
}
