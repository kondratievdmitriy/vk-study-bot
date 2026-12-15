package ru.studybot.db;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import ru.studybot.BotConfig;

import java.sql.Connection;
import java.sql.SQLException;

/**
 * Подключение к PostgreSQL через пул соединений HikariCP (задача 4).
 * <p>
 * Настройки читаются из config.properties (как и все настройки бота):
 * db.url, db.user, db.password. Пароль не хранится в коде и не
 * попадает в репозиторий — config.properties в .gitignore.
 * </p>
 * <p>
 * Почему пул: JDBC Connection — дорогой объект (TCP-рукопожатие + аутентификация
 * при каждом создании) и не потокобезопасный. Один статический Connection на весь
 * бот ломался бы при одновременных запросах от разных пользователей: их
 * PreparedStatement перемешивались бы. Пул выдаёт каждому потоку своё соединение,
 * а close() возвращает его в пул, не разрывая — TCP-соединение переиспользуется.
 * </p>
 */
public final class Database {

    /** Пул создаётся лениво при первом обращении: при db.enabled=false бот
     *  работает на in-memory репозиториях и базу не трогает вовсе. */
    private static volatile HikariDataSource dataSource;

    private Database() {
        // утилитный класс — конструктор не нужен
    }

    /** Соединение из пула. Вызывающий код обязан закрыть его через
     *  try-with-resources — для пула close() означает «вернуть в пул». */
    public static Connection getConnection() {
        try {
            return dataSource().getConnection();
        } catch (SQLException e) {
            throw new IllegalStateException(
                    "Не удалось получить соединение из пула ("
                            + BotConfig.get("db.url")
                            + "). Проверьте, что сервер запущен и db.user/db.password верны",
                    e);
        }
    }

    /** Ленивая инициализация пула. synchronized — чтобы два потока
     *  не создали два пула одновременно. */
    private static synchronized HikariDataSource dataSource() {
        if (dataSource == null) {
            String url = BotConfig.get("db.url");
            if (url == null || url.isBlank()) {
                throw new IllegalStateException(
                        "Не задано db.url в config.properties — база данных не настроена");
            }
            HikariConfig cfg = new HikariConfig();
            cfg.setJdbcUrl(url);
            cfg.setUsername(BotConfig.get("db.user"));
            cfg.setPassword(BotConfig.get("db.password"));
            cfg.setPoolName("study-bot-pool");
            cfg.setMaximumPoolSize(10);      // до 10 одновременных SQL-операций
            cfg.setMinimumIdle(2);           // держим 2 тёплых соединения наготове
            cfg.setConnectionTimeout(5000);  // не ждём свободное соединение дольше 5 с
            dataSource = new HikariDataSource(cfg);
        }
        return dataSource;
    }
}
