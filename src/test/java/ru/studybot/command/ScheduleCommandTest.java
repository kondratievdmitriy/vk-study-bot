package ru.studybot.command;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ru.studybot.model.UserProgress;
import ru.studybot.repository.UserProgressRepository;
import ru.studybot.repository.impl.InMemoryUserProgressRepository;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Модульные тесты команды /schedule (задача 5).
 * <p>
 * Проверяются: регрессия на имя команды без слеша (дефект P0: Bot срезает
 * «/» до поиска в реестре, и имя со слешем делало команду недостижимой),
 * валидация времени (формат и окно 08:00–22:00), валидация дней недели,
 * дни через запятую и через пробел (регрессия на молчаливую потерю дней),
 * дедупликация дней, полные названия дней, подкоманды off/on (включая
 * регистронезависимость), сброс lastSent при перезаписи расписания,
 * независимость расписания от прогресса пользователя.
 * </p>
 * <p>
 * Репозиторий — реальный InMemoryUserProgressRepository: проверяется
 * именно контракт сохранения настроек, без моков.
 * </p>
 */
class ScheduleCommandTest {

    private static final long PEER_ID = 400L;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private ScheduleCommand command;
    private UserProgressRepository repo;

    @BeforeEach
    void setUp() {
        repo = new InMemoryUserProgressRepository();
        command = new ScheduleCommand(repo);
    }

    private String execute(String args) {
        return command.execute(new MessageContext(PEER_ID, args, List.of()));
    }

    private JsonNode savedJson() throws Exception {
        String json = repo.findScheduleSettings(PEER_ID);
        assertNotNull(json, "Расписание должно быть сохранено в репозитории");
        return MAPPER.readTree(json);
    }

    // ==================== РЕГРЕССИЯ НА ИМЯ КОМАНДЫ ====================

    /** Регрессия P0: имя без слеша. Bot срезает «/» до поиска в реестре —
     *  имя «/schedule» делало команду недостижимой, а в /help показывало «//schedule». */
    @Test
    void nameIsScheduleWithoutSlash() {
        assertEquals("schedule", command.getName());
    }

    /** Описание не пустое — оно попадает в сводный список /help. */
    @Test
    void descriptionIsNotEmpty() {
        assertFalse(command.getDescription().isBlank());
    }

    // ==================== СОХРАНЕНИЕ РАСПИСАНИЯ ====================

    /** Корректное сохранение: все пять полей JSON соответствуют формату задачи 5. */
    @Test
    void setTimeAndDaysSavesValidJson() throws Exception {
        String result = execute("19:00 пн,ср");
        assertTrue(result.contains("Расписание сохранено"));

        JsonNode node = savedJson();
        assertTrue(node.path("enabled").asBoolean(), "enabled должен быть true");
        assertEquals("19:00", node.path("time").asText());
        assertEquals("MONDAY", node.path("days").get(0).asText());
        assertEquals("WEDNESDAY", node.path("days").get(1).asText());
        assertEquals(2, node.path("days").size());
        assertFalse(node.path("message").asText().isBlank(), "message должен быть заполнен");
        assertTrue(node.path("lastSent").isNull(), "lastSent при установке сбрасывается");
    }

    // ==================== ВАЛИДАЦИЯ ВРЕМЕНИ ====================

    /** 07:59 — до окна 08:00, отвергается. */
    @Test
    void timeBeforeWindowRejected() {
        String result = execute("07:59 пн");
        assertTrue(result.contains("08:00"));
        assertNull(repo.findScheduleSettings(PEER_ID), "при отказе ничего не сохраняется");
    }

    /** 22:01 — после окна 22:00, отвергается. */
    @Test
    void timeAfterWindowRejected() {
        String result = execute("22:01 пн");
        assertTrue(result.contains("22:00"));
        assertNull(repo.findScheduleSettings(PEER_ID));
    }

    /** Границы окна 08:00 и 22:00 включительно — допустимы. */
    @Test
    void timeBoundariesAccepted() {
        assertTrue(execute("08:00 пн").contains("Расписание сохранено"));
        assertTrue(execute("22:00 вт").contains("Расписание сохранено"));
    }

    /** Невалидный формат времени (25:00, «завтра») — понятная ошибка без исключений. */
    @Test
    void invalidTimeFormatRejected() {
        assertTrue(execute("25:00 пн").contains("Неверный формат времени"));
        assertTrue(execute("abc пн").contains("Неверный формат времени"));
        assertNull(repo.findScheduleSettings(PEER_ID));
    }

    // ==================== ВАЛИДАЦИЯ ДНЕЙ ====================

    /** Неизвестный день — внятная ошибка, ничего не сохраняется. */
    @Test
    void invalidDayRejected() {
        String result = execute("19:00 понедельник,пятниза");
        assertTrue(result.contains("Неверный формат дня недели"));
        assertNull(repo.findScheduleSettings(PEER_ID));
    }

    /** Только время без дней — ошибка формата. */
    @Test
    void timeWithoutDaysRejected() {
        assertTrue(execute("19:00").contains("Неверный формат"));
        assertNull(repo.findScheduleSettings(PEER_ID));
    }

    /** Регрессия: дни через пробел раньше молча терялись («пн ср» сохранял
     *  только «пн»). Теперь все токены после времени склеиваются. */
    @Test
    void daysSeparatedBySpacesAccepted() throws Exception {
        assertTrue(execute("19:00 пн ср").contains("Расписание сохранено"));
        JsonNode node = savedJson();
        assertEquals(2, node.path("days").size(), "оба дня должны сохраниться");
        assertEquals("MONDAY", node.path("days").get(0).asText());
        assertEquals("WEDNESDAY", node.path("days").get(1).asText());
    }

