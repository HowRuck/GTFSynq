package org.example.gtfsynq.ui;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import org.junit.jupiter.api.Test;

/// The console's layering, asserted against the compiled classes.
///
/// Vaadin's recommended shape is a view plus an application service, with a ViewModel only where
/// the view's own state is worth testing. That shape only stays true if the dependencies point one
/// way, and a single import is enough to break it: a component that takes the gRPC client is not
/// reusable and cannot be tested without a backend, and a ViewModel that takes a component cannot
/// be tested without a UI.
///
/// Each rule reads the bytecode the build produces, so it sees generic signatures and annotations
/// that a review of the import block can miss.
class ArchitectureTest {

    private static final JavaClasses UI = new ClassFileImporter().importPackages("org.example.gtfsynq.ui");

    /// The transport is the client's business: stubs, deadlines and gRPC status codes stay behind
    /// `GtfsQueryClient`, which turns them into pages, exceptions and messages.
    @Test
    void onlyTheClientUsesTheGrpcTransport() {
        noClasses()
                .that()
                .resideOutsideOfPackage("..ui.client..")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage("io.grpc..", "io.quarkus.grpc..")
                .because("views and components work with the application service, never with stubs")
                .check(UI);
    }

    /// Components render what they are given. They take the ports in `ui.data`, so a grid can be
    /// tested with a fake page source and does not start a backend by existing.
    @Test
    void componentsWorkThroughPorts() {
        noClasses()
                .that()
                .resideInAPackage("..ui.component..")
                .should()
                .dependOnClassesThat()
                .resideInAPackage("..ui.client..")
                .because("a component that takes the application service cannot be rendered without one")
                .check(UI);
    }

    /// The ViewModel is the testable half of a complex view: no components means no UI, no session
    /// and no `UI.access()`, which is what lets its rules be unit tests.
    @Test
    void viewModelsHaveNoComponents() {
        noClasses()
                .that()
                .resideInAPackage("..ui.viewmodel..")
                .should()
                .dependOnClassesThat()
                .resideInAPackage("com.vaadin.flow.component..")
                .because("the ViewModel owns state and rules, and the view owns everything rendered")
                .check(UI);
    }

    /// The value types and ports every layer shares: no UI, no transport, no client, and no
    /// generated protocol message. A schema change then stops at the client that maps it.
    @Test
    void sharedDataIsPlainValues() {
        noClasses()
                .that()
                .resideInAPackage("..ui.data..")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage("com.vaadin.flow..", "io.grpc..", "..ui.client..", "..shared.protocol..")
                .because("a port every layer implements must not pull a layer into its implementers")
                .check(UI);
    }

    /// Formatting helpers are about text and time, not about the backend.
    @Test
    void formattingDoesNotReachTheBackend() {
        noClasses()
                .that()
                .resideInAPackage("..ui.format..")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage("..ui.client..", "io.grpc..")
                .because("a rule that decides what a value means is testable on its own")
                .check(UI);
    }

    /// A component is composed by a view, never the other way round.
    @Test
    void componentsDoNotKnowViews() {
        noClasses()
                .that()
                .resideInAPackage("..ui.component..")
                .should()
                .dependOnClassesThat()
                .resideInAPackage("..ui.view..")
                .because("reuse is the point of a component")
                .check(UI);
    }
}
