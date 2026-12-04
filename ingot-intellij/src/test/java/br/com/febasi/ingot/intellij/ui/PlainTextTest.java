package br.com.febasi.ingot.intellij.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import javax.swing.JLabel;
import javax.swing.plaf.basic.BasicHTML;
import javax.swing.text.Document;
import javax.swing.text.View;
import org.junit.Test;

/** CLI text in a Swing label shows literally, even when it is markup. */
public class PlainTextTest {
    /** The text a label displays, as Swing's HTML renderer sees it. */
    private static String displayed(String labelText) throws Exception {
        JLabel label = new JLabel(labelText);
        View view = (View) label.getClientProperty(BasicHTML.propertyKey);
        Document doc = view.getDocument();
        return doc.getText(0, doc.getLength()).strip();
    }

    @Test
    public void markupFromTheCliIsShownNotRendered() throws Exception {
        String hostile = "<html><img src='http://example.com/x.png'><a href='file:///etc'>click</a>";
        // Without escaping, Swing renders the image and the link and shows only "click".
        assertEquals("click", displayed(hostile));
        assertEquals(hostile, displayed(PlainText.of(hostile)));
    }

    @Test
    public void keepsLineBreaksAndOrdinaryText() throws Exception {
        // The line break becomes a <br> element, which the document text reports as a space.
        assertEquals("error: a < b & c second line", displayed(PlainText.of("error: a < b & c\nsecond line")));
        assertEquals("<br>", PlainText.of("\n").substring("<html>".length(), "<html>".length() + 4));
        assertNull(PlainText.of(null));
    }
}
