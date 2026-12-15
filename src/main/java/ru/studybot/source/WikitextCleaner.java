package ru.studybot.source;

import java.util.regex.Pattern;

/**
 * Очистка викиразметки до читаемого текста (Задача 7.3).
 * Порядок важен: сначала вложенные шаблоны ({{...}}) подсчётом скобок,
 * затем теги и ссылки — иначе вложенность ломает регэкспы.
 */
public final class WikitextCleaner {

    private static final Pattern HTML_COMMENTS = Pattern.compile("<!--[\\s\\S]*?-->");
    private static final Pattern REF_BLOCKS = Pattern.compile("<ref[^>]*?>[\\s\\S]*?</ref>");
    private static final Pattern REF_SELF_CLOSING = Pattern.compile("<ref[^>]*?/>");
    private static final Pattern TABLE_LINES = Pattern.compile("(?m)^\\{\\|[\\s\\S]*?^\\|}");
    private static final Pattern HEADING = Pattern.compile("(?m)^={2,}\\s*(.*?)\\s*={2,}$");
    private static final Pattern WIKI_LINK = Pattern.compile("\\[\\[([^]|]+)\\|([^]]+)\\]\\]");
    private static final Pattern WIKI_LINK_SHORT = Pattern.compile("\\[\\[([^]]+)\\]\\]");
    private static final Pattern EXTERNAL_LINK = Pattern.compile("\\[[^\\[\\]]+\\s+([^\\]]+)\\]");
    private static final Pattern BOLD_ITALIC = Pattern.compile("'{2,5}");
    private static final Pattern MULTIPLE_BLANKS = Pattern.compile("\\n{3,}");

    private WikitextCleaner() {
    }

    /** Преобразует викиразметку в обычный текст, пригодный для деления на уроки. */
    public static String clean(String wikitext) {
        if (wikitext == null) {
            return "";
        }
        String text = wikitext;
        text = HTML_COMMENTS.matcher(text).replaceAll("");
        text = REF_BLOCKS.matcher(text).replaceAll("");
        text = REF_SELF_CLOSING.matcher(text).replaceAll("");
        text = removeNestedBraces(text);
        text = TABLE_LINES.matcher(text).replaceAll("");
        text = HEADING.matcher(text).replaceAll("\n$1\n");
        text = WIKI_LINK.matcher(text).replaceAll("$2");
        text = WIKI_LINK_SHORT.matcher(text).replaceAll("$1");
        text = EXTERNAL_LINK.matcher(text).replaceAll("$1");
        text = BOLD_ITALIC.matcher(text).replaceAll("");
        text = MULTIPLE_BLANKS.matcher(text).replaceAll("\n\n");
        return text.strip();
    }

    /** Удаляет {{...}} с учётом вложенности (шаблоны, карточки, сноски-ссылки). */
    static String removeNestedBraces(String text) {
        StringBuilder result = new StringBuilder(text.length());
        int depth = 0;
        for (int i = 0; i < text.length(); i++) {
            if (i + 1 < text.length() && text.charAt(i) == '{' && text.charAt(i + 1) == '{') {
                depth++;
                i++;
            } else if (i + 1 < text.length() && text.charAt(i) == '}' && text.charAt(i + 1) == '}') {
                if (depth > 0) {
                    depth--;
                }
                i++;
            } else if (depth == 0) {
                result.append(text.charAt(i));
            }
        }
        return result.toString();
    }
}
