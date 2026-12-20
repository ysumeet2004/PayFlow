package com.payflow.payroll.run;

import com.payflow.payroll.period.PayrollPeriodService;
import com.payflow.payroll.period.PayrollPeriodService.CreateRequest;
import com.payflow.payroll.period.PayrollPeriodService.PeriodView;
import com.payflow.payroll.period.PayrollPeriodService.Readiness;
import com.payflow.payroll.period.PayrollPeriodService.UpdateRequest;
import com.payflow.payroll.period.VariableInputService;
import com.payflow.payroll.period.VariableInputService.DecisionRequest;
import com.payflow.payroll.period.VariableInputService.InputRequest;
import com.payflow.payroll.period.VariableInputService.InputView;
import com.payflow.payroll.run.PayrollRunService.DepartmentTotal;
import com.payflow.payroll.run.PayrollRunService.EventView;
import com.payflow.payroll.run.PayrollRunService.ExceptionView;
import com.payflow.payroll.run.PayrollRunService.ResultDetail;
import com.payflow.payroll.run.PayrollRunService.ResultSummary;
import com.payflow.payroll.run.PayrollRunService.RunView;
import com.payflow.shared.api.ApiResponse;
import com.payflow.shared.security.CurrentUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class PayrollController {

    public record VersionRequest(@NotNull Long version) {
    }

    public record CommentRequest(@Size(max = 500) String comment, @NotNull Long version) {
    }

    public record NoteRequest(@Size(max = 500) String note, @NotNull Long version) {
    }

    public record ReasonRequest(@Size(max = 500) String reason, @NotNull Long version) {
    }

    public record RunRequest(String runType) {
    }

    private final PayrollPeriodService periods;
    private final VariableInputService inputs;
    private final PayrollRunService runs;

    public PayrollController(PayrollPeriodService periods, VariableInputService inputs, PayrollRunService runs) {
        this.periods = periods;
        this.inputs = inputs;
        this.runs = runs;
    }

    @GetMapping("/payroll-periods")
    @PreAuthorize("hasAuthority('payroll_period:read')")
    public ApiResponse<List<PeriodView>> periods() {
        return ApiResponse.ok(periods.list(CurrentUser.companyId()));
    }

    @PostMapping("/payroll-periods")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('payroll_period:manage')")
    public ApiResponse<PeriodView> createPeriod(@Valid @RequestBody CreateRequest request) {
        return ApiResponse.ok("Payroll period created", periods.create(CurrentUser.companyId(), CurrentUser.userId(), request));
    }

    @GetMapping("/payroll-periods/{id}")
    @PreAuthorize("hasAuthority('payroll_period:read')")
    public ApiResponse<PeriodView> period(@PathVariable UUID id) {
        return ApiResponse.ok(periods.get(CurrentUser.companyId(), id));
    }

    @PutMapping("/payroll-periods/{id}")
    @PreAuthorize("hasAuthority('payroll_period:manage')")
    public ApiResponse<PeriodView> updatePeriod(@PathVariable UUID id, @Valid @RequestBody UpdateRequest request) {
        return ApiResponse.ok("Payroll period updated", periods.update(CurrentUser.companyId(), id, request));
    }

    @GetMapping("/payroll-periods/{id}/readiness")
    @PreAuthorize("hasAuthority('payroll_period:read')")
    public ApiResponse<Readiness> readiness(@PathVariable UUID id) {
        return ApiResponse.ok(periods.readiness(CurrentUser.companyId(), id));
    }

    @PostMapping("/payroll-periods/{id}/lock")
    @PreAuthorize("hasAuthority('payroll_period:manage')")
    public ApiResponse<PeriodView> lock(@PathVariable UUID id, @Valid @RequestBody VersionRequest request) {
        return ApiResponse.ok("Payroll period locked", periods.lock(CurrentUser.companyId(), CurrentUser.userId(), id, request.version()));
    }

    @PostMapping("/payroll-periods/{id}/unlock")
    @PreAuthorize("hasAuthority('payroll_period:manage')")
    public ApiResponse<PeriodView> unlock(@PathVariable UUID id, @Valid @RequestBody VersionRequest request) {
        return ApiResponse.ok("Payroll period unlocked", periods.unlock(CurrentUser.companyId(), id, request.version()));
    }

    @DeleteMapping("/payroll-periods/{id}")
    @PreAuthorize("hasAuthority('payroll_period:manage')")
    public ApiResponse<Void> deletePeriod(@PathVariable UUID id, @RequestParam long version) {
        periods.delete(CurrentUser.companyId(), id, version);
        return ApiResponse.ok("Payroll period deleted", null);
    }

    @GetMapping("/payroll-periods/{id}/inputs")
    @PreAuthorize("hasAnyAuthority('payroll_input:manage', 'payroll_run:read')")
    public ApiResponse<List<InputView>> inputs(@PathVariable UUID id) {
        return ApiResponse.ok(inputs.list(CurrentUser.companyId(), id));
    }

    @PostMapping("/payroll-periods/{id}/inputs")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('payroll_input:manage')")
    public ApiResponse<InputView> createInput(@PathVariable UUID id, @Valid @RequestBody InputRequest request) {
        return ApiResponse.ok("Payroll input added", inputs.create(CurrentUser.get(), id, request));
    }

    @PutMapping("/payroll-inputs/{id}")
    @PreAuthorize("hasAuthority('payroll_input:manage')")
    public ApiResponse<InputView> updateInput(@PathVariable UUID id, @Valid @RequestBody InputRequest request) {
        return ApiResponse.ok("Payroll input updated", inputs.update(CurrentUser.get(), id, request));
    }

    @PostMapping("/payroll-inputs/{id}/{decision:approve|reject|cancel}")
    @PreAuthorize("hasAuthority('payroll_input:manage')")
    public ApiResponse<InputView> decideInput(@PathVariable UUID id, @PathVariable String decision,
            @Valid @RequestBody DecisionRequest request) {
        return ApiResponse.ok(inputs.decide(CurrentUser.get(), id, decision, request));
    }

    @GetMapping("/payroll-runs")
    @PreAuthorize("hasAuthority('payroll_run:read')")
    public ApiResponse<List<RunView>> runs(@RequestParam(required = false) UUID periodId) {
        return ApiResponse.ok(runs.list(CurrentUser.companyId(), periodId));
    }

    @PostMapping("/payroll-periods/{id}/runs")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('payroll_run:create')")
    public ApiResponse<RunView> createRun(@PathVariable UUID id, @RequestBody(required = false) RunRequest request) {
        return ApiResponse.ok("Payroll run created", runs.create(CurrentUser.get(), id, request == null ? null : request.runType()));
    }

    @GetMapping("/payroll-runs/{id}")
    @PreAuthorize("hasAuthority('payroll_run:read')")
    public ApiResponse<RunView> run(@PathVariable UUID id) {
        return ApiResponse.ok(runs.get(CurrentUser.companyId(), id));
    }

    @PostMapping("/payroll-runs/{id}/calculate")
    @PreAuthorize("hasAuthority('payroll_run:calculate')")
    public ApiResponse<RunView> calculate(@PathVariable UUID id, @Valid @RequestBody VersionRequest request) {
        return ApiResponse.ok("Payroll calculated", runs.calculate(CurrentUser.get(), id, request.version()));
    }

    @PostMapping("/payroll-runs/{id}/submit")
    @PreAuthorize("hasAuthority('payroll_run:submit')")
    public ApiResponse<RunView> submit(@PathVariable UUID id, @Valid @RequestBody VersionRequest request) {
        return ApiResponse.ok("Payroll submitted for approval", runs.submit(CurrentUser.get(), id, request.version()));
    }

    @PostMapping("/payroll-runs/{id}/withdraw")
    @PreAuthorize("hasAuthority('payroll_run:submit')")
    public ApiResponse<RunView> withdraw(@PathVariable UUID id, @Valid @RequestBody VersionRequest request) {
        return ApiResponse.ok("Payroll withdrawn", runs.withdraw(CurrentUser.get(), id, request.version()));
    }

    @PostMapping("/payroll-runs/{id}/{decision:approve|reject}")
    @PreAuthorize("hasAuthority('payroll_run:approve')")
    public ApiResponse<RunView> decide(@PathVariable UUID id, @PathVariable String decision, @Valid @RequestBody CommentRequest request) {
        boolean approve = "approve".equals(decision);
        return ApiResponse.ok(approve ? "Payroll approved" : "Payroll rejected",
                runs.decide(CurrentUser.get(), id, approve, request.comment(), request.version()));
    }

    @PostMapping("/payroll-runs/{id}/finalize")
    @PreAuthorize("hasAuthority('payroll_run:finalize')")
    public ApiResponse<RunView> finalizeRun(@PathVariable UUID id, @Valid @RequestBody VersionRequest request) {
        return ApiResponse.ok("Payroll finalized", runs.finalizeRun(CurrentUser.get(), id, request.version()));
    }

    @PostMapping("/payroll-runs/{id}/void")
    @PreAuthorize("hasAuthority('payroll_run:create')")
    public ApiResponse<RunView> voidRun(@PathVariable UUID id, @Valid @RequestBody ReasonRequest request) {
        return ApiResponse.ok("Payroll run voided", runs.voidRun(CurrentUser.get(), id, request.reason(), request.version()));
    }

    @GetMapping("/payroll-runs/{id}/results")
    @PreAuthorize("hasAuthority('payroll_run:read')")
    public ApiResponse<List<ResultSummary>> results(@PathVariable UUID id) {
        return ApiResponse.ok(runs.results(CurrentUser.companyId(), id));
    }

    @GetMapping("/payroll-runs/{id}/results/{employeeId}")
    @PreAuthorize("hasAuthority('payroll_run:read')")
    public ApiResponse<ResultDetail> result(@PathVariable UUID id, @PathVariable UUID employeeId) {
        return ApiResponse.ok(runs.result(CurrentUser.companyId(), id, employeeId));
    }

    @GetMapping("/payroll-runs/{id}/exceptions")
    @PreAuthorize("hasAuthority('payroll_run:read')")
    public ApiResponse<List<ExceptionView>> exceptions(@PathVariable UUID id) {
        return ApiResponse.ok(runs.exceptions(CurrentUser.companyId(), id, null));
    }

    @PostMapping("/payroll-exceptions/{id}/acknowledge")
    @PreAuthorize("hasAuthority('payroll_run:calculate')")
    public ApiResponse<ExceptionView> acknowledge(@PathVariable UUID id, @Valid @RequestBody NoteRequest request) {
        return ApiResponse.ok("Warning acknowledged", runs.acknowledge(CurrentUser.get(), id, request.note(), request.version()));
    }

    @GetMapping("/payroll-runs/{id}/history")
    @PreAuthorize("hasAuthority('payroll_run:read')")
    public ApiResponse<List<EventView>> history(@PathVariable UUID id) {
        return ApiResponse.ok(runs.history(CurrentUser.companyId(), id));
    }

    @GetMapping("/payroll-runs/{id}/departments")
    @PreAuthorize("hasAuthority('payroll_run:read')")
    public ApiResponse<List<DepartmentTotal>> departments(@PathVariable UUID id) {
        return ApiResponse.ok(runs.byDepartment(CurrentUser.companyId(), id));
    }
}
