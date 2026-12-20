package com.payflow.payslip;

import com.lowagie.text.Chunk;
import com.lowagie.text.Document;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.Phrase;
import com.lowagie.text.Rectangle;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfWriter;
import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
class PayslipRenderer {

    record Company(String name, String address) {
    }

    private static final Color INK = new Color(17, 24, 39);
    private static final Color MUTED = new Color(100, 116, 139);
    private static final Color LINE = new Color(226, 232, 240);
    private static final Color BAND = new Color(248, 250, 252);
    private static final Font TITLE = new Font(Font.HELVETICA, 16, Font.BOLD, INK);
    private static final Font LABEL = new Font(Font.HELVETICA, 8, Font.NORMAL, MUTED);
    private static final Font VALUE = new Font(Font.HELVETICA, 9.5f, Font.NORMAL, INK);
    private static final Font STRONG = new Font(Font.HELVETICA, 9.5f, Font.BOLD, INK);
    private static final Font NET = new Font(Font.HELVETICA, 13, Font.BOLD, INK);
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);

    @SuppressWarnings("unchecked")
    byte[] render(Company company, Map<String, Object> snapshot, int versionNo) {
        Map<String, Object> employee = (Map<String, Object>) snapshot.get("employee");
        Map<String, Object> period = (Map<String, Object>) snapshot.get("period");
        Map<String, Object> days = (Map<String, Object>) snapshot.get("days");
        Map<String, Object> totals = (Map<String, Object>) snapshot.get("totals");
        Map<String, Object> bank = (Map<String, Object>) snapshot.getOrDefault("bank", Map.of());
        List<Map<String, Object>> lines = (List<Map<String, Object>>) snapshot.get("lines");
        String currency = String.valueOf(snapshot.get("currency"));
        LocalDate start = LocalDate.parse(String.valueOf(period.get("start")));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Document doc = new Document(PageSize.A4, 42, 42, 40, 40);
        PdfWriter.getInstance(doc, out);
        doc.addTitle("Payslip " + period.get("code") + " " + employee.get("code"));
        doc.addCreator("PayFlow");
        doc.open();
        PdfPTable head = new PdfPTable(new float[] {3, 2});
        head.setWidthPercentage(100);
        PdfPCell left = plain();
        left.addElement(new Paragraph(company.name(), TITLE));
        if (!company.address().isBlank()) {
            left.addElement(new Paragraph(company.address(), LABEL));
        }
        head.addCell(left);
        PdfPCell right = plain();
        Paragraph slip = new Paragraph("Payslip", STRONG);
        slip.setAlignment(Element.ALIGN_RIGHT);
        right.addElement(slip);
        Paragraph month = new Paragraph(start.getMonth().getDisplayName(java.time.format.TextStyle.FULL, Locale.ENGLISH) + " " + start.getYear(), VALUE);
        month.setAlignment(Element.ALIGN_RIGHT);
        right.addElement(month);
        head.addCell(right);
        doc.add(head);
        doc.add(spacer(10));
        PdfPTable info = new PdfPTable(4);
        info.setWidthPercentage(100);
        pair(info, "Employee", str(employee.get("name")));
        pair(info, "Employee code", str(employee.get("code")));
        pair(info, "Department", dash(employee.get("department")));
        pair(info, "Designation", dash(employee.get("designation")));
        pair(info, "Location", dash(employee.get("location")));
        pair(info, "Date of joining", date(employee.get("hireDate")));
        pair(info, "Bank account", bank.isEmpty() ? "-" : bank.get("bankName") + " XXXX" + bank.get("last4"));
        pair(info, "Pay date", date(period.get("paymentDate")));
        pair(info, "Paid days", plainNumber(days.get("payable")) + " of " + plainNumber(days.get("denominator")));
        pair(info, "Loss of pay days", plainNumber(days.get("lop")));
        pair(info, "Currency", currency);
        pair(info, "Payslip version", String.valueOf(versionNo));
        doc.add(info);
        doc.add(spacer(12));
        PdfPTable body = new PdfPTable(new float[] {3, 1.4f, 3, 1.4f});
        body.setWidthPercentage(100);
        header(body, "Earnings");
        header(body, "Amount");
        header(body, "Deductions");
        header(body, "Amount");
        List<Map<String, Object>> earnings = lines.stream().filter(l -> "EARNING".equals(l.get("type"))).toList();
        List<Map<String, Object>> deductions = lines.stream().filter(l -> "DEDUCTION".equals(l.get("type"))).toList();
        int rows = Math.max(earnings.size(), deductions.size());
        for (int i = 0; i < rows; i++) {
            row(body, i < earnings.size() ? earnings.get(i) : null, currency);
            row(body, i < deductions.size() ? deductions.get(i) : null, currency);
        }
        total(body, "Gross earnings", money(totals.get("gross"), currency));
        total(body, "Total deductions", money(totals.get("deductions"), currency));
        doc.add(body);
        doc.add(spacer(10));
        BigDecimal rounding = new BigDecimal(str(totals.get("rounding")));
        PdfPTable net = new PdfPTable(new float[] {3, 2});
        net.setWidthPercentage(100);
        PdfPCell netLabel = band();
        netLabel.addElement(new Paragraph("Net pay", STRONG));
        netLabel.addElement(new Paragraph(NumberWords.amount(new BigDecimal(str(totals.get("net"))), currency), LABEL));
        if (rounding.signum() != 0) {
            netLabel.addElement(new Paragraph("Includes rounding adjustment of " + money(totals.get("rounding"), currency), LABEL));
        }
        net.addCell(netLabel);
        PdfPCell netValue = band();
        Paragraph amount = new Paragraph(money(totals.get("net"), currency), NET);
        amount.setAlignment(Element.ALIGN_RIGHT);
        netValue.addElement(amount);
        net.addCell(netValue);
        doc.add(net);
        List<Map<String, Object>> employer = lines.stream().filter(l -> "EMPLOYER_CONTRIBUTION".equals(l.get("type"))).toList();
        if (!employer.isEmpty()) {
            doc.add(spacer(10));
            PdfPTable contrib = new PdfPTable(new float[] {3, 1.4f});
            contrib.setWidthPercentage(50);
            contrib.setHorizontalAlignment(Element.ALIGN_LEFT);
            header(contrib, "Employer contributions");
            header(contrib, "Amount");
            employer.forEach(l -> row(contrib, l, currency));
            doc.add(contrib);
        }
        doc.add(spacer(18));
        doc.add(new Paragraph("This is a computer-generated payslip and does not need a signature.", LABEL));
        doc.close();
        return out.toByteArray();
    }

    private static PdfPCell plain() {
        PdfPCell cell = new PdfPCell();
        cell.setBorder(Rectangle.NO_BORDER);
        cell.setPadding(0);
        return cell;
    }

    private static PdfPCell band() {
        PdfPCell cell = new PdfPCell();
        cell.setBorder(Rectangle.NO_BORDER);
        cell.setBackgroundColor(BAND);
        cell.setPadding(10);
        return cell;
    }

    private static void pair(PdfPTable table, String label, String value) {
        PdfPCell cell = new PdfPCell();
        cell.setBorder(Rectangle.BOTTOM);
        cell.setBorderColor(LINE);
        cell.setPaddingBottom(6);
        cell.addElement(new Paragraph(label, LABEL));
        cell.addElement(new Paragraph(value, VALUE));
        table.addCell(cell);
    }

    private static void header(PdfPTable table, String text) {
        PdfPCell cell = new PdfPCell(new Phrase(text, LABEL));
        cell.setBorder(Rectangle.BOTTOM);
        cell.setBorderColor(LINE);
        cell.setPadding(5);
        if ("Amount".equals(text)) {
            cell.setHorizontalAlignment(Element.ALIGN_RIGHT);
        }
        table.addCell(cell);
    }

    private static void row(PdfPTable table, Map<String, Object> line, String currency) {
        PdfPCell name = new PdfPCell(new Phrase(line == null ? "" : str(line.get("name")), VALUE));
        PdfPCell value = new PdfPCell(new Phrase(line == null ? "" : money(line.get("amount"), currency), VALUE));
        for (PdfPCell c : List.of(name, value)) {
            c.setBorder(Rectangle.NO_BORDER);
            c.setPadding(5);
        }
        value.setHorizontalAlignment(Element.ALIGN_RIGHT);
        table.addCell(name);
        table.addCell(value);
    }

    private static void total(PdfPTable table, String label, String amount) {
        PdfPCell name = new PdfPCell(new Phrase(label, STRONG));
        PdfPCell value = new PdfPCell(new Phrase(amount, STRONG));
        for (PdfPCell c : List.of(name, value)) {
            c.setBorder(Rectangle.TOP);
            c.setBorderColor(LINE);
            c.setPadding(5);
        }
        value.setHorizontalAlignment(Element.ALIGN_RIGHT);
        table.addCell(name);
        table.addCell(value);
    }

    private static Paragraph spacer(float height) {
        Paragraph p = new Paragraph(new Chunk(" "));
        p.setSpacingAfter(height);
        return p;
    }

    static String money(Object value, String currency) {
        BigDecimal amount = new BigDecimal(str(value));
        if ("INR".equals(currency)) {
            return currency + " " + indianGrouping(amount);
        }
        return currency + " " + new DecimalFormat("#,##0.00", DecimalFormatSymbols.getInstance(Locale.ENGLISH)).format(amount);
    }

    private static String indianGrouping(BigDecimal amount) {
        String plain = amount.abs().setScale(2, java.math.RoundingMode.HALF_UP).toPlainString();
        String whole = plain.substring(0, plain.indexOf('.'));
        String fraction = plain.substring(plain.indexOf('.'));
        if (whole.length() > 3) {
            String last3 = whole.substring(whole.length() - 3);
            String rest = whole.substring(0, whole.length() - 3);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < rest.length(); i++) {
                if (i > 0 && (rest.length() - i) % 2 == 0) {
                    sb.append(',');
                }
                sb.append(rest.charAt(i));
            }
            whole = sb + "," + last3;
        }
        return (amount.signum() < 0 ? "-" : "") + whole + fraction;
    }

    private static String plainNumber(Object value) {
        return new BigDecimal(str(value)).stripTrailingZeros().toPlainString();
    }

    private static String date(Object value) {
        String s = str(value);
        return s.isBlank() ? "-" : LocalDate.parse(s).format(DATE);
    }

    private static String dash(Object value) {
        String s = str(value);
        return s.isBlank() ? "-" : s;
    }

    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value);
    }
}
