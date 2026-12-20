package com.payflow.report;

import com.lowagie.text.Document;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.Phrase;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfWriter;
import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVPrinter;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Component;

@Component
class ReportWriter {

    record Output(byte[] content, String contentType, String extension) {
    }

    Output write(ReportTable table, String format) {
        return switch (format) {
            case "CSV" -> new Output(csv(table), "text/csv", "csv");
            case "XLSX" -> new Output(xlsx(table), "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "xlsx");
            case "PDF" -> new Output(pdf(table), "application/pdf", "pdf");
            default -> throw new IllegalArgumentException(format);
        };
    }

    private byte[] csv(ReportTable table) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (CSVPrinter printer = new CSVPrinter(new OutputStreamWriter(out, StandardCharsets.UTF_8),
                CSVFormat.DEFAULT.builder().setHeader(table.columns().toArray(String[]::new)).get())) {
            for (var row : table.rows()) {
                printer.printRecord(row.stream().map(ReportWriter::csvCell).toList());
            }
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return out.toByteArray();
    }

    private byte[] xlsx(ReportTable table) {
        try (XSSFWorkbook book = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = book.createSheet("Report");
            CellStyle bold = book.createCellStyle();
            var font = book.createFont();
            font.setBold(true);
            bold.setFont(font);
            CellStyle money = book.createCellStyle();
            money.setDataFormat(book.createDataFormat().getFormat("#,##0.00"));
            CellStyle date = book.createCellStyle();
            date.setDataFormat(book.createDataFormat().getFormat("yyyy-mm-dd"));
            Row header = sheet.createRow(0);
            for (int i = 0; i < table.columns().size(); i++) {
                Cell cell = header.createCell(i);
                cell.setCellValue(table.columns().get(i));
                cell.setCellStyle(bold);
            }
            int r = 1;
            for (var values : table.rows()) {
                Row row = sheet.createRow(r++);
                for (int i = 0; i < values.size(); i++) {
                    Object v = values.get(i);
                    Cell cell = row.createCell(i);
                    if (v instanceof BigDecimal d) {
                        cell.setCellValue(d.doubleValue());
                        cell.setCellStyle(money);
                    } else if (v instanceof Number n) {
                        cell.setCellValue(n.longValue());
                    } else if (v instanceof LocalDate d) {
                        cell.setCellValue(d);
                        cell.setCellStyle(date);
                    } else if (v != null) {
                        cell.setCellValue(v.toString());
                    }
                }
            }
            sheet.createFreezePane(0, 1);
            for (int i = 0; i < table.columns().size(); i++) {
                sheet.setColumnWidth(i, Math.min(60, Math.max(12, table.columns().get(i).length() + 4)) * 256);
            }
            book.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private byte[] pdf(ReportTable table) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Document doc = new Document(table.columns().size() > 6 ? PageSize.A4.rotate() : PageSize.A4, 28, 28, 32, 32);
        PdfWriter.getInstance(doc, out);
        doc.open();
        Font title = new Font(Font.HELVETICA, 14, Font.BOLD, new Color(17, 24, 39));
        Font sub = new Font(Font.HELVETICA, 9, Font.NORMAL, new Color(107, 114, 128));
        Font head = new Font(Font.HELVETICA, 8, Font.BOLD, Color.WHITE);
        Font body = new Font(Font.HELVETICA, 8, Font.NORMAL, new Color(31, 41, 55));
        doc.add(new Paragraph(table.title(), title));
        Paragraph subtitle = new Paragraph(table.subtitle(), sub);
        subtitle.setSpacingAfter(10);
        doc.add(subtitle);
        PdfPTable grid = new PdfPTable(table.columns().size());
        grid.setWidthPercentage(100);
        grid.setHeaderRows(1);
        for (String c : table.columns()) {
            PdfPCell cell = new PdfPCell(new Phrase(c, head));
            cell.setBackgroundColor(new Color(31, 41, 55));
            cell.setPadding(4);
            cell.setBorderColor(new Color(229, 231, 235));
            grid.addCell(cell);
        }
        int i = 0;
        for (var row : table.rows()) {
            Color shade = i++ % 2 == 0 ? Color.WHITE : new Color(249, 250, 251);
            for (Object v : row) {
                PdfPCell cell = new PdfPCell(new Phrase(v == null ? "" : v instanceof BigDecimal d ? d.toPlainString() : v.toString(), body));
                cell.setPadding(3.5f);
                cell.setBackgroundColor(shade);
                cell.setBorderColor(new Color(229, 231, 235));
                if (v instanceof Number) {
                    cell.setHorizontalAlignment(Element.ALIGN_RIGHT);
                }
                grid.addCell(cell);
            }
        }
        if (table.rows().isEmpty()) {
            PdfPCell cell = new PdfPCell(new Phrase("No data for the selected filters", body));
            cell.setColspan(table.columns().size());
            cell.setPadding(8);
            grid.addCell(cell);
        }
        doc.add(grid);
        doc.close();
        return out.toByteArray();
    }

    private static Object csvCell(Object v) {
        if (v == null) {
            return "";
        }
        if (v instanceof BigDecimal d) {
            return d.toPlainString();
        }
        String s = v.toString();
        return !s.isEmpty() && !(v instanceof Number) && "=+-@\t\r".indexOf(s.charAt(0)) >= 0 ? "'" + s : s;
    }
}
