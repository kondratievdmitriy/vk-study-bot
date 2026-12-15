package ru.studybot.command;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ru.studybot.repository.UserProgressRepository;
import ru.studybot.repository.impl.InMemoryUserProgressRepository;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Модульные тесты для команды {@link ScheduleCommand} (Задача 5, п. 7 ТЗ).
 * <p>
 * <b>Архитектурное решение:</b> вместо Mockito используется реальный
 * {@link InMemoryUserProgressRepository}. Это делает тесты проще, быстрее
 * и честнее — мы проверяем команду в связке с реальным репозиторием,
 * а не с его симуляцией.
 * </p>
 * <p>
 * Проверяют:
 * <ul>
 *     <li>Разбор аргументов команды (время, дни, off/on, ошибки).</li>
 *     <li>Сборку и валидацию JSON расписания.</li>
 *     <li>Валидацию диапазона времени (08:00–22:00 согласно п. 6 ТЗ).</li>
 *     <li>Корректную обработку невалидных дней недели.</li>
 *     <li>Переключение напоминаний через on/off без потери настроек.</li>
 * </ul>
 * </p>
 * <p>
 * <b>ФИКС интеграции:</b> в выводе команды дни показываются по-русски
 * («пн», «ср») — это осознанное поведение ScheduleCommand (перевод
 * DayOfWeek-констант для пользователя). Английские имена (MONDAY, WEDNESDAY)
 * живут только в JSON в репозитории — их проверяем там же.
 * Прежние ожидания result.contains("MONDAY") конфликтовали с этим
 * поведением и падали при слиянии.
 * </p>
 */
class ScheduleCommandTest {

    /**
     * Тестовый peerId из безопасного диапазона (согласно конвенции TEST_PEER_ID_BASE из ТЗ).
     */
    private static final long TEST_PEER_ID = 900_000_001L;

    private UserProgressRepository repository;
    private ScheduleCommand command;

    @BeforeEach
    void setUp() {
        // Используем реальный in-memory репозиторий — чисто, быстро, без моков
        repository = new InMemoryUserProgressRepository();
        command = new ScheduleCommand(repository);
    }

    // ==================== ТЕСТЫ ПОКАЗА РАСПИСАНИЯ ====================

    @Test
    void testExecute_ShowSchedule_WhenNotSet() {
        String result = command.execute(new MessageContext(TEST_PEER_ID, "", null));
        assertEquals("Расписание не задано. Используйте: /schedule 19:00 пн,ср,пт", result);
    }

    @Test
    void testExecute_ShowSchedule_AfterSave() {
        // Сначала сохраняем
        command.execute(new MessageContext(TEST_PEER_ID, "19:00 пн,ср", null));

        // Затем смотрим
        String result = command.execute(new MessageContext(TEST_PEER_ID, "", null));

        assertTrue(result.contains("✅ Включено"));
        assertTrue(result.contains("19:00"));
        // В выводе команды дни на русском (поведение ScheduleCommand)
        assertTrue(result.contains("пн"));
        assertTrue(result.contains("ср"));
        // А в JSON репозитория — канонические константы DayOfWeek
        String savedJson = repository.findScheduleSettings(TEST_PEER_ID);
        assertTrue(savedJson.contains("MONDAY"));
        assertTrue(savedJson.contains("WEDNESDAY"));
    }

    // ==================== ТЕСТЫ СОХРАНЕНИЯ РАСПИСАНИЯ ====================

    @Test
    void testExecute_ParseAndSave_ValidInput() {
        String result = command.execute(new MessageContext(TEST_PEER_ID, "19:00 пн,ср", null));

        assertTrue(result.contains("Расписание сохранено!"));
        assertTrue(result.contains("19:00"));
        // Вывод — по-русски; JSON — константами DayOfWeek
        assertTrue(result.contains("пн"));
        assertTrue(result.contains("ср"));

        // Проверяем, что JSON реально сохранился в репозитории
        String savedJson = repository.findScheduleSettings(TEST_PEER_ID);
        assertNotNull(savedJson);
        assertTrue(savedJson.contains("\"enabled\":true"));
        assertTrue(savedJson.contains("\"time\":\"19:00\""));
        assertTrue(savedJson.contains("\"MONDAY\""));
        assertTrue(savedJson.contains("\"WEDNESDAY\""));
    }

    @Test
    void testExecute_ParseAndSave_FullWeekDays() {
        String result = command.execute(new MessageContext(TEST_PEER_ID,
                "10:00 понедельник,вторник,среда,четверг,пятница,суббота,воскресенье", null));

        assertTrue(result.contains("Расписание сохранено!"));

        String savedJson = repository.findScheduleSettings(TEST_PEER_ID);
        assertTrue(savedJson.contains("\"MONDAY\""));
        assertTrue(savedJson.contains("\"SUNDAY\""));
    }

    // ==================== ТЕСТЫ ВАЛИДАЦИИ ВРЕМЕНИ ====================

    @Test
    void testExecute_ParseAndSave_InvalidTimeRange_Before8() {
        String result = command.execute(new MessageContext(TEST_PEER_ID, "07:30 пн", null));
        assertEquals("Время должно быть в диапазоне от 08:00 до 22:00.", result);
        assertNull(repository.findScheduleSettings(TEST_PEER_ID));
    }

