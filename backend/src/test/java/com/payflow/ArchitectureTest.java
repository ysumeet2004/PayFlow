package com.payflow;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import org.springframework.web.bind.annotation.RestController;

@AnalyzeClasses(packages = "com.payflow", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    @ArchTest
    static final ArchRule sharedKernelDependsOnNoFeatureModule = noClasses()
            .that().resideInAPackage("com.payflow.shared..")
            .should().dependOnClassesThat().resideInAnyPackage(
                    "com.payflow.identity..", "com.payflow.access..", "com.payflow.tenancy..", "com.payflow.organization..",
                    "com.payflow.employee..", "com.payflow.compensation..", "com.payflow.payroll..", "com.payflow.attendance..",
                    "com.payflow.leave..", "com.payflow.payment..", "com.payflow.payslip..", "com.payflow.reporting..",
                    "com.payflow.notification..", "com.payflow.platform..", "com.payflow.audit..", "com.payflow.dashboard..");

    @ArchTest
    static final ArchRule modulesAreFreeOfCycles = slices().matching("com.payflow.(*)..").should().beFreeOfCycles();

    @ArchTest
    static final ArchRule controllersDoNotTouchJdbc = noClasses()
            .that().areAnnotatedWith(RestController.class)
            .should().dependOnClassesThat().resideInAnyPackage("org.springframework.jdbc..", "jakarta.persistence..");

    @ArchTest
    static final ArchRule controllersLiveInModules = classes()
            .that().areAnnotatedWith(RestController.class)
            .should().resideOutsideOfPackage("com.payflow.shared..");

    @ArchTest
    static final ArchRule noFloatingPointMoney = noClasses()
            .should().dependOnClassesThat().haveFullyQualifiedName("java.lang.Float")
            .orShould().dependOnClassesThat().haveFullyQualifiedName("java.lang.Double");
}
