package ru.studybot.command;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import ru.studybot.repository.UserProgressRepository;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoField;
import java.util.*;

/**
 * Команда управления расписанием напоминаний (Задача 5).
 * <p>
 * Вся бизнес-логика валидации и сборки JSON инкапсулирована здесь.
 * Прямой доступ к БД отсутствует, используется только {@link UserProgressRepository}.
 * </p>
 * <p>
 * Формат сохраняемого JSON (согласно п. 4 ТЗ):
 * <pre>
 * {
 *   "enabled": true,
 *   "time": "19:00",
 *   "days": ["MONDAY", "WEDNESDAY"],
 *   "message": "Пора заниматься! Используйте /learn, чтобы продолжить.",
 *   "lastSent": null
 * }
 * </pre>
 * Дни недели сохраняются как полные имена констант {@link java.time.DayOfWeek},
 * чтобы планировщик сравнивал их с {@code LocalDate.now().getDayOfWeek().name()} напрямую.
 * </p>
 * <p>
 * ФИКС (имя команды): {@code getName()} возвращает "schedule" без слеша —
 * {@code Bot.processMessage} срезает "/" ДО поиска в реестре, и имя со слешем
 * делало команду недостижимой (в /help она показывалась как "//schedule").
 * </p>
 * <p>
 * ФИКС (разбор дней): дни принимаются и через запятую («пн,ср»), и через
 * пробел («пн ср») — раньше второй вариант молча терял все дни, кроме первого.
 * </p>
 * <p>
 * ФИКС (время с одной цифрой часа): «9:12» принимается и нормализуется
 * к «09:12». ofPattern("HH:mm") требует ровно две цифры, а планировщик
 * разбирает время из JSON тем же строгим шаблоном — сохранённая как есть
 * строка «9:12» сломала бы ему разбор, и напоминания замолчали бы без следов.
 * </p>
 */
public class ScheduleCommand implements Command {

    private final UserProgressRepository repository;
    private final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * Маппинг русских названий дней недели в формат JSON (DayOfWeek).
     * Поддерживаются полные названия ("понедельник") и сокращения ("пн").
     */
    private static final Map<String, String> DAY_MAPPING = Map.ofEntries(
            Map.entry("пн", "MONDAY"), Map.entry("понедельник", "MONDAY"),
            Map.entry("вт", "TUESDAY"), Map.entry("вторник", "TUESDAY"),
            Map.entry("ср", "WEDNESDAY"), Map.entry("среда", "WEDNESDAY"),
            Map.entry("чт", "THURSDAY"), Map.entry("четверг", "THURSDAY"),
            Map.entry("пт", "FRIDAY"), Map.entry("пятница", "FRIDAY"),
            Map.entry("сб", "SATURDAY"), Map.entry("суббота", "SATURDAY"),
            Map.entry("вс", "SUNDAY"), Map.entry("воскресенье", "SUNDAY")
    );

    /**
     * Обратный маппинг для показа пользователю: MONDAY → «пн».
     * <p>
     * Явная таблица, а не поиск по DAY_MAPPING: у каждого дня в DAY_MAPPING
     * два ключа («пн» и «понедельник»), порядок обхода Map.ofEntries
     * не гарантирован — наивный findFirst иногда показывал «понедельник»
     * вместо «пн». Здесь соответствие детерминировано.
     * </p>
     */
    private static final Map<String, String> DAY_TO_RUSSIAN = Map.of(
            "MONDAY", "пн", "TUESDAY", "вт", "WEDNESDAY", "ср",
            "THURSDAY", "чт", "FRIDAY", "пт", "SATURDAY", "сб", "SUNDAY", "вс"
    );

    private static String toRussianDay(String dayConstant) {
        return DAY_TO_RUSSIAN.getOrDefault(dayConstant, dayConstant);
    }

    /** Гибкий разбор времени: час — 1–2 цифры, принимает «9:12» и «09:12».
     *  ofPattern("HH:mm") требует ровно две цифры. */
    private static final DateTimeFormatter TIME_PARSE = new DateTimeFormatterBuilder()
            .appendValue(ChronoField.HOUR_OF_DAY)      // 1–2 цифры: и «9», и «09»
            .appendLiteral(':')
            .appendValue(ChronoField.MINUTE_OF_HOUR, 2)
            .toFormatter();


    /** Строгий формат хранения: планировщик разбирает время из JSON
     *  именно им, поэтому в базу уходит только нормализованная строка. */
    private static final DateTimeFormatter TIME_STORE = DateTimeFormatter.ofPattern("HH:mm");

    private static final String DEFAULT_REMINDER_MESSAGE =
            "Пора заниматься! Используйте /learn, чтобы продолжить.";

    public ScheduleCommand(UserProgressRepository repository) {
        this.repository = repository;
    }

    @Override
    public String getName() {
        return "schedule"; // без слеша: слеш срезается в Bot до поиска в реестре
    }

    @Override
    public String getDescription() {
        return "Управление расписанием напоминаний";
    }

    @Override
    public String getDetailedHelp() {
        return "Управление расписанием напоминаний:\n"
                + "  /schedule              — показать текущее расписание\n"
                + "  /schedule 19:00 пн,ср  — задать время (08:00–22:00) и дни\n"
                + "  /schedule off          — выключить напоминания\n"
                + "  /schedule on           — включить напоминания";
    }

