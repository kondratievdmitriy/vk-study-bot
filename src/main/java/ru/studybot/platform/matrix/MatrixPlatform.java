package ru.studybot.platform.matrix;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import ru.studybot.bot.Bot;
import ru.studybot.platform.Platform;

import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Реализация платформы Matrix — Задача 7.1.
 * <p>
 * Бот — обычный аккаунт Matrix. Приём сообщений через /sync long polling
 * (сервер держит запрос до 30 с и отдаёт только новые события), отправка
 * через PUT /rooms/{roomId}/send/m.room.message/{txnId}. Чистый
 * java.net.http, без внешних SDK.
 * </p>
 * <p>
 * СОГЛАСОВАНИЕ ИДЕНТИФИКАТОРОВ: ядро бота и БД работают с числовым peerId
 * (BIGINT vk_id), а идентификаторы комнат Matrix — строки вида
 * «!abc123:matrix.org». Каждой комнате присваивается стабильный числовой
 * аналог: FNV-1a-хеш со старшим диапазоном (>= 2^62), который никогда
 * не пересечётся с реальными VK-id. Соответствие хранится в
 * matrix-rooms.properties — ReminderScheduler может писать пользователю
 * после перезапуска приложения.
 * </p>
 * <p>
 * ОСОБЕННОСТЬ КЛИЕНТОВ ELEMENT: сообщения, начинающиеся с «/», клиенты
 * перехватывают как свои команды. Экранирование — «//help»; часть клиентов
 * снимает экранирование сама, плюс есть команда «/plain». Все варианты
 * нормализует {@link #normalizeCommand(String)}.
 * </p>
 * <p>
 * ВЛОЖЕНИЯ: Matrix отдаёт файл и подпись к нему РАЗНЫМИ событиями
 * (сначала m.file/m.image/..., следом m.text с подписью). Платформа
 * запоминает последний файл комнаты в виде готового URL скачивания;
 * когда приходит текст, URL передаётся в ядро как вложение — так же,
 * как VKPlatform передаёт прямые ссылки на документы. Если подписи не
 * было (файл без /upload), URL остаётся до следующего сообщения в комнате.
 * mxc://-ссылки преобразуются в аутентифицированный эндпоинт
 * _matrix/client/v1/media/download (старый _matrix/media/v3 matrix.org
 * постепенно отключает), токен доступа — параметром запроса, поэтому
 * {@code FileDownloader} скачивает его обычным GET.
 * </p>
 * <p>
 * ВАЖНО: имена полей ответов /sync сверены по структуре Client-Server API.
 * После первой живой проверки сверь с официальной документацией
 * spec.matrix.org — все строки разбора JSON собраны в этом классе.
 * </p>
 */
public class MatrixPlatform implements Platform {
    private static final Logger LOG = Logger.getLogger(MatrixPlatform.class.getName());
    private static final String API_BASE = "https://matrix.org/_matrix/client/v3";

    /** Долгий опрос /sync: сервер держит соединение до 30 с. */
    private static final long SYNC_TIMEOUT_MS = 30000;
    /** Лимит длины сообщения — режем компактнее лимита Matrix (65 536 байт события). */
    private static final int MESSAGE_CHUNK_LIMIT = 4000;
    /** Окно свежести события: старше — считаем историей и не отвечаем. */
    private static final long FRESH_EVENT_WINDOW_MS = 5 * 60 * 1000;
    /** Лимит размера принимаемого файла — защита от случайных огромных вложений. */
    private static final long MAX_FILE_SIZE_BYTES = 20L * 1024 * 1024;

    /** Служебные аккаунты, которым бот не отвечает (welcome-рассылки и т. п.). */
    private static final List<String> SYSTEM_SENDERS = List.of(
            "@server:matrix.org");

    /** Типы событий, несущие вложение-файл. */
    private static final List<String> FILE_MSGTYPES = List.of(
            "m.file", "m.image", "m.video", "m.audio");

    private final String accessToken;
    private final String ownUserId;
    private final Bot bot;
    private final HttpClient http;
    private final ObjectMapper mapper;
    private final Random random = new Random();

    /** next_batch — указатель «до какого события всё прочитано». */
    private String since;

    /** Маппинг: числовой peerId → room id Matrix. */
    private final ConcurrentHashMap<Long, String> roomsById = new ConcurrentHashMap<>();
    private static final Path ROOMS_FILE = Path.of("matrix-rooms.properties");
    private final Object roomsLock = new Object();

    /** Последний файл по комнате: файл и подпись приходят разными событиями. */
    private final ConcurrentHashMap<String, String> lastFileUrlByRoom = new ConcurrentHashMap<>();

    private final ExecutorService messagePool = Executors.newFixedThreadPool(4);

    public MatrixPlatform(String accessToken, String ownUserId, Bot bot) {
        this.accessToken = accessToken;
        this.ownUserId = ownUserId;
        this.bot = bot;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
        this.mapper = new ObjectMapper();
        loadRooms();
    }

    @Override
    public void start() {
        if (accessToken == null || accessToken.isBlank()) {
            LOG.warning("Не задан matrix.access.token — Matrix-платформа не запускается");
            return;
        }
        LOG.info("Matrix /sync запущен. Ожидание сообщений...");
        while (true) {
            try {
                syncOnce();
            } catch (Exception e) {
                LOG.log(Level.WARNING, "Ошибка /sync, повтор с прежним since через 3 с...", e);
                try {
                    Thread.sleep(3000);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return;
                }
                // since не сбрасываем: Matrix переотдаст события за время простоя,
                // как VK переотдаёт с прежним ts — потери сообщений нет.
            }
        }
    }

    /** Один длинный опрос /sync и разбор пришедших сообщений. */
    private void syncOnce() throws Exception {
        StringBuilder url = new StringBuilder(API_BASE)
                .append("/sync?timeout=").append(SYNC_TIMEOUT_MS)
                .append("&access_token=").append(URLEncoder.encode(accessToken, StandardCharsets.UTF_8));
        if (since != null) {
            url.append("&since=").append(URLEncoder.encode(since, StandardCharsets.UTF_8));
        }
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url.toString()))
                .timeout(Duration.ofMillis(SYNC_TIMEOUT_MS + 10000))
                .GET()
                .build();
        HttpResponse<String> response =
                http.send(request, HttpResponse.BodyHandlers.ofString());
        JsonNode root = mapper.readTree(response.body());

        if (root.has("errcode")) {
            throw new IllegalStateException("Matrix /sync вернул ошибку: " + response.body());
        }
        if (root.has("next_batch")) {
            since = root.path("next_batch").asText();
        }

        // Авто-приём приглашений: если бота пригласили в комнату, присоединяемся сами.
        JsonNode invited = root.path("rooms").path("invite");
        Iterator<Map.Entry<String, JsonNode>> inviteIter = invited.fields();
        while (inviteIter.hasNext()) {
            Map.Entry<String, JsonNode> room = inviteIter.next();
            try {
                joinRoom(room.getKey());
            } catch (Exception e) {
                LOG.log(Level.WARNING, "Не удалось присоединиться к приглашённой комнате "
                        + room.getKey(), e);
            }
        }

        // rooms.join — карта «roomId → состояние комнаты» (именно join, не joined:
        // имя секции по спецификации Matrix). Обходим итератором полей.
        JsonNode joined = root.path("rooms").path("join");
        Iterator<Map.Entry<String, JsonNode>> fieldIter = joined.fields();
        while (fieldIter.hasNext()) {
            Map.Entry<String, JsonNode> room = fieldIter.next();
            String roomId = room.getKey();
            for (JsonNode event : room.getValue().path("timeline").path("events")) {
                if (!"m.room.message".equals(event.path("type").asText())) {
                    continue;
                }
                String sender = event.path("sender").asText("");
                if (sender.equals(ownUserId)) {
                    continue; // свои сообщения и эхо не обрабатываем
                }
                if (SYSTEM_SENDERS.contains(sender)) {
                    continue; // служебные рассылки matrix.org не обрабатываем
                }
                String msgtype = event.path("content").path("msgtype").asText();

                // Файл: запоминаем URL скачивания для этой комнаты, ждём подпись
                if (FILE_MSGTYPES.contains(msgtype)) {
                    handleFileEvent(roomId, event);
                    continue;
                }
                if (!"m.text".equals(msgtype)) {
                    continue;
                }
                String text = event.path("content").path("body").asText("");
                if (text.isBlank()) {
                    continue;
                }
                // Сообщения старше 5 минут — история, отданная при первом /sync
                // после перезапуска. Отвечать на них не нужно.
                long eventTs = event.path("origin_server_ts").asLong(0);
                if (eventTs != 0 && System.currentTimeMillis() - eventTs > FRESH_EVENT_WINDOW_MS) {
                    continue;
                }
                text = normalizeCommand(text);

                // К сообщению прикладываем последний файл комнаты, если он есть:
                // подпись «/upload Название» следует за файлом отдельным событием.
                List<String> attachments = new ArrayList<>();
                String pendingFile = lastFileUrlByRoom.remove(roomId);
                if (pendingFile != null) {
                    attachments.add(pendingFile);
                }

                long peerId = peerIdFor(roomId);
                if (roomsById.putIfAbsent(peerId, roomId) == null) {
                    saveRoom(roomId, peerId);
                }
                LOG.info("Получено сообщение из " + roomId + " от " + sender
                        + (attachments.isEmpty() ? "" : " (+файл)") + ": " + text);
                dispatchMessage(peerId, text, attachments);
            }
        }
    }

    /** Извлекает из файлового события mxc-URL и сохраняет готовый URL скачивания. */
    private void handleFileEvent(String roomId, JsonNode event) {
        String mxc = event.path("content").path("url").asText("");
        String url = mediaUrlFromMxc(mxc);
        if (url == null) {
            LOG.warning("Вложение с некорректным mxc-URL пропущено: " + mxc);
            return;
        }
        long size = event.path("content").path("info").path("size").asLong(0);
        if (size > MAX_FILE_SIZE_BYTES) {
            LOG.warning("Вложение слишком большое (" + size + " байт), лимит "
                    + MAX_FILE_SIZE_BYTES + " — файл пропущен");
            return;
        }
        String authenticated = url
                + "?access_token=" + URLEncoder.encode(accessToken, StandardCharsets.UTF_8);
        lastFileUrlByRoom.put(roomId, authenticated);
        String filename = event.path("content").path("body").asText("");
        LOG.info("Принято вложение в " + roomId + ": " + filename);
    }

    /**
     * Нормализует экранирование слэш-команд Element: «//help» — стандартный
     * способ отправить текст, начинающийся с «/», без вызова локального
     * обработчика команд Element. Клиенты отдают такой текст по-разному
     * (с двумя косыми или с одной), плюс существует команда «/plain»,
     * отправляющая остальной текст без форматирования. Снимаем оба варианта;
     * обычные сообщения и команды VK/других платформ не затрагиваются.
     */
    static String normalizeCommand(String text) {
        if (text.startsWith("//")) {
            return text.substring(1);
        }
        if (text.startsWith("/plain ")) {
            return text.substring("/plain ".length());
        }
        return text;
    }

    /**
     * Преобразует mxc://сервер/идентификатор в URL аутентифицированного
     * скачивания (Client-Server API: GET /_matrix/client/v1/media/download/...).
     * Токен доступа вызывающий код добавляет параметром запроса — тогда
     * FileDownloader скачивает файл обычным GET без правок.
     * Возвращает null, если строка не mxc://-ссылка.
     */
    static String mediaUrlFromMxc(String mxc) {
        if (mxc == null || !mxc.startsWith("mxc://")) {
            return null;
        }
        String rest = mxc.substring("mxc://".length());
        int slash = rest.indexOf('/');
        if (slash <= 0 || slash == rest.length() - 1) {
            return null;
        }
        String server = rest.substring(0, slash);
        String mediaId = rest.substring(slash + 1);
        return "https://" + server + "/_matrix/client/v1/media/download/"
                + URLEncoder.encode(server, StandardCharsets.UTF_8)
                + "/" + URLEncoder.encode(mediaId, StandardCharsets.UTF_8);
    }

    /** Присоединяется к комнате по приглашению. */
    private void joinRoom(String roomId) throws Exception {
        String encoded = URLEncoder.encode(roomId, StandardCharsets.UTF_8);
        String url = API_BASE + "/rooms/" + encoded + "/join"
                + "?access_token=" + URLEncoder.encode(accessToken, StandardCharsets.UTF_8);
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .header("Content-Type", "application/json; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString("{}", StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> response =
                http.send(request, HttpResponse.BodyHandlers.ofString());
        JsonNode root = mapper.readTree(response.body());
        if (root.has("room_id")) {
            LOG.info("Бот присоединился к комнате " + roomId);
        } else {
            throw new IllegalStateException("join вернул ошибку: " + response.body());
        }
    }

    @Override
    public void sendMessage(long userId, String text) {
        if (text == null || text.isBlank()) {
            return;
        }
        String roomId = roomsById.get(userId);
        if (roomId == null) {
            LOG.warning("Неизвестная комната Matrix для id " + userId);
            return;
        }
        for (String chunk : splitMessage(text)) {
            sendChunk(roomId, chunk);
        }
    }

    private void sendChunk(String roomId, String chunk) {
        try {
            String encoded = URLEncoder.encode(roomId, StandardCharsets.UTF_8);
            String txnId = "sb" + System.currentTimeMillis() + random.nextInt(100000);
            String url = API_BASE + "/rooms/" + encoded
                    + "/send/m.room.message/" + URLEncoder.encode(txnId, StandardCharsets.UTF_8)
                    + "?access_token=" + URLEncoder.encode(accessToken, StandardCharsets.UTF_8);
            // Body — JSON с msgtype и текстом; нарезка текста ограничена лимитом события.
            String body = mapper.writeValueAsString(java.util.Map.of(
                    "msgtype", "m.text",
                    "body", chunk));
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .header("Content-Type", "application/json; charset=utf-8")
                    .PUT(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response =
                    http.send(request, HttpResponse.BodyHandlers.ofString());
            if (!mapper.readTree(response.body()).has("event_id")) {
                LOG.warning("Matrix send вернул нестандартный ответ: " + response.body());
            }
        } catch (Exception e) {
            LOG.log(Level.WARNING, "Не удалось отправить сообщение в " + roomId, e);
        }
    }

    /** Нарезает текст на куски в пределах лимита, резя по границе строки. */
    static List<String> splitMessage(String text) {
        List<String> chunks = new ArrayList<>();
        int start = 0;
        while (start < text.length()) {
            int end = Math.min(start + MESSAGE_CHUNK_LIMIT, text.length());
            if (end < text.length()) {
                int lineBreak = text.lastIndexOf('\n', end);
                if (lineBreak > start) {
                    end = lineBreak;
                }
            }
            chunks.add(text.substring(start, end));
            start = end;
        }
        return chunks;
    }

    /**
     * Стабильный числовой аналог строкового room id: FNV-1a 64-бит
     * со старшим диапазоном (1L << 62) — не пересечётся с VK-id.
     */
    static long peerIdFor(String roomId) {
        long hash = 0xcbf29ce484222325L;
        for (int i = 0; i < roomId.length(); i++) {
            hash ^= roomId.charAt(i);
            hash *= 0x100000001b3L;
        }
        return (hash & 0x3FFFFFFFFFFFFFFFL) | (1L << 62);
    }

    /** Обрабатывает сообщение в отдельном потоке пула. */
    private void dispatchMessage(long peerId, String text, List<String> attachments) {
        messagePool.submit(() -> {
            try {
                String reply = bot.processMessage(text, peerId, attachments);
                sendMessage(peerId, reply);
            } catch (Exception e) {
                LOG.log(Level.WARNING, "Ошибка обработки сообщения от " + peerId, e);
                try {
                    sendMessage(peerId, "⚠️ Произошла ошибка при обработке сообщения. Попробуйте ещё раз.");
                } catch (Exception sendError) {
                    LOG.log(Level.WARNING, "Не удалось отправить сообщение об ошибке " + peerId, sendError);
                }
            }
        });
    }

    // === Персистентность маппинга комната ↔ peerId ===

    private void saveRoom(String roomId, long peerId) {
        synchronized (roomsLock) {
            try {
                Properties props = new Properties();
                if (Files.exists(ROOMS_FILE)) {
                    try (FileInputStream in = new FileInputStream(ROOMS_FILE.toFile())) {
                        props.load(in);
                    }
                }
                props.setProperty(roomId, String.valueOf(peerId));
                try (FileOutputStream out = new FileOutputStream(ROOMS_FILE.toFile())) {
                    props.store(out, "Matrix room -> numeric peerId (генерируется ботом)");
                }
            } catch (Exception e) {
                LOG.log(Level.WARNING, "Не удалось сохранить маппинг комнаты Matrix", e);
            }
        }
    }

    private void loadRooms() {
        if (!Files.exists(ROOMS_FILE)) {
            return;
        }
        try (FileInputStream in = new FileInputStream(ROOMS_FILE.toFile())) {
            Properties props = new Properties();
            props.load(in);
            for (String roomId : props.stringPropertyNames()) {
                roomsById.put(peerIdFor(roomId), roomId);
            }
        } catch (Exception e) {
            LOG.log(Level.WARNING, "Не удалось загрузить маппинг комнат Matrix", e);
        }
    }
}
