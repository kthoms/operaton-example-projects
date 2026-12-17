package org.operaton.examples.liabilityclaimsopenshift.worker;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.NumberFormat;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The German mails of the claim process: {@code mail/<template>.txt} on the classpath, first line
 * {@code Betreff: <subject>}, a blank line, then the text. Placeholders are {@code ${variable}}; every placeholder
 * must have a non-blank value, otherwise rendering fails: a mail with "null" in it is never sent.
 */
public final class MailTemplates {

    private static final Pattern PLACEHOLDER = Pattern.compile("\\$\\{(\\w+)}");
    private static final String SUBJECT_PREFIX = "Betreff: ";

    /** A rendered mail. */
    public record Mail(String subject, String body) {
    }

    /** A variable the template needs is not set (or blank). */
    public static class MissingVariableException extends RuntimeException {
        MissingVariableException(String template, String variable) {
            super("Mail template '" + template + "' needs the variable '" + variable + "', which is not set");
        }
    }

    private MailTemplates() {
    }

    public static Mail render(String template, Map<String, Object> variables) {
        String source = load(template);
        int firstLineEnd = source.indexOf('\n');
        if (firstLineEnd < 0 || !source.startsWith(SUBJECT_PREFIX)) {
            throw new IllegalStateException("Mail template '" + template + "' must start with '" + SUBJECT_PREFIX + "'");
        }
        String subject = source.substring(SUBJECT_PREFIX.length(), firstLineEnd).strip();
        String body = source.substring(firstLineEnd + 1).stripLeading();
        return new Mail(fill(template, subject, variables), fill(template, body, variables));
    }

    private static String fill(String template, String text, Map<String, Object> variables) {
        Matcher matcher = PLACEHOLDER.matcher(text);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            String name = matcher.group(1);
            Object value = variables.get(name);
            if (value == null || value.toString().isBlank()) {
                throw new MissingVariableException(template, name);
            }
            matcher.appendReplacement(out, Matcher.quoteReplacement(format(value)));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    private static String format(Object value) {
        if (value instanceof Number number) {
            return NumberFormat.getIntegerInstance(Locale.GERMANY).format(number.longValue());
        }
        return value.toString().strip();
    }

    private static String load(String template) {
        if (!template.matches("[a-z-]+")) {
            throw new IllegalArgumentException("Unknown mail template '" + template + "'");
        }
        try (InputStream in = MailTemplates.class.getResourceAsStream("/mail/" + template + ".txt")) {
            if (in == null) {
                throw new IllegalArgumentException("Unknown mail template '" + template + "'");
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("Mail template '" + template + "' cannot be read", e);
        }
    }
}
