-- Задача 4: таблицы books, lessons, users (синхронизировано с кодом)
-- Книги: учебные материалы, общие для всех пользователей.
-- book_id — строковый UUID: генерируется моделью (Book), а не базой,
-- чтобы InMemory- и Pg-реализации имели одинаковый контракт.
CREATE TABLE IF NOT EXISTS books (
 book_id VARCHAR(36) PRIMARY KEY,
 title VARCHAR(200) NOT NULL,
 author VARCHAR(200),
 total_lessons INT NOT NULL DEFAULT 0,
 source_text TEXT,
 created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
-- Уроки: блоки, на которые книга разбита сплиттером.
-- questions — JSON того же формата, что пишет QuestionCodec:
-- вопросы генерируются один раз при загрузке материала и
-- переиспользуются всеми пользователями этой книги.
-- Для уроков без сгенерированных вопросов поле остаётся NULL.
CREATE TABLE IF NOT EXISTS lessons (
 lesson_id VARCHAR(36) PRIMARY KEY,
 book_id VARCHAR(36) NOT NULL REFERENCES books(book_id) ON DELETE CASCADE,
 lesson_number INT NOT NULL,
 topic VARCHAR(300),
 content TEXT NOT NULL,
 questions JSONB,
 -- один и тот же номер не может повторяться в рамках одной книги
 UNIQUE (book_id, lesson_number)
);
CREATE INDEX IF NOT EXISTS idx_lessons_book_id ON lessons (book_id);
-- Пользователи: профиль и текущий прогресс.
-- vk_id — идентификатор пользователя VK (peer_id без минуса);
-- UNIQUE: один профиль на одного пользователя VK.
-- progress — JSONB: статус/попытки/последняя оценка по каждому уроку.
-- schedule_settings — под задачу 5 (расписание), пока NULL.
CREATE TABLE IF NOT EXISTS users (
 user_id BIGSERIAL PRIMARY KEY,
 vk_id BIGINT NOT NULL UNIQUE,
 current_book_id VARCHAR(36) REFERENCES books(book_id) ON DELETE SET NULL,
 current_lesson INT,
 progress JSONB NOT NULL DEFAULT '{}'::jsonb,
 schedule_settings JSONB,
 created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- ============================================================
-- Задача 6: журнал ответов пользователя (по одному ряду на ответ).
-- Добавлено при интеграции: в принятой от разработчика 2 версии
-- схемы таблица отсутствовала, из-за чего PgUserStatsRepositoryTest
-- падал на чистке (DELETE FROM answer_log).
-- ============================================================
CREATE TABLE IF NOT EXISTS answer_log (
 id BIGSERIAL PRIMARY KEY,
 vk_id BIGINT NOT NULL,
 book_id TEXT NOT NULL,
 lesson_number INT NOT NULL,
 question_index INT NOT NULL,
 is_correct BOOLEAN NOT NULL,
 answered_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
-- vk_id в users объявлен UNIQUE — внешний разрешён по п. 4.2 ТЗ
ALTER TABLE answer_log DROP CONSTRAINT IF EXISTS fk_answer_log_user;
ALTER TABLE answer_log ADD CONSTRAINT fk_answer_log_user
 FOREIGN KEY (vk_id) REFERENCES users(vk_id);
CREATE INDEX IF NOT EXISTS idx_answer_log_user
 ON answer_log (vk_id, book_id, lesson_number);
