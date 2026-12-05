package ru.studybot.command;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import ru.studybot.repository.UserProgressRepository;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.*;

/**
 * Команда управления расписанием напоминаний (Задача 5).
 * <p>
 * Реализует интерфейс {@link Command}. Вся бизнес-логика валидации и сборки JSON
 * инкапсулирована здесь. Прямой доступ к БД отсутствует, используется только
 * {@link UserProgressRepository}.
 * </p>
 * <p>
 * Формат сохраняемого JSON (согласно п. 4 ТЗ):
 * <pre>
 * {
 *   "enabled": true,
 *   "time": "19:00",
 *   "days": ["MONDAY", "WEDNESDAY"],
 *   "message": "Пора заниматься!",
 *   "lastSent": null
 * }
 * </pre>
 * Дни недели сохраняются как полные имена констант {@link java.time.DayOfWeek}
 * (MONDAY, TUESDAY и т.д.), чтобы планировщик мог сравнивать их с текущим днём недели.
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

    private static final String DEFAULT_REMINDER_MESSAGE = 
            "Пора заниматься! Используйте /learn, чтобы продолжить.";

    public ScheduleCommand(UserProgressRepository repository) {
        this.repository = repository;
    }

    @Override
    public String getName() {
        return "/schedule";
    }

    @Override
    public String getDescription() {
        return "Управление расписанием напоминаний. Формат: /schedule [время дни] | on | off";
    }

    @Override
    public String getDetailedHelp() {
        return "Управление расписанием напоминаний:\n" +
               "  /schedule              - показать текущее расписание\n" +
               "  /schedule 19:00 пн,ср  - задать время (08:00-22:00) и дни\n" +
               "  /schedule off          - выключить напоминания\n" +
               "  /schedule on           - включить напоминания";
    }

    @Override
    public String execute(MessageContext context) {
        // Используем аксессоры Java record (peerId() и args())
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
                    days.add(day.asText());
                }
            }

            String status = enabled ? "✅ Включено" : "⏸ Выключено";
            return String.format("Ваше расписание:\nСтатус: %s\nВремя: %s\nДни: %s", 
                    status, time, String.join(", ", days));
        } catch (Exception e) {
            return "Ошибка чтения расписания. Попробуйте задать его заново.";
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
            return "Ошибка обновления статуса. Попробуйте задать расписание заново.";
        }
    }

    private String parseAndSaveSchedule(long peerId, String args) {
        String[] parts = args.split("\\s+");
        if (parts.length < 2) {
            return "Неверный формат. Используйте: /schedule 19:00 пн,ср,пт";
        }

        String timeStr = parts[0];
        String daysStr = parts[1];

        // 1. Валидация времени (08:00 - 22:00 согласно п. 6 ТЗ)
        LocalTime time;
        try {
            time = LocalTime.parse(timeStr, DateTimeFormatter.ofPattern("HH:mm"));
            if (time.isBefore(LocalTime.of(8, 0)) || time.isAfter(LocalTime.of(22, 0))) {
                return "Время должно быть в диапазоне от 08:00 до 22:00.";
            }
        } catch (DateTimeParseException e) {
            return "Неверный формат времени. Используйте ЧЧ:ММ (например, 19:00).";
        }

        // 2. Валидация дней недели
        String[] dayTokens = daysStr.split(",");
        Set<String> validDays = new LinkedHashSet<>();
        
        for (String token : dayTokens) {
            String mappedDay = DAY_MAPPING.get(token.trim().toLowerCase());
            if (mappedDay == null) {
                return "Неверный формат дня недели: '" + token + "'. Используйте пн, вт, ср, чт, пт, сб, вс.";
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
        rootNode.putNull("lastSent"); // Сбрасываем lastSent при создании/обновлении расписания

        // 4. Сохранение через репозиторий (Upsert)
        repository.saveScheduleSettings(peerId, rootNode.toString());

        return String.format("Расписание сохранено!\nНапоминания будут приходить в %s по дням: %s", 
                timeStr, String.join(", ", validDays));
    }
}