package com.payflow.payroll.run;

import java.util.UUID;

public record PayrollRunFinalized(UUID companyId, UUID runId, UUID periodId, UUID actorUserId, String publishPayslipsOn) {
}
