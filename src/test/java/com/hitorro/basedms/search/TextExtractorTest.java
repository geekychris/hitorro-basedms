package com.hitorro.basedms.search;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class TextExtractorTest extends SearchTestBase {
    private static InputStream in(byte[] b) {
        return new ByteArrayInputStream(b);
    }

    @Test
    void plainTextIsReadAsIs() {
        assertEquals("hello clause 14.2", TextExtractor.extract(in(txt("hello clause 14.2")), "a.txt", "text/plain"));
    }

    @Test
    void htmlLosesItsMarkupScriptsAndStyles() {
        String html = "<html><head><style>p{color:red}</style><script>var hidden=1;</script></head>"
                + "<body><p>Visible <b>words</b> &amp; more</p><!-- comment --></body></html>";
        String text = TextExtractor.extract(in(txt(html)), "page.html", "text/html");
        assertEquals("Visible words & more", text);
    }

    @Test
    void docxWordsAreFound() throws Exception {
        String w = word();
        assertTrue(TextExtractor.extract(in(docx("start " + w + " end")), "c.docx", null).contains(w));
    }

    @Test
    void pdfWordsAreFound() throws Exception {
        String w = word();
        assertTrue(TextExtractor.extract(in(pdf("start " + w + " end")), "c.pdf", "application/pdf").contains(w));
    }

    @Test
    void anUnknownTypeGivesNothing() {
        assertEquals("", TextExtractor.extract(in(new byte[]{1, 2, 3}), "image.png", "image/png"));
        assertEquals("", TextExtractor.extract(in(txt("text")), "file.bin", "application/octet-stream"));
        assertEquals("", TextExtractor.extract(null, "a.txt", "text/plain"));
    }

    @Test
    void aCorruptFileGivesNothingAndDoesNotThrow() {
        assertEquals("", TextExtractor.extract(in(txt("this is not a pdf")), "broken.pdf", "application/pdf"));
        assertEquals("", TextExtractor.extract(in(txt("this is not a docx")), "broken.docx", null));
    }

    @Test
    void theOutputIsCappedAtOneMiB() {
        String big = "word ".repeat(400_000);
        assertEquals(TextExtractor.MaxChars, TextExtractor.extract(in(big.getBytes(StandardCharsets.UTF_8)), "big.txt", "text/plain").length());
    }
}
