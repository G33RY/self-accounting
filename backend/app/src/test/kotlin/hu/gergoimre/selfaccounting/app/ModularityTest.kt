package hu.gergoimre.selfaccounting.app

import org.junit.jupiter.api.Test
import org.springframework.modulith.core.ApplicationModules
import org.springframework.modulith.docs.Documenter

/** The module layout of docs/spring-platform-adoption.md §2.1: no cycles, only declared dependencies, only published types. */
class ModularityTest {
    private val modules = ApplicationModules.of(App::class.java)

    @Test
    fun `every module uses other modules only through what they publish and as declared`() {
        modules.verify()
    }

    @Test
    fun `the module diagrams and canvases are written into the build`() {
        Documenter(modules)
            .writeModulesAsPlantUml()
            .writeIndividualModulesAsPlantUml()
            .writeModuleCanvases()
    }
}
