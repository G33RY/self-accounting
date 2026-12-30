package hu.gergoimre.selfaccounting.app.profile

import hu.gergoimre.selfaccounting.app.ModuleTest
import hu.gergoimre.selfaccounting.app.TestProfiles
import hu.gergoimre.selfaccounting.app.platform.common.Json
import hu.gergoimre.selfaccounting.app.platform.i18n.OwnerLanguageStore
import hu.gergoimre.selfaccounting.app.platform.web.IfMatch
import hu.gergoimre.selfaccounting.app.profile.api.ProfileService
import hu.gergoimre.selfaccounting.app.profile.api.SubmittedFilings
import hu.gergoimre.selfaccounting.app.profile.events.ProfileChanged
import hu.gergoimre.selfaccounting.app.profile.web.ProfileUpdate
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.modulith.test.ApplicationModuleTest
import org.springframework.modulith.test.Scenario
import org.springframework.test.context.bean.override.mockito.MockitoBean

@ApplicationModuleTest(ApplicationModuleTest.BootstrapMode.ALL_DEPENDENCIES)
@MockitoBean(types = [OwnerLanguageStore::class, SubmittedFilings::class])
class ProfileModuleTest : ModuleTest() {
    @Autowired
    lateinit var profiles: ProfileService

    @Autowired
    lateinit var json: Json

    @Test
    fun `every saved profile version is announced with its number`(scenario: Scenario) {
        val update = json.read<ProfileUpdate>(TestProfiles.json())
        // The first save, as the profile page sends it: without If-Match, as there is no version yet.
        val firstSave = IfMatch(MockHttpServletRequest())

        scenario
            .stimulate(Runnable { profiles.save(update.profile, update.reason, "owner", firstSave) })
            .andWaitForEventOfType(ProfileChanged::class.java)
            .toArriveAndVerify { event -> event.profileVersion shouldBe 1 }
    }
}
