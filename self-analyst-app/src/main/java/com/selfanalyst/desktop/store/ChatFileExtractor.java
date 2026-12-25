package com.selfanalyst.desktop.store;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.openxml4j.util.ZipSecureFile;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFShape;
import org.apache.poi.xslf.usermodel.XSLFSlide;
import org.apache.poi.xslf.usermodel.XSLFTable;
import org.apache.poi.xslf.usermodel.XSLFTableCell;
import org.apache.poi.xslf.usermodel.XSLFTableRow;
import org.apache.poi.xslf.usermodel.XSLFTextShape;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xwpf.usermodel.IBodyElement;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Validates user-uploaded chat file attachments and extracts bounded UTF-8 text.
 */
public final class ChatFileExtractor {

    public static final int MAX_EXTRACTED_CHARS = 250_000;
    public static final int MAX_PDF_PAGES = 200;
    public static final int MAX_SHEETS = 50;
    public static final int MAX_ROWS_PER_SHEET = 5_000;
    private static final int MAX_FILENAME_CHARS = 180;

    public static final Set<String> TEXT_EXTENSIONS = Set.of(
            "txt", "md", "markdown", "mdx", "mkd", "mdown", "csv", "tsv", "json", "jsonl", "xml",
            "yaml", "yml", "toml", "ini", "conf", "log", "html", "htm",
            "css", "js", "mjs", "ts", "tsx", "jsx", "java", "py", "rs",
            "go", "sql", "sh", "ps1", "c", "cpp", "h", "hpp", "cs", "kt",
            "rb", "php");

    public static final Set<String> OFFICE_PDF_EXTENSIONS = Set.of("pdf", "docx", "xlsx", "pptx");

    private static final Map<String, String> MIME_BY_EXT = Map.ofEntries(
            Map.entry("pdf", "application/pdf"),
            Map.entry("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
            Map.entry("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
            Map.entry("pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation"),
            Map.entry("md", "text/markdown"),
            Map.entry("markdown", "text/markdown"),
            Map.entry("mdx", "text/markdown"),
            Map.entry("mkd", "text/markdown"),
            Map.entry("mdown", "text/markdown"),
            Map.entry("csv", "text/csv"),
            Map.entry("tsv", "text/tab-separated-values"),
            Map.entry("json", "application/json"),
            Map.entry("jsonl", "application/x-ndjson"),
            Map.entry("xml", "application/xml"),
            Map.entry("html", "text/html"),
            Map.entry("htm", "text/html"),
            Map.entry("css", "text/css"),
            Map.entry("js", "text/javascript"),
            Map.entry("mjs", "text/javascript"));

    public record Extracted(
            String filename,
            String ext,
            String mimeType,
            String text,
            int charCount,
            int pageCount,
            boolean truncated) {
    }

    private ChatFileExtractor() {
    }

    public static boolean isSupportedExtension(String ext) {
        if (ext == null || ext.isEmpty()) return false;
        String lower = ext.toLowerCase(Locale.ROOT);
        return TEXT_EXTENSIONS.contains(lower) || OFFICE_PDF_EXTENSIONS.contains(lower);
    }

    public static String sanitizeFilename(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("Filename is required");
        }
        String name = raw.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) name = name.substring(slash + 1);
        StringBuilder clean = new StringBuilder(name.length());
        for (int i = 0; i < name.length(); i++) {
            char ch = name.charAt(i);
            if (ch < 0x20 || ch == 0x7F) continue;
            clean.append(ch);
        }
        name = clean.toString().replaceAll("\\s+", " ").trim();
        while (name.startsWith(".")) name = name.substring(1).trim();
        if (name.isEmpty()) {
            throw new IllegalArgumentException("Filename is invalid");
        }
        int dot = name.lastIndexOf('.');
        if (dot <= 0 || dot == name.length() - 1) {
            throw new IllegalArgumentException("File extension is required");
        }
        String ext = name.substring(dot + 1).toLowerCase(Locale.ROOT);
        if (!isSupportedExtension(ext)) {
            throw new IllegalArgumentException("Unsupported file extension: " + ext);
        }
        if (name.length() > MAX_FILENAME_CHARS) {
            String suffix = "." + ext;
            String stem = name.substring(0, Math.max(1, MAX_FILENAME_CHARS - suffix.length())).trim();
            name = (stem.isEmpty() ? "file" : stem) + suffix;
        }
        return name;
    }

