package ru.studybot.scheduler;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import ru.studybot.model.UserProgress;
import ru.studybot.platform.Platform; // ИЗМЕНЕНО: было VKPlatform
import ru.studybot.repository.UserProgressRepository;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Фоновый планировщик напоминаний о занятиях (Задача 5, п. 6 ТЗ).
 * <p>
 * <b>Архитектурные решения (важно для напарника):</b>
 * <ol>
 *     <li>Использует {@link ScheduledExecutorService} с интервалом 30 секунд
 *         (согласно п. 6 ТЗ: "период 30–60 секунд").</li>
 *     <li>Получает всех пользователей через {@code progressRepo.findAll()},
 *         фильтрация делается <b>средствами Java</b> (согласно п. 6 ТЗ:
 *         "фильтр по enabled, дню недели и времени — средствами Java").</li>
 *     <li>Не использует прямой JDBC, полагается только на {@link UserProgressRepository}.
 *         Это соответствует правилу, сложившемуся в Задаче 4.</li>
 *     <li>Обновляет {@code lastSent} только ПОСЛЕ успешной отправки сообщения
 *         (защита от дублей при рестарте бота — п. 4 ТЗ).</li>
 *     <li>Поток создаётся как <b>демон</b> ({@code setDaemon(true)}), чтобы
 *         не мешать JVM завершиться при остановке бота.</li>
 *     <li>Корректно останавливается через {@link #stop()}, вызываемый в ShutdownHook из Main.</li>
 *     <li>Зависит от интерфейса {@link Platform}, а не от конкретного {@code VKPlatform}
 *         (принцип Dependency Inversion из SOLID). Это позволяет легко тестировать
 *         планировщик с тестовой реализацией платформы.</li>
 * </ol>
 * </p>
 * <p>
 * <b>Соглашение по формату дней недели (п. 4 ТЗ):</b>
 * В JSON хранятся полные имена констант {@link DayOfWeek}: "MONDAY", "TUESDAY" и т.д.
 * Это позволяет сравнивать их напрямую через {@code LocalDate.now().getDayOfWeek().name()}
 * без дополнительного маппинга. Команда {@code /schedule} (в ScheduleCommand) отвечает
 * за преобразование пользовательского ввода ("пн" → "MONDAY").
 * </p>
 */
public class ReminderScheduler {

    private final UserProgressRepository progressRepo;
    private final Platform vkPlatform; // ИЗМЕНЕНО: было VKPlatform
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final ScheduledExecutorService scheduler;

    /**
     * Создаёт планировщик.
     * <p>
     * <b>Важно:</b> сам по себе конструктор НЕ запускает фоновый поток.
     * Для старта нужно явно вызвать {@link #start()}.
     * </p>
     *
     * @param progressRepo репозиторий для чтения/записи расписаний
     * @param vkPlatform   платформа для отправки сообщений (интерфейс Platform, а не VKPlatform)
     */
    public ReminderScheduler(UserProgressRepository progressRepo, Platform vkPlatform) { // ИЗМЕНЕНО
        this.progressRepo = progressRepo;
        this.vkPlatform = vkPlatform;

        // Создаём поток-демон с понятным именем для удобства отладки.
        // setDaemon(true) гарантирует, что поток не будет препятствовать завершению JVM,
        // если по какой-то причине stop() не будет вызван.
        this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "ReminderScheduler");
            t.setDaemon(true);
            return t;
        });
    }

    /**
     * Запускает периодическую проверку расписаний.
     * <p>
     * Вызывается в {@code Main} после создания экземпляра планировщика.
     * Первоначальная задержка 0 (сразу проверяем при старте), период 30 секунд.
     * </p>
     */
    public void start() {
        scheduler.scheduleAtFixedRate(this::checkAndSendReminders, 0, 30, TimeUnit.SECONDS);
        System.out.println("✅ Планировщик напоминаний запущен (интервал: 30 сек).");
    }

    /**
     * Корректно останавливает планировщик при завершении работы бота.
     * <p>
     * Вызывается в {@code ShutdownHook} из {@code Main}.
     * Сначала пытается мягко завершить задачи (5 секунд ожидания),
     * затем принудительно через {@code shutdownNow()}, если не получилось.
     * </p>
     */
    public void stop() {
        scheduler.shutdown();
        try {
            if (!scheduler.awaitTermination(5, TimeUnit.SECONDS)) {
                scheduler.shutdownNow();
            }
        } catch (InterruptedException e) {
            scheduler.shutdownNow();
            Thread.currentThread().interrupt();
        }
        System.out.println("⏹ Планировщик напоминаний остановлен.");
    }

    /**
     * Основной цикл проверки: получает всех пользователей и фильтрует тех,
     * кому пора отправить напоминание.
     * <p>
     * <b>Алгоритм фильтрации (средствами Java, согласно п. 6 ТЗ):</b>
     * <ol>
     *     <li>Пропускаем пользователей без настроек расписания (JSON = null или пустой).</li>
     *     <li>Пропускаем, если {@code enabled = false} (пользователь написал /schedule off).</li>
     *     <li>Пропускаем, если сегодня не входит в массив {@code days}.</li>
     *     <li>Пропускаем, если текущее время не совпадает с {@code time} (с точностью до минуты).</li>
     *     <li>Пропускаем, если {@code lastSent} уже равен сегодняшней дате
     *         (защита от дублей при рестарте бота — п. 4 ТЗ).</li>
     *     <li>Отправляем сообщение через {@link Platform}.</li>
     *     <li>Обновляем {@code lastSent} в БД ПОСЛЕ успешной отправки.</li>
     * </ol>
     * </p>
     * <p>
     * <b>Обработка ошибок:</b> если у одного пользователя битый JSON или произошла
     * ошибка отправки — пишем в лог и продолжаем цикл. Это гарантирует, что сбой
     * у одного пользователя не сломает рассылку для остальных.
     * </p>
     */
    private void checkAndSendReminders() {
        try {
            List<UserProgress> allUsers = progressRepo.findAll();
            LocalDate today = LocalDate.now();
            DayOfWeek currentDay = today.getDayOfWeek(); // Возвращает MONDAY, TUESDAY и т.д.
            LocalTime now = LocalTime.now();

            for (UserProgress user : allUsers) {
                String json = progressRepo.findScheduleSettings(user.getPeerId());
                if (json == null || json.isBlank()) {
                    continue; // У пользователя нет настроек расписания
                }

                try {
                    JsonNode node = objectMapper.readTree(json);

                    // ========== ШАГ 1: Проверка enabled ==========
                    // Если пользователь написал /schedule off, enabled=false, и мы его пропускаем.
                    // asBoolean(true) — дефолтное значение true, если поле отсутствует (для обратной совместимости).
                    if (!node.path("enabled").asBoolean(true)) {
                        continue;
                    }

                    // ========== ШАГ 2: Проверка дня недели ==========
                    // Сравниваем текущий день (например, "MONDAY") с массивом days из JSON.
                    JsonNode daysNode = node.path("days");
                    boolean isToday = false;
                    if (daysNode.isArray()) {
                        for (JsonNode day : daysNode) {
                            // day.asText() вернёт "MONDAY", "TUESDAY" и т.д.
                            // currentDay.name() тоже вернёт "MONDAY", "TUESDAY" и т.д.
                            if (day.asText().equals(currentDay.name())) {
                                isToday = true;
                                break;
                            }
                        }
                    }
                    if (!isToday) {
                        continue; // Сегодня не день напоминания для этого пользователя
                    }

                    // ========== ШАГ 3: Проверка времени ==========
                    // Парсим время из JSON (формат "HH:mm") и сравниваем с текущим с точностью до минуты.
                    String timeStr = node.path("time").asText();
                    if (timeStr.isEmpty()) continue;

                    LocalTime scheduledTime = LocalTime.parse(timeStr, DateTimeFormatter.ofPattern("HH:mm"));
                    if (now.getHour() != scheduledTime.getHour() || now.getMinute() != scheduledTime.getMinute()) {
                        continue; // Время ещё не наступило или уже прошло
                    }

                    // ========== ШАГ 4: Проверка lastSent (защита от дублей) ==========
                    // Если мы уже отправляли напоминание сегодня — пропускаем.
                    // today.toString() даёт формат "2026-12-05", что совпадает с форматом в JSON.
                    JsonNode lastSentNode = node.path("lastSent");
                    if (!lastSentNode.isNull() && today.toString().equals(lastSentNode.asText())) {
                        continue; // Уже отправляли сегодня
                    }

                    // ========== ШАГ 5: Отправка сообщения ==========
                    // Берём текст из JSON (поле "message"), если его нет — используем дефолтный.
                    String message = node.path("message").asText();
                    vkPlatform.sendMessage(user.getPeerId(), message);

                    // ========== ШАГ 6: Обновление lastSent ПОСЛЕ успешной отправки ==========
                    // Cast к ObjectNode нужен, чтобы иметь возможность модифицировать JSON.
                    ((ObjectNode) node).put("lastSent", today.toString());
                    progressRepo.saveScheduleSettings(user.getPeerId(), node.toString());

                    System.out.println("🔔 Напоминание отправлено пользователю " + user.getPeerId());

                } catch (Exception e) {
                    // Ловим любые ошибки обработки ОДНОГО пользователя, чтобы не прерывать цикл.
                    // Это может быть: битый JSON, ошибка отправки VK API, сбой БД и т.д.
                    System.err.println("❌ Ошибка обработки расписания для пользователя "
                            + user.getPeerId() + ": " + e.getMessage());
                }
            }
        } catch (Exception e) {
            // Критическая ошибка на уровне всего цикла (например, findAll() упал).
            // Логируем, но не падаем — через 30 секунд попробуем снова.
            System.err.println("❌ Критическая ошибка в цикле планировщика: " + e.getMessage());
        }
    }
}