package com.payflow.employee.importing;

import com.payflow.shared.error.ApiException;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVPrinter;
import org.apache.commons.csv.CSVRecord;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Component;

@Component
public class ImportFileParser {

    public enum Format { CSV, XLSX }

    public record Parsed(Format format, List<Map<String, String>> rows) {
    }

    public static final List<String> COLUMNS = List.of("employee_code", "first_name", "last_name", "email", "phone", "date_of_birth",
            "employment_type", "hire_date", "department", "designation", "location", "manager_code", "monthly_ctc");

    public static final int MAX_BYTES = 2 * 1024 * 1024;
    public static final int MAX_ROWS = 2000;

    private static final List<String> SAMPLE = List.of("", "Asha", "Verma", "asha.verma@example.com", "+91 98765 43210", "1994-06-15",
            "FULL_TIME", "2026-01-05", "Engineering", "Software Engineer", "Head Office", "", "85000");

    public Parsed parse(String fileName, byte[] bytes) {
        return parse(fileName, bytes, COLUMNS, List.of("first_name", "last_name", "email"));
    }

    public Parsed parse(String fileName, byte[] bytes, List<String> columns, List<String> required) {
        if (bytes.length == 0) {
            throw ApiException.validation("file", "is empty");
        }
        if (bytes.length > MAX_BYTES) {
            throw ApiException.validation("file", "must be 2 MB or smaller");
        }
        String name = fileName == null ? "" : fileName.toLowerCase(Locale.ROOT);
        boolean zip = bytes.length > 3 && bytes[0] == 'P' && bytes[1] == 'K' && bytes[2] == 3 && bytes[3] == 4;
        if (name.endsWith(".xlsx")) {
            if (!zip) {
                throw ApiException.validation("file", "is not a valid .xlsx workbook");
            }
            return new Parsed(Format.XLSX, readXlsx(bytes, columns, required));
        }
        if (name.endsWith(".csv")) {
            if (zip) {
                throw ApiException.validation("file", "looks like a workbook; rename it to .xlsx");
            }
            return new Parsed(Format.CSV, readCsv(bytes, columns, required));
        }
        throw ApiException.validation("file", "must be a .csv or .xlsx file");
    }

    public byte[] template(Format format) {
        return template(format, COLUMNS, SAMPLE);
    }

    public byte[] template(Format format, List<String> columns, List<String> sample) {
        try {
            if (format == Format.CSV) {
                StringBuilder out = new StringBuilder();
                try (CSVPrinter printer = new CSVPrinter(out, CSVFormat.DEFAULT)) {
                    printer.printRecord(columns);
                    printer.printRecord(sample);
                }
                return out.toString().getBytes(StandardCharsets.UTF_8);
            }
            try (Workbook workbook = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                Sheet sheet = workbook.createSheet("Employees");
                Row header = sheet.createRow(0);
                Row sampleRow = sheet.createRow(1);
                for (int i = 0; i < columns.size(); i++) {
                    header.createCell(i).setCellValue(columns.get(i));
                    sampleRow.createCell(i).setCellValue(sample.get(i));
                    sheet.setColumnWidth(i, 18 * 256);
                }
                workbook.write(out);
                return out.toByteArray();
            }
        } catch (IOException e) {
            throw new IllegalStateException("Template generation failed", e);
        }
    }

    private List<Map<String, String>> readCsv(byte[] bytes, List<String> columns, List<String> required) {
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            throw ApiException.validation("file", "must be UTF-8 encoded text");
        }
        if (text.indexOf('\0') >= 0) {
            throw ApiException.validation("file", "is not a text file");
        }
        if (text.startsWith("\uFEFF")) {
            text = text.substring(1);
        }
        CSVFormat format = CSVFormat.DEFAULT.builder().setHeader().setSkipHeaderRecord(true).setIgnoreEmptyLines(true)
                .setTrim(true).setAllowMissingColumnNames(true).get();
        try (CSVParser parser = CSVParser.parse(new StringReader(text), format)) {
            List<String> headers = normalizeHeaders(parser.getHeaderNames(), required);
            List<Map<String, String>> rows = new ArrayList<>();
            for (CSVRecord record : parser) {
                if (rows.size() >= MAX_ROWS) {
                    throw ApiException.validation("file", "has more than " + MAX_ROWS + " rows");
                }
                Map<String, String> row = new LinkedHashMap<>();
                for (int i = 0; i < headers.size() && i < record.size(); i++) {
                    put(row, headers.get(i), record.get(i), columns);
                }
                if (!row.isEmpty()) {
                    rows.add(row);
                }
            }
            return rows;
        } catch (IOException | IllegalArgumentException | IllegalStateException e) {
            throw ApiException.validation("file", "could not be read as CSV");
        }
    }

    private List<Map<String, String>> readXlsx(byte[] bytes, List<String> columns, List<String> required) {
        DataFormatter formatter = new DataFormatter(Locale.ROOT);
        try (Workbook workbook = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            if (workbook.getNumberOfSheets() == 0) {
                throw ApiException.validation("file", "has no sheets");
            }
            Sheet sheet = workbook.getSheetAt(0);
            Row headerRow = sheet.getRow(sheet.getFirstRowNum());
            if (headerRow == null) {
                throw ApiException.validation("file", "has no header row");
            }
            List<String> raw = new ArrayList<>();
            for (int i = 0; i < headerRow.getLastCellNum(); i++) {
                Cell cell = headerRow.getCell(i);
                raw.add(cell == null ? "" : formatter.formatCellValue(cell));
            }
            List<String> headers = normalizeHeaders(raw, required);
            List<Map<String, String>> rows = new ArrayList<>();
            for (int r = headerRow.getRowNum() + 1; r <= sheet.getLastRowNum(); r++) {
                Row row = sheet.getRow(r);
                if (row == null) {
                    continue;
                }
                Map<String, String> values = new LinkedHashMap<>();
                for (int i = 0; i < headers.size(); i++) {
                    Cell cell = row.getCell(i);
                    if (cell != null) {
                        put(values, headers.get(i), cellText(cell, formatter), columns);
                    }
                }
                if (values.isEmpty()) {
                    continue;
                }
                if (rows.size() >= MAX_ROWS) {
                    throw ApiException.validation("file", "has more than " + MAX_ROWS + " rows");
                }
                rows.add(values);
            }
            return rows;
        } catch (IOException | RuntimeException e) {
            if (e instanceof ApiException api) {
                throw api;
            }
            throw ApiException.validation("file", "could not be read as an .xlsx workbook");
        }
    }

    private static String cellText(Cell cell, DataFormatter formatter) {
        if (cell.getCellType() == CellType.NUMERIC && DateUtil.isCellDateFormatted(cell)) {
            return cell.getLocalDateTimeCellValue().toLocalDate().format(DateTimeFormatter.ISO_LOCAL_DATE);
        }
        if (cell.getCellType() == CellType.FORMULA) {
            return "";
        }
        return formatter.formatCellValue(cell);
    }

    private static List<String> normalizeHeaders(List<String> raw, List<String> required) {
        List<String> headers = new ArrayList<>();
        for (String h : raw) {
            headers.add(h == null ? "" : h.trim().toLowerCase(Locale.ROOT).replaceAll("[\\s-]+", "_"));
        }
        if (!headers.containsAll(required)) {
            throw ApiException.validation("file", "header row must include " + String.join(", ", required) + "; download the template");
        }
        return headers;
    }

    private static void put(Map<String, String> row, String header, String value, List<String> columns) {
        if (columns.contains(header) && value != null && !value.isBlank()) {
            row.put(header, value.trim());
        }
    }
}