    public static String extensionOf(String sanitizedFilename) {
        int dot = sanitizedFilename.lastIndexOf('.');
        if (dot <= 0 || dot == sanitizedFilename.length() - 1) {
            throw new IllegalArgumentException("File extension is required");
        }
        return sanitizedFilename.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    public static Extracted extract(Path file, String rawFilename, String contentType) throws IOException {
        String filename = sanitizeFilename(rawFilename);
        String ext = extensionOf(filename);
        long size = Files.size(file);
        if (size <= 0 || size > ChatFileStore.MAX_BYTES) {
            throw new IllegalArgumentException("File size must be between 1 byte and 10 MiB");
        }
        String mime = resolveMime(ext, contentType);
        if (TEXT_EXTENSIONS.contains(ext)) {
            return extractText(file, filename, ext, mime);
        }
        try {
            return switch (ext) {
                case "pdf" -> extractPdf(file, filename, ext, mime);
                case "docx" -> extractDocx(file, filename, ext, mime);
                case "xlsx" -> extractXlsx(file, filename, ext, mime);
                case "pptx" -> extractPptx(file, filename, ext, mime);
                default -> throw new IllegalArgumentException("Unsupported file extension: " + ext);
            };
        } catch (IllegalArgumentException invalid) {
            throw invalid;
        } catch (Exception failure) {
            throw new IllegalArgumentException("File is corrupt, encrypted, or unreadable", failure);
        }
    }

    private static String resolveMime(String ext, String contentType) {
        String mapped = MIME_BY_EXT.get(ext);
        if (mapped != null) return mapped;
        if (contentType != null && !contentType.isBlank()) {
            int semi = contentType.indexOf(';');
            String base = (semi >= 0 ? contentType.substring(0, semi) : contentType).trim().toLowerCase(Locale.ROOT);
            if (!base.isEmpty() && !"application/octet-stream".equals(base)) return base;
        }
        return "text/plain";
    }

    private static Extracted extractText(Path file, String filename, String ext, String mime) throws IOException {
        byte[] bytes = Files.readAllBytes(file);
        for (byte b : bytes) {
            if (b == 0) {
                throw new IllegalArgumentException("Binary file cannot be uploaded as text");
            }
        }
        int offset = 0;
        if (bytes.length >= 3
                && (bytes[0] & 0xFF) == 0xEF
                && (bytes[1] & 0xFF) == 0xBB
                && (bytes[2] & 0xFF) == 0xBF) {
            offset = 3;
        }
        String decoded = decodeStrict(bytes, offset, StandardCharsets.UTF_8);
        if (decoded == null) {
            decoded = decodeStrict(bytes, offset, Charset.forName("GB18030"));
        }
        if (decoded == null) {
            throw new IllegalArgumentException("File is not valid UTF-8 or GB18030 text");
        }
        String normalized = normalizeLineEndings(decoded);
        boolean truncated = normalized.length() > MAX_EXTRACTED_CHARS;
        String bounded = truncated ? normalized.substring(0, MAX_EXTRACTED_CHARS) : normalized;
        return new Extracted(filename, ext, mime, bounded, bounded.length(), 0, truncated);
    }

    private static String decodeStrict(byte[] bytes, int offset, Charset charset) {
        try {
            return charset.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes, offset, bytes.length - offset))
                    .toString();
        } catch (CharacterCodingException invalid) {
            return null;
        }
    }

    private static Extracted extractPdf(Path file, String filename, String ext, String mime) throws IOException {
        requireMagic(file, new byte[]{'%', 'P', 'D', 'F', '-'}, "Invalid PDF header");
        try (PDDocument doc = Loader.loadPDF(file.toFile())) {
            if (doc.isEncrypted()) {
                throw new IllegalArgumentException("Encrypted PDF is not supported");
            }
            int totalPages = doc.getNumberOfPages();
            int limitPages = Math.min(totalPages, MAX_PDF_PAGES);
            BoundedText out = new BoundedText(MAX_EXTRACTED_CHARS);
            PDFTextStripper stripper = new PDFTextStripper();
            for (int page = 1; page <= limitPages && !out.truncated(); page++) {
                stripper.setStartPage(page);
                stripper.setEndPage(page);
                String pageText = normalizeLineEndings(stripper.getText(doc)).trim();
                if (pageText.isEmpty()) continue;
                if (!out.isEmpty()) out.append("\n\n");
                out.append("--- Page ").append(String.valueOf(page)).append(" ---\n");
                out.append(pageText);
            }
            if (totalPages > MAX_PDF_PAGES) out.markTruncated();
            String text = out.toString();
            return new Extracted(filename, ext, mime, text, text.length(), totalPages, out.truncated());
        }
    }

    private static Extracted extractDocx(Path file, String filename, String ext, String mime) throws IOException {
        requireMagic(file, new byte[]{'P', 'K', 0x03, 0x04}, "Invalid DOCX archive");
        ZipSecureFile.setMinInflateRatio(0.005);
        try (InputStream in = Files.newInputStream(file); XWPFDocument doc = new XWPFDocument(in)) {
            BoundedText out = new BoundedText(MAX_EXTRACTED_CHARS);
            for (IBodyElement element : doc.getBodyElements()) {
                if (out.truncated()) break;
                if (element instanceof XWPFParagraph paragraph) {
                    String line = normalizeLineEndings(paragraph.getText()).trim();
                    if (!line.isEmpty()) {
                        if (!out.isEmpty()) out.append("\n");
                        out.append(line);
                    }
                } else if (element instanceof XWPFTable table) {
                    for (XWPFTableRow row : table.getRows()) {
                        if (out.truncated()) break;
                        List<String> cells = new ArrayList<>();
                        for (XWPFTableCell cell : row.getTableCells()) {
                            cells.add(normalizeLineEndings(cell.getText()).replace('\n', ' ').trim());
                        }
                        String line = String.join(" | ", cells).trim();
                        if (!line.isEmpty()) {
                            if (!out.isEmpty()) out.append("\n");
                            out.append(line);
                        }
                    }
                }
            }
            String text = out.toString();
            return new Extracted(filename, ext, mime, text, text.length(), 0, out.truncated());
        }
    }

    private static Extracted extractXlsx(Path file, String filename, String ext, String mime) throws IOException {
        requireMagic(file, new byte[]{'P', 'K', 0x03, 0x04}, "Invalid XLSX archive");
        ZipSecureFile.setMinInflateRatio(0.005);
        try (InputStream in = Files.newInputStream(file); XSSFWorkbook workbook = new XSSFWorkbook(in)) {
            int totalSheets = workbook.getNumberOfSheets();
            int limitSheets = Math.min(totalSheets, MAX_SHEETS);
            DataFormatter formatter = new DataFormatter(Locale.ROOT);
            BoundedText out = new BoundedText(MAX_EXTRACTED_CHARS);
            for (int s = 0; s < limitSheets && !out.truncated(); s++) {
                Sheet sheet = workbook.getSheetAt(s);
                if (!out.isEmpty()) out.append("\n\n");
                out.append("--- Sheet: ").append(sheet.getSheetName()).append(" ---");
                int rowsWritten = 0;
                for (Row row : sheet) {
                    if (out.truncated()) break;
                    if (rowsWritten >= MAX_ROWS_PER_SHEET) {
                        out.markTruncated();
                        break;
                    }
                    int lastCell = row.getLastCellNum();
                    if (lastCell <= 0) continue;
                    List<String> values = new ArrayList<>(lastCell);
                    boolean anyNonBlank = false;
                    for (int c = 0; c < lastCell; c++) {
                        Cell cell = row.getCell(c);
                        String val = cell == null ? "" : normalizeLineEndings(formatter.formatCellValue(cell)).replace('\n', ' ').trim();
                        if (!val.isEmpty()) anyNonBlank = true;
                        values.add(val);
                    }
                    if (!anyNonBlank) continue;
                    out.append("\n").append(String.join("\t", values));
                    rowsWritten++;
                }
            }
            if (totalSheets > MAX_SHEETS) out.markTruncated();
            String text = out.toString();
            return new Extracted(filename, ext, mime, text, text.length(), totalSheets, out.truncated());
        }
    }

    private static Extracted extractPptx(Path file, String filename, String ext, String mime) throws IOException {
        requireMagic(file, new byte[]{'P', 'K', 0x03, 0x04}, "Invalid PPTX archive");
        ZipSecureFile.setMinInflateRatio(0.005);
        try (InputStream in = Files.newInputStream(file); XMLSlideShow show = new XMLSlideShow(in)) {
            List<XSLFSlide> slides = show.getSlides();
            BoundedText out = new BoundedText(MAX_EXTRACTED_CHARS);
            for (int i = 0; i < slides.size() && !out.truncated(); i++) {
                XSLFSlide slide = slides.get(i);
                List<String> lines = new ArrayList<>();
                for (XSLFShape shape : slide.getShapes()) {
                    if (shape instanceof XSLFTextShape textShape) {
                        String t = normalizeLineEndings(textShape.getText()).trim();
                        if (!t.isEmpty()) lines.add(t);
                    } else if (shape instanceof XSLFTable table) {
                        for (XSLFTableRow row : table.getRows()) {
                            List<String> cells = new ArrayList<>();
                            for (XSLFTableCell cell : row.getCells()) {
                                cells.add(normalizeLineEndings(cell.getText()).replace('\n', ' ').trim());
                            }
                            String rowLine = String.join(" | ", cells).trim();
                            if (!rowLine.isEmpty()) lines.add(rowLine);
                        }
                    }
                }
                if (lines.isEmpty()) continue;
                if (!out.isEmpty()) out.append("\n\n");
                out.append("--- Slide ").append(String.valueOf(i + 1)).append(" ---\n");
                out.append(String.join("\n", lines));
            }
            String text = out.toString();
            return new Extracted(filename, ext, mime, text, text.length(), slides.size(), out.truncated());
        }
    }

    private static void requireMagic(Path file, byte[] magic, String message) throws IOException {
        byte[] head = new byte[magic.length];
        try (InputStream in = Files.newInputStream(file)) {
            int read = in.readNBytes(head, 0, magic.length);
            if (read < magic.length) throw new IllegalArgumentException(message);
            for (int i = 0; i < magic.length; i++) {
                if (head[i] != magic[i]) throw new IllegalArgumentException(message);
            }
        }
    }

    private static String normalizeLineEndings(String text) {
        if (text == null || text.isEmpty()) return "";
        return text.replace("\r\n", "\n").replace('\r', '\n');
    }

    private static final class BoundedText {
        private final StringBuilder sb = new StringBuilder();
        private final int limit;
        private boolean truncated;

        BoundedText(int limit) {
            this.limit = limit;
        }

        boolean isEmpty() {
            return sb.isEmpty();
        }

        boolean truncated() {
            return truncated;
        }

        void markTruncated() {
            this.truncated = true;
        }

        BoundedText append(String value) {
            if (value == null || value.isEmpty() || truncated) return this;
            int remaining = limit - sb.length();
            if (remaining <= 0) {
                truncated = true;
                return this;
            }
            if (value.length() > remaining) {
                sb.append(value, 0, remaining);
                truncated = true;
            } else {
                sb.append(value);
            }
            return this;
        }

        @Override
        public String toString() {
            return sb.toString();
        }
    }
}
