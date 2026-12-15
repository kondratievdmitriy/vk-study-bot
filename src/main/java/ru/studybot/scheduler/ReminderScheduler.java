package ru.studybot.scheduler;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import ru.studybot.model.UserProgress;
import ru.studybot.platform.Platform;
import ru.studybot.repository.UserProgressRepository;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Планировщик напоминаний (Задача 5).
 * <p>
 * Каждые 30 секунд проверяет расписания всех пользователей: включено ли
 * напоминание, совпадает ли день недели и время (до минуты), не было ли
 * уже отправлено сегодня. Фильтрация «кому пора» — средствами Java (п. 6 ТЗ).
 * </p>
 * <p>
 * ФИКС (техдолг по замечанию преподавателя): «сейчас» берётся не из системных
 * часов, а из инъецированного {@link Clock}. В {@code Main} передаётся
 * {@code Clock.systemDefaultZone()}, в тестах — {@code Clock.fixed(...)},
 * что позволяет детерминированно проверять день и время напоминания
 * без ожидания в реальном времени.
 * </p>
 * <p>
 * Ошибка обработки одного пользователя (битый JSON, сбой отправки)
 * не прерывает цикл для остальных.
 * </p>
 */
public class ReminderScheduler {
    private static final Logger LOG = Logger.getLogger(ReminderScheduler.class.getName());

    /** Формат времени в JSON — тот же, что хранит ScheduleCommand (HH:mm). */
    private static final DateTimeFormatter TIME_STORE = DateTimeFormatter.ofPattern("HH:mm");

    /** Сообщение по умолчанию, если в JSON не заполнено поле message. */
    private static final String DEFAULT_MESSAGE = "Пора заниматься!";

    private final UserProgressRepository repository;
    private final Platform platform;
    private final Clock clock;
    private final ObjectMapper mapper = new ObjectMapper();

    private ScheduledExecutorService executor;

    public ReminderScheduler(UserProgressRepository repository, Platform platform, Clock clock) {
        this.repository = repository;
        this.platform = platform;
        this.clock = clock;
    }

    /** Запускает фоновый поток-демон: тик каждые 30 секунд. */
    public void start() {
        executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "ReminderScheduler");
            t.setDaemon(true);
            return t;
        });
        executor.scheduleAtFixedRate(this::tick, 0, 30, TimeUnit.SECONDS);
        LOG.info("ReminderScheduler запущен: проверка расписаний каждые 30 секунд");
    }

    /** Корректная остановка из ShutdownHook в Main. */
    public void stop() {
        if (executor != null) {
            executor.shutdownNow();
            LOG.info("ReminderScheduler остановлен");
        }
    }

    /** Один проход проверки всех пользователей. */
    public void tick() {
        try {
            for (UserProgress user : repository.findAll()) {
                try {
                    checkAndRemind(user.getPeerId());
                } catch (Exception e) {
                    // Битый JSON или сбой одного пользователя не роняет остальных
                    LOG.log(Level.WARNING, "Ошибка обработки напоминания для " + user.getPeerId(), e);
                }
            }
        } catch (Exception e) {
            LOG.log(Level.WARNING, "Ошибка тика планировщика напоминаний", e);
        }
    }

    private void checkAndRemind(long peerId) throws Exception {
        String json = repository.findScheduleSettings(peerId);
        if (json == null || json.isBlank()) {
            return; // расписание не задано
        }

        JsonNode node = mapper.readTree(json);

        if (!node.path("enabled").asBoolean(false)) {
            return; // напоминания выключены
        }

        // День недели: сравниваем с LocalDate.now(clock), а не с системными часами
        String today = LocalDate.now(clock).getDayOfWeek().name();
        boolean todayScheduled = false;
        for (JsonNode day : node.path("days")) {
            if (today.equals(day.asText())) {
                todayScheduled = true;
                break;
            }
        }
        if (!todayScheduled) {
            return;
        }

        // Время до минуты: строка из JSON против «сейчас» из Clock
        String nowTime = LocalTime.now(clock).truncatedTo(ChronoUnit.MINUTES).format(TIME_STORE);
        if (!nowTime.equals(node.path("time").asText())) {
            return;
        }

        // Защита от дублей: не отправлять, если сегодня уже отправляли
        String todayStr = LocalDate.now(clock).toString(); // ISO-8601: 2026-12-09
        if (todayStr.equals(textOrNull(node.path("lastSent")))) {
            return;
        }

        platform.sendMessage(peerId, textOrDefault(node.path("message"), DEFAULT_MESSAGE));

        // lastSent обновляем ПОСЛЕ отправки — защита от повтора при перезапуске бота
        ((ObjectNode) node).put("lastSent", todayStr);
        repository.saveScheduleSettings(peerId, node.toString());
    }

    /** Значение узла как строка или null (asText(default) в Джексоне deprecated). */
    private static String textOrNull(JsonNode node) {
        return (node.isMissingNode() || node.isNull()) ? null : node.asText();
    }

    /** Значение узла как строка или значение по умолчанию. */
    private static String textOrDefault(JsonNode node, String def) {
        return (node.isMissingNode() || node.isNull()) ? def : node.asText();
    }
}
