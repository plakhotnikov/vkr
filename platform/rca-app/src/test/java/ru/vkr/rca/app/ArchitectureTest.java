package ru.vkr.rca.app;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.Architectures.layeredArchitecture;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

/** Слои и направление зависимостей: api → application → diagnosis, infrastructure, storage → domain. */
@AnalyzeClasses(packages = "ru.vkr.rca.app", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    @ArchTest
    static final ArchRule LAYERS = layeredArchitecture().consideringOnlyDependenciesInLayers()
            .layer("api").definedBy("..app.api..")
            .layer("application").definedBy("..app.application..")
            .layer("diagnosis").definedBy("..app.diagnosis..")
            .layer("infrastructure").definedBy("..app.infrastructure..")
            .layer("storage").definedBy("..app.storage..")
            .layer("domain").definedBy("..app.domain..")
            .whereLayer("api").mayNotBeAccessedByAnyLayer()
            .whereLayer("application").mayOnlyBeAccessedByLayers("api")
            .whereLayer("storage").mayOnlyBeAccessedByLayers("application")
            .whereLayer("infrastructure").mayOnlyBeAccessedByLayers("application")
            .whereLayer("diagnosis").mayOnlyBeAccessedByLayers("application", "infrastructure");

    @ArchTest
    static final ArchRule NO_CYCLES = slices().matching("ru.vkr.rca.app.(**)").should().beFreeOfCycles();

    @ArchTest
    static final ArchRule DOMAIN_IS_PLAIN = noClasses().that().resideInAPackage("..app.domain..").should().dependOnClassesThat()
            .resideInAnyPackage("org.springframework..", "io.modelcontextprotocol..", "java.sql..");

    @ArchTest
    static final ArchRule SQL_ONLY_IN_STORAGE = noClasses().that().resideOutsideOfPackage("..app.storage..").should().dependOnClassesThat()
            .resideInAnyPackage("org.springframework.jdbc..", "java.sql..");
}
