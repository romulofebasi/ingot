package br.com.febasi.ingot.intellij.ui;

import com.intellij.openapi.util.text.StringUtil;

/**
 * Text from the CLI for Swing labels and tooltips. Swing renders a string that starts with
 * {@code <html>} as HTML, so text the plugin did not write is wrapped as escaped HTML: it shows
 * literally, line breaks included, whatever it contains.
 */
public final class PlainText {
    private PlainText() {}

    /** {@code text} as label or tooltip content that is never interpreted as markup; {@code null} stays {@code null}. */
    public static String of(String text) {
        if (text == null) {
            return null;
        }
        return "<html>" + StringUtil.escapeXmlEntities(text).replace("\n", "<br>") + "</html>";
    }
}