    @Test
    void testExecute_ParseAndSave_InvalidTimeRange_After22() {
        String result = command.execute(new MessageContext(TEST_PEER_ID, "23:00 пн", null));
        assertEquals("Время должно быть в диапазоне от 08:00 до 22:00.", result);
        assertNull(repository.findScheduleSettings(TEST_PEER_ID));
    }

    @Test
    void testExecute_ParseAndSave_InvalidTimeFormat() {
        String result = command.execute(new MessageContext(TEST_PEER_ID, "25:00 пн", null));
        assertEquals("Неверный формат времени. Используйте ЧЧ:ММ (например, 19:00).", result);
        assertNull(repository.findScheduleSettings(TEST_PEER_ID));
    }

    @Test
    void testExecute_ParseAndSave_BoundaryTime_08_00() {
        String result = command.execute(new MessageContext(TEST_PEER_ID, "08:00 пн", null));
        assertTrue(result.contains("Расписание сохранено!"));
        assertTrue(repository.findScheduleSettings(TEST_PEER_ID).contains("\"time\":\"08:00\""));
    }

    @Test
    void testExecute_ParseAndSave_BoundaryTime_22_00() {
        String result = command.execute(new MessageContext(TEST_PEER_ID, "22:00 пн", null));
        assertTrue(result.contains("Расписание сохранено!"));
        assertTrue(repository.findScheduleSettings(TEST_PEER_ID).contains("\"time\":\"22:00\""));
    }

    // ==================== ТЕСТЫ ВАЛИДАЦИИ ДНЕЙ ====================

    @Test
    void testExecute_ParseAndSave_InvalidDay() {
        String result = command.execute(new MessageContext(TEST_PEER_ID, "19:00 пн,январь", null));
        assertTrue(result.contains("Неверный формат дня недели"));
        assertTrue(result.contains("январь"));
        assertNull(repository.findScheduleSettings(TEST_PEER_ID));
    }

    @Test
    void testExecute_ParseAndSave_NoArguments() {
        String result = command.execute(new MessageContext(TEST_PEER_ID, "19:00", null));
        assertEquals("Неверный формат. Используйте: /schedule 19:00 пн,ср,пт", result);
        assertNull(repository.findScheduleSettings(TEST_PEER_ID));
    }

    // ==================== ТЕСТЫ ON/OFF ====================

    @Test
    void testExecute_ToggleOff() {
        // Сначала сохраняем
        command.execute(new MessageContext(TEST_PEER_ID, "19:00 пн", null));

        // Выключаем
        String result = command.execute(new MessageContext(TEST_PEER_ID, "off", null));
        assertEquals("Напоминания выключены.", result);

        // Проверяем, что JSON обновлён
        String savedJson = repository.findScheduleSettings(TEST_PEER_ID);
        assertTrue(savedJson.contains("\"enabled\":false"));
        // Но время и дни сохранились!
        assertTrue(savedJson.contains("\"time\":\"19:00\""));
        assertTrue(savedJson.contains("\"MONDAY\""));
    }

    @Test
    void testExecute_ToggleOn() {
        // Сохраняем и выключаем
        command.execute(new MessageContext(TEST_PEER_ID, "19:00 пн", null));
        command.execute(new MessageContext(TEST_PEER_ID, "off", null));

        // Включаем обратно
        String result = command.execute(new MessageContext(TEST_PEER_ID, "on", null));
        assertEquals("Напоминания включены!", result);

        String savedJson = repository.findScheduleSettings(TEST_PEER_ID);
        assertTrue(savedJson.contains("\"enabled\":true"));
    }

    @Test
    void testExecute_ToggleOff_WhenNotSet() {
        String result = command.execute(new MessageContext(TEST_PEER_ID, "off", null));
        assertEquals("Сначала задайте расписание командой /schedule 19:00 пн,ср", result);
        assertNull(repository.findScheduleSettings(TEST_PEER_ID));
    }

    @Test
    void testExecute_Toggle_CaseInsensitive() {
        command.execute(new MessageContext(TEST_PEER_ID, "19:00 пн", null));

        // Проверяем регистронезависимость
        String result1 = command.execute(new MessageContext(TEST_PEER_ID, "OFF", null));
        assertEquals("Напоминания выключены.", result1);

        String result2 = command.execute(new MessageContext(TEST_PEER_ID, "On", null));
        assertEquals("Напоминания включены!", result2);
    }

    // ==================== ТЕСТЫ ПЕРЕЗАПИСИ ====================

    @Test
    void testExecute_OverwritesPreviousSchedule() {
        // Первое расписание
        command.execute(new MessageContext(TEST_PEER_ID, "10:00 пн", null));
        assertTrue(repository.findScheduleSettings(TEST_PEER_ID).contains("\"time\":\"10:00\""));

        // Второе расписание — должно перезаписать
        command.execute(new MessageContext(TEST_PEER_ID, "19:00 вт,ср", null));
        String savedJson = repository.findScheduleSettings(TEST_PEER_ID);

        assertTrue(savedJson.contains("\"time\":\"19:00\""));
        assertTrue(savedJson.contains("\"TUESDAY\""));
        assertTrue(savedJson.contains("\"WEDNESDAY\""));
        assertFalse(savedJson.contains("\"MONDAY\"")); // Старый день исчез
    }
}
