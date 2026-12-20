package com.payflow.payroll.settings;

import java.util.List;

public record PayrollSettingsOverview(PayrollSettingsView active, PayrollSettingsView draft, List<PayrollSettingsView> history) {
}
