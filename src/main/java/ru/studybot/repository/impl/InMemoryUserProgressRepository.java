package ru.studybot.repository.impl;

import ru.studybot.model.UserProgress;
import ru.studybot.repository.UserProgressRepository;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * In-memory реализация {@link UserProgressRepository}.
 * <p>
 * Хранит прогресс в оперативной памяти (HashMap).
 * Данные теряются при перезапуске бота, но вся функциональность задачи 5 
 * обязана работать и на in-memory-реализации при db.enabled=false (п. 2 ТЗ).
 * </p>
 */
public class InMemoryUserProgressRepository implements UserProgressRepository {

    // Ключ — peerId пользователя, Значение — его прогресс.
    // HashMap выбран для мгновенного поиска O(1) по ID.
    private final Map<Long, UserProgress> progressMap = new HashMap<>();

    @Override
    public UserProgress findByPeerId(long peerId) {
        return progressMap.get(peerId);
    }

    @Override
    public void save(UserProgress progress) {
        // Map.put автоматически делает upsert: 
        // если ключа нет — добавляет, если есть — перезаписывает старое значение.
        progressMap.put(progress.getPeerId(), progress);
    }

    @Override
    public List<UserProgress> findAll() {
        // Возвращаем копию значений, чтобы никто случайно не сломал внутреннее хранилище
        return new ArrayList<>(progressMap.values());
    }

    // =========================================================
    // НОВЫЕ МЕТОДЫ ДЛЯ ЗАДАЧИ 5 (п. 3 ТЗ)
    // =========================================================

    /**
     * Сохраняет JSON-настройки расписания для пользователя.
     * <p>
     * <b>Upsert-логика для in-memory:</b>
     * Если пользователя нет в памяти (например, он впервые пишет /schedule, 
     * ещё не начав обучение), мы создаём для него новый объект UserProgress 
     * с дефолтными значениями. Это гарантирует, что настройки расписания 
     * не потеряются и будут корректно сохранены.
     * JSON сохраняется "как есть", без интерпретации структуры.
     * </p>
     */
    @Override
    public void saveScheduleSettings(long peerId, String scheduleJson) {
        UserProgress progress = progressMap.get(peerId);
        if (progress == null) {
            progress = new UserProgress(peerId);
            progressMap.put(peerId, progress);
        }
        progress.setScheduleSettings(scheduleJson);
    }

    /**
     * Возвращает JSON-настройки расписания пользователя или null, если их нет.
     */
    @Override
    public String findScheduleSettings(long peerId) {
        UserProgress progress = progressMap.get(peerId);
        return progress != null ? progress.getScheduleSettings() : null;
    }
}