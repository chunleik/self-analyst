package com.selfanalyst.desktop.store;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFSlide;
import org.apache.poi.xslf.usermodel.XSLFTextBox;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class ChatFileExtractorTest {

    @TempDir Path dir;

    @Test void extractsUtf8AndGb18030TextAndRejectsBinaryMasquerading() throws Exception {
        Path md = dir.resolve("notes.md");
        Files.writeString(md, "# 标题\r\n第二行", StandardCharsets.UTF_8);
        var extracted = ChatFileExtractor.extract(md, "../../folder/notes.md", "text/markdown");
        assertEquals("notes.md", extracted.filename());
        assertEquals("md", extracted.ext());
        assertEquals("text/markdown", extracted.mimeType());
        assertEquals("# 标题\n第二行", extracted.text());
        assertFalse(extracted.truncated());

        for (String ext : new String[]{"markdown", "mdx", "mkd", "mdown"}) {
            var mdVariant = ChatFileExtractor.extract(md, "guide." + ext, null);
            assertEquals(ext, mdVariant.ext());
            assertEquals("text/markdown", mdVariant.mimeType());
        }

        Path gbk = dir.resolve("gbk.txt");
        Files.write(gbk, "中文GB18030文本".getBytes(Charset.forName("GB18030")));
        var gbkExtracted = ChatFileExtractor.extract(gbk, "gbk.txt", "text/plain");
        assertEquals("中文GB18030文本", gbkExtracted.text());

        Path binary = dir.resolve("fake.txt");
        Files.write(binary, new byte[]{'a', 'b', 0, 'c'});
        assertThrows(IllegalArgumentException.class,
                () -> ChatFileExtractor.extract(binary, "fake.txt", "text/plain"));
        assertThrows(IllegalArgumentException.class,
                () -> ChatFileExtractor.extract(md, "malware.exe", "application/octet-stream"));
    }

    @Test void extractsPdfDocxXlsxPptxAndRejectsCorruptArchives() throws Exception {
        Path pdf = dir.resolve("sample.pdf");
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage();
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                cs.beginText();
                cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                cs.newLineAtOffset(50, 700);
                cs.showText("Hello PDF attachment");
                cs.endText();
            }
            doc.save(pdf.toFile());
        }
        var pdfRes = ChatFileExtractor.extract(pdf, "sample.pdf", "application/pdf");
        assertEquals(1, pdfRes.pageCount());
        assertTrue(pdfRes.text().contains("Hello PDF attachment"));

        Path docx = dir.resolve("sample.docx");
        try (XWPFDocument doc = new XWPFDocument(); var out = Files.newOutputStream(docx)) {
            doc.createParagraph().createRun().setText("Word paragraph content");
            var table = doc.createTable(1, 2);
            table.getRow(0).getCell(0).setText("ColA");
            table.getRow(0).getCell(1).setText("ColB");
            doc.write(out);
        }
        var docxRes = ChatFileExtractor.extract(docx, "sample.docx", null);
        assertTrue(docxRes.text().contains("Word paragraph content"));
        assertTrue(docxRes.text().contains("ColA | ColB"));

        Path xlsx = dir.resolve("sample.xlsx");
        try (XSSFWorkbook wb = new XSSFWorkbook(); var out = Files.newOutputStream(xlsx)) {
            var sheet = wb.createSheet("Metrics");
            var row = sheet.createRow(0);
            row.createCell(0).setCellValue("Metric");
            row.createCell(1).setCellValue(42);
            wb.write(out);
        }
        var xlsxRes = ChatFileExtractor.extract(xlsx, "sample.xlsx", null);
        assertEquals(1, xlsxRes.pageCount());
        assertTrue(xlsxRes.text().contains("--- Sheet: Metrics ---"));
        assertTrue(xlsxRes.text().contains("Metric\t42"));

        Path pptx = dir.resolve("sample.pptx");
        try (XMLSlideShow show = new XMLSlideShow(); var out = Files.newOutputStream(pptx)) {
            XSLFSlide slide = show.createSlide();
            XSLFTextBox box = slide.createTextBox();
            box.setText("Quarterly Review Deck");
            show.write(out);
        }
        var pptxRes = ChatFileExtractor.extract(pptx, "sample.pptx", null);
        assertEquals(1, pptxRes.pageCount());
        assertTrue(pptxRes.text().contains("Quarterly Review Deck"));

        Path corrupt = dir.resolve("corrupt.docx");
        Files.writeString(corrupt, "not a zip archive", StandardCharsets.UTF_8);
        assertThrows(IllegalArgumentException.class,
                () -> ChatFileExtractor.extract(corrupt, "corrupt.docx", null));
    }

    @Test void truncatesVeryLongTextAtBound() throws Exception {
        Path huge = dir.resolve("huge.log");
        Files.writeString(huge, "a".repeat(ChatFileExtractor.MAX_EXTRACTED_CHARS + 500), StandardCharsets.UTF_8);
        var res = ChatFileExtractor.extract(huge, "huge.log", "text/plain");
        assertTrue(res.truncated());
        assertEquals(ChatFileExtractor.MAX_EXTRACTED_CHARS, res.charCount());
    }
}