    @Override
    public String execute(MessageContext context) {
        long peerId = context.peerId();
        String args = context.args() != null ? context.args().trim() : "";

        if (args.isEmpty()) {
            return showCurrentSchedule(peerId);
        }

        if (args.equalsIgnoreCase("off")) {
            return toggleSchedule(peerId, false);
        }

        if (args.equalsIgnoreCase("on")) {
            return toggleSchedule(peerId, true);
        }

        return parseAndSaveSchedule(peerId, args);
    }

    private String showCurrentSchedule(long peerId) {
        String json = repository.findScheduleSettings(peerId);

        if (json == null || json.isBlank()) {
            return "Расписание не задано. Используйте: /schedule 19:00 пн,ср,пт";
        }

        try {
            JsonNode node = objectMapper.readTree(json);
            boolean enabled = node.path("enabled").asBoolean(true);
            String time = node.path("time").asText();
            JsonNode daysNode = node.path("days");

            List<String> days = new ArrayList<>();
            if (daysNode.isArray()) {
                for (JsonNode day : daysNode) {
                    days.add(toRussianDay(day.asText()));
                }
            }

            String status = enabled ? "✅ Включено" : "⏸ Выключено";
            return String.format("Ваше расписание:\nСтатус: %s\nВремя: %s\nДни: %s",
                    status, time, String.join(", ", days));
        } catch (Exception e) {
            return "Ошибка чтения расписания. Попробуйте задать его заново: /schedule 19:00 пн,ср";
        }
    }

    private String toggleSchedule(long peerId, boolean enabled) {
        String json = repository.findScheduleSettings(peerId);

        if (json == null || json.isBlank()) {
            return "Сначала задайте расписание командой /schedule 19:00 пн,ср";
        }

        try {
            JsonNode node = objectMapper.readTree(json);
            ((ObjectNode) node).put("enabled", enabled);
            repository.saveScheduleSettings(peerId, node.toString());

            return enabled ? "Напоминания включены!" : "Напоминания выключены.";
        } catch (Exception e) {
            return "Ошибка обновления статуса. Попробуйте задать расписание заново: /schedule 19:00 пн,ср";
        }
    }

    private String parseAndSaveSchedule(long peerId, String args) {
        String[] parts = args.split("\\s+");
        if (parts.length < 2) {
            return "Неверный формат. Используйте: /schedule 19:00 пн,ср,пт";
        }

        String timeStr = parts[0];
        // Дни — всё, что после времени. Поддерживаем «пн,ср» и «пн ср»:
        // остальные токены склеиваются запятыми, «пн ср» → «пн,ср».
        String daysStr = String.join(",", Arrays.copyOfRange(parts, 1, parts.length));

        // 1. Валидация времени (08:00–22:00 согласно п. 6 ТЗ).
        // «9:12» принимается и сразу нормализуется к «09:12»: планировщик
        // читает время из JSON строгим HH:mm, ненормализованная строка
        // сломала бы ему разбор — напоминания замолчали бы без следов.
        try {
            LocalTime time = LocalTime.parse(timeStr, TIME_PARSE);
            if (time.isBefore(LocalTime.of(8, 0)) || time.isAfter(LocalTime.of(22, 0))) {
                return "Время должно быть в диапазоне от 08:00 до 22:00.";
            }
            timeStr = time.format(TIME_STORE);
        } catch (DateTimeParseException e) {
            return "Неверный формат времени. Используйте ЧЧ:ММ (например, 19:00).";
        }

        // 2. Валидация дней недели
        String[] dayTokens = daysStr.split(",");
        Set<String> validDays = new LinkedHashSet<>();

        for (String token : dayTokens) {
            String mappedDay = DAY_MAPPING.get(token.trim().toLowerCase());
            if (mappedDay == null) {
                return "Неверный формат дня недели: '" + token + "'. "
                        + "Используйте пн, вт, ср, чт, пт, сб, вс (через запятую или пробел).";
            }
            validDays.add(mappedDay);
        }

        if (validDays.isEmpty()) {
            return "Укажите хотя бы один день недели.";
        }

        // 3. Сборка JSON (согласно п. 4 ТЗ)
        ObjectNode rootNode = objectMapper.createObjectNode();
        rootNode.put("enabled", true);
        rootNode.put("time", timeStr);

        ArrayNode daysArray = rootNode.putArray("days");
        for (String day : validDays) {
            daysArray.add(day);
        }

        rootNode.put("message", DEFAULT_REMINDER_MESSAGE);
        rootNode.putNull("lastSent"); // сбрасываем lastSent при создании/обновлении расписания

        // 4. Сохранение через репозиторий (upsert)
        repository.saveScheduleSettings(peerId, rootNode.toString());

        List<String> russianDays = new ArrayList<>();
        for (String day : validDays) {
            russianDays.add(toRussianDay(day));
        }
        return String.format("Расписание сохранено!\nНапоминания будут приходить в %s по дням: %s",
                timeStr, String.join(", ", russianDays));
    }
}
