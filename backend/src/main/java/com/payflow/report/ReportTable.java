package com.payflow.report;

import java.util.List;

public record ReportTable(String title, String subtitle, List<String> columns, List<List<Object>> rows, int dataRows) {

    public ReportTable(String title, String subtitle, List<String> columns, List<List<Object>> rows) {
        this(title, subtitle, columns, rows, rows.size());
    }

    public ReportTable withTotals(List<Object> total) {
        if (total.isEmpty()) {
            return this;
        }
        List<List<Object>> all = new java.util.ArrayList<>(rows);
        all.add(total);
        return new ReportTable(title, subtitle, columns, all, rows.size());
    }
}
