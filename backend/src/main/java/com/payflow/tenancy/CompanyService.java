package com.payflow.tenancy;

import com.payflow.audit.AuditService;
import com.payflow.shared.error.ApiException;
import com.payflow.tenancy.dto.CompanyDetailsRequest;
import com.payflow.tenancy.dto.CompanyResponse;
import java.time.DateTimeException;
import java.time.ZoneId;
import java.util.Currency;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CompanyService {

    private static final Set<String> COUNTRIES = Set.of(Locale.getISOCountries());

    private final CompanyRepository companies;
    private final OnboardingService onboarding;
    private final AuditService audit;

    public CompanyService(CompanyRepository companies, OnboardingService onboarding, AuditService audit) {
        this.companies = companies;
        this.onboarding = onboarding;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public CompanyResponse get(UUID companyId) {
        return companies.find(companyId).orElseThrow(() -> ApiException.notFound("Company"));
    }

    @Transactional
    public CompanyResponse updateDetails(UUID companyId, CompanyDetailsRequest request) {
        validate(request);
        CompanyResponse before = get(companyId);
        if (!before.currency().equals(request.currency()) && companies.hasPayrollRuns(companyId)) {
            throw ApiException.conflict("CURRENCY_LOCKED", "Currency cannot change after payroll has been run");
        }
        long expected = com.payflow.shared.api.Versions.require(request.version());
        if (!companies.updateDetails(companyId, request, expected)) {
            throw ApiException.conflict("STALE_UPDATE", "The company was changed by someone else; reload and try again");
        }
        CompanyResponse after = get(companyId);
        audit.record("COMPANY_UPDATED", "COMPANY", companyId, AuditService.change(snapshot(before), snapshot(after)), null);
        onboarding.markCompleted(companyId, OnboardingStep.COMPANY_DETAILS);
        return get(companyId);
    }

    private static void validate(CompanyDetailsRequest request) {
        if (!COUNTRIES.contains(request.countryCode())) {
            throw ApiException.validation("countryCode", "is not an ISO 3166 country code");
        }
        try {
            Currency.getInstance(request.currency());
        } catch (IllegalArgumentException ex) {
            throw ApiException.validation("currency", "is not an ISO 4217 currency code");
        }
        try {
            ZoneId.of(request.timezone());
        } catch (DateTimeException ex) {
            throw ApiException.validation("timezone", "is not a valid IANA time zone");
        }
    }

    private static Map<String, Object> snapshot(CompanyResponse c) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("displayName", c.displayName());
        map.put("legalName", c.legalName());
        map.put("industry", c.industry());
        map.put("sizeBand", c.sizeBand());
        map.put("countryCode", c.countryCode());
        map.put("currency", c.currency());
        map.put("timezone", c.timezone());
        map.put("financialYearStartMonth", c.financialYearStartMonth());
        map.put("city", c.city());
        map.put("state", c.state());
        map.put("registrationNumber", c.registrationNumber());
        return map;
    }
}
