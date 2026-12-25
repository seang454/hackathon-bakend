package rupp.co.weather.features.ai.service;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.image.JPEGFactory;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.springframework.ai.document.Document;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;

/** Finds PDFs whose stored text is of no use, and turns their pages into pictures. */
final class PagePictures {

    private static final int DPI = 130;
    /** Posters and maps would otherwise need hundreds of megabytes. */
    private static final int MAX_SIDE = 1_800;

    private PagePictures() {}

    /** Why the AI has to look at the pages of this PDF, or null when its stored text can be searched. */
    static String reason(String title, List<Document> pages) {
        long khmer = 0;
        long latin = 0;
        for (Document page : pages) {
            String text = page.getText();
            if (text == null) continue;
            khmer += text.codePoints().filter(PagePictures::isKhmer).count();
            latin += text.codePoints().filter(c -> (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')).count();
        }
        if (khmer + latin < 300) return "No text in the file, probably a scan.";
        // The text stored in Khmer PDFs has letters in the wrong order. With an old font it even looks like Latin letters.
        if (khmer * 10 > (khmer + latin) * 3 || title.codePoints().anyMatch(PagePictures::isKhmer)) return "Khmer document. The text stored in the file is not reliable.";
        return null;
    }

    private static boolean isKhmer(int c) {
        return c >= 0x1780 && c <= 0x17FF;
    }

    static int count(byte[] pdf) {
        try (PDDocument document = Loader.loadPDF(pdf)) {
            return document.getNumberOfPages();
        } catch (IOException | RuntimeException damaged) {
            return 0;
        }
    }

    /** A new PDF that holds only pictures of these pages, so the AI cannot fall back on the scrambled text. */
    static byte[] of(byte[] pdf, List<Integer> pages) throws IOException {
        try (PDDocument source = Loader.loadPDF(pdf); PDDocument pictures = new PDDocument()) {
            PDFRenderer renderer = new PDFRenderer(source);
            renderer.setSubsamplingAllowed(true);
            for (int number : pages) {
                PDRectangle size = source.getPage(number - 1).getCropBox();
                float longest = Math.max(1, Math.max(size.getWidth(), size.getHeight()));
                BufferedImage picture = renderer.renderImage(number - 1, Math.min(DPI / 72f, MAX_SIDE / longest), ImageType.RGB);
                PDPage page = new PDPage(new PDRectangle(picture.getWidth(), picture.getHeight()));
                pictures.addPage(page);
                try (PDPageContentStream content = new PDPageContentStream(pictures, page)) {
                    content.drawImage(JPEGFactory.createFromImage(pictures, picture, 0.75f), 0, 0, picture.getWidth(), picture.getHeight());
                }
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            pictures.save(out);
            return out.toByteArray();
        }
    }
}
