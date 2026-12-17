package ru.studybot.platform.matrix;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Тесты чистой логики MatrixPlatform: нарезка длинных текстов,
 * стабильность числовых идентификаторов комнат и нормализация
 * слэш-команд клиентов Element.
 */
class MatrixPlatformTest {

    @Test
    void splitMessage_cutsByLineBoundaries() {
        String text = "строка один\n" + "х".repeat(5000) + "\nхвост";
        List<String> chunks = MatrixPlatform.splitMessage(text);
        assertTrue(chunks.size() >= 2);
        for (String c : chunks) {
            assertTrue(c.length() <= 4000 + 1);
        }
    }

    @Test
    void splitMessage_shortText_singleChunk() {
        List<String> chunks = MatrixPlatform.splitMessage("привет");
        assertEquals(1, chunks.size());
        assertEquals("привет", chunks.get(0));
    }

    @Test
    void peerIdFor_stableAndCollisionFree() {
        assertEquals(MatrixPlatform.peerIdFor("!abc:matrix.org"),
                MatrixPlatform.peerIdFor("!abc:matrix.org"));
        assertNotEquals(MatrixPlatform.peerIdFor("!abc:matrix.org"),
                MatrixPlatform.peerIdFor("!xyz:matrix.org"));
        assertTrue(MatrixPlatform.peerIdFor("!abc:matrix.org") >= (1L << 62));
    }

    @Test
    void normalizeCommand_stripsEscapedSlash() {
        // Экранирование «//» — стандартный путь Element
        assertEquals("/help", MatrixPlatform.normalizeCommand("//help"));
        assertEquals("/find Горе от ума 1",
                MatrixPlatform.normalizeCommand("//find Горе от ума 1"));
        // Команда /plain отправляет остальной текст без форматирования
        assertEquals("/help", MatrixPlatform.normalizeCommand("/plain /help"));
        // Обычные команды и текст не трогаем
        assertEquals("/help", MatrixPlatform.normalizeCommand("/help"));
        assertEquals("привет", MatrixPlatform.normalizeCommand("привет"));
        // «/plain» без хвоста не обрезаем (это не экранирование, а обычная команда)
        assertEquals("/plain", MatrixPlatform.normalizeCommand("/plain"));
    }

    @Test
    void mediaUrlFromMxc_buildsAuthenticatedMediaUrl() {
        assertEquals(
                "https://matrix.org/_matrix/client/v1/media/download/matrix.org/AbCdEf123",
                MatrixPlatform.mediaUrlFromMxc("mxc://matrix.org/AbCdEf123"));
        // некорректные входы — null, а не исключение
        assertNull(MatrixPlatform.mediaUrlFromMxc(null));
        assertNull(MatrixPlatform.mediaUrlFromMxc("https://example.com/file"));
        assertNull(MatrixPlatform.mediaUrlFromMxc("mxc://onlyserver"));
        assertNull(MatrixPlatform.mediaUrlFromMxc("mxc://server/"));
    }

}