    /** Полные названия дней («понедельник») работают так же, как сокращения. */
    @Test
    void fullDayNamesAccepted() throws Exception {
        assertTrue(execute("19:00 понедельник пятница").contains("Расписание сохранено"));
        JsonNode node = savedJson();
        assertEquals("MONDAY", node.path("days").get(0).asText());
        assertEquals("FRIDAY", node.path("days").get(1).asText());
    }

    /** Дубликаты дней («пн пн понедельник») сворачиваются в один MONDAY. */
    @Test
    void duplicateDaysDeduplicated() throws Exception {
        assertTrue(execute("19:00 пн пн понедельник").contains("Расписание сохранено"));
        assertEquals(1, savedJson().path("days").size());
    }

    // ==================== ПОДКОМАНДЫ OFF/ON ====================

    /** off без заданного расписания — подсказка, а не падение. */
    @Test
    void offWithoutScheduleReturnsHint() {
        assertTrue(execute("off").contains("Сначала задайте расписание"));
    }

    /** off сохраняет настройки и меняет только enabled; ON (регистронезависимо)
     *  возвращает напоминания с теми же временем и днями. */
    @Test
    void offPreservesSettingsAndOnRestores() throws Exception {
        execute("19:00 пн,ср");
        assertTrue(execute("off").contains("выключены"));

        JsonNode off = savedJson();
        assertFalse(off.path("enabled").asBoolean(), "enabled должен стать false");
        assertEquals("19:00", off.path("time").asText(), "время должно сохраниться");
        assertEquals(2, off.path("days").size(), "дни должны сохраниться");

        assertTrue(execute("ON").contains("включены"), "on работает независимо от регистра");
        assertTrue(savedJson().path("enabled").asBoolean());
    }

    // ==================== СБРОС lastSent И НЕЗАВИСИМОСТЬ ====================

    /** Перезапись расписания сбрасывает lastSent: после смены настроек
     *  напоминание в тот же день может прийти по новому времени. */
    @Test
    void overwriteResetsLastSent() throws Exception {
        execute("19:00 пн");

        // Симулируем «сегодня уже отправляли»: ставим lastSent в JSON
        JsonNode node = savedJson();
        ((com.fasterxml.jackson.databind.node.ObjectNode) node).put("lastSent", "2026-12-05");
        repo.saveScheduleSettings(PEER_ID, node.toString());
        assertFalse(savedJson().path("lastSent").isNull());

        // Перезаписываем расписание — lastSent обязан сброситься
        execute("20:30 вт");
        JsonNode updated = savedJson();
        assertTrue(updated.path("lastSent").isNull(), "lastSent должен сброситься");
        assertEquals("20:30", updated.path("time").asText());
    }

    /** Сохранение расписания не затирает прогресс пользователя
     *  (модульный аналог Pg-теста DoesNotOverwriteOtherFields). */
    @Test
    void scheduleDoesNotOverwriteProgress() {
        UserProgress progress = new UserProgress(PEER_ID);
        progress.setBookId("book_1");
        progress.setCurrentLessonNumber(3);
        progress.setStatus(UserProgress.Status.STUDYING);
        repo.save(progress);

        execute("19:00 пн");

        UserProgress restored = repo.findByPeerId(PEER_ID);
        assertEquals("book_1", restored.getBookId(), "книга затёрта расписанием");
        assertEquals(3, restored.getCurrentLessonNumber(), "урок затёрт расписанием");
        assertEquals(UserProgress.Status.STUDYING, restored.getStatus());
    }

    // ==================== ПРОСМОТР РАСПИСАНИЯ ====================

    /** Просмотр до настройки — подсказка с примером. */
    @Test
    void showScheduleWhenNotSetReturnsHint() {
        String result = execute("");
        assertTrue(result.contains("Расписание не задано"));
        assertTrue(result.contains("/schedule 19:00 пн,ср,пт"));
    }

    /** Просмотр после настройки: статус, время, дни — дни на русском,
     *  а не константами MONDAY/WEDNESDAY. */
    @Test
    void showScheduleDisplaysRussianDays() throws Exception {
        execute("19:00 пн,ср");
        String result = execute("");
        assertTrue(result.contains("✅ Включено"));
        assertTrue(result.contains("19:00"));
        assertTrue(result.contains("пн"), "день должен показываться по-русски");
        assertTrue(result.contains("ср"));
        assertFalse(result.contains("MONDAY"),
                "константы DayOfWeek не должны показываться пользователю");
    }

    /** Просмотр выключенного расписания показывает статус ⏸, а не «не задано». */
    @Test
    void showScheduleAfterOffShowsDisabledStatus() {
        execute("19:00 пн");
        execute("off");
        String result = execute("");
        assertTrue(result.contains("⏸ Выключено"));
    }
    
    /** Регрессия: время с одной цифрой часа («9:12») принимается
     *  и нормализуется к «09:12» — планировщик читает время строгим HH:mm,
     *  сохранение ненормализованной строки сломало бы разбор в нём. */
    @Test
    void oneDigitHourAcceptedAndNormalized() throws Exception {
        assertTrue(execute("9:12 пн").contains("Расписание сохранено"));
        assertEquals("09:12", savedJson().path("time").asText(),
                "время должно нормализоваться к HH:mm для планировщика");
    }

    /** Минуты — всегда две цифры: «9:1» остаётся ошибкой. */
    @Test
    void oneDigitMinuteStillRejected() {
        assertTrue(execute("9:1 пн").contains("Неверный формат времени"));
    }

}
