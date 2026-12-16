package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.HealthTilesView
import io.silencelen.andvari.core.app.HealthView
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** A page that draws every list of its view holds no quiet line for a list not drawn. */
class IphoneDeviceLinkBiometricTest {
    /** Attack: a quiet line left on the Health page where every list of the view is drawn. */
    @Test
    fun theHealthPageDrawsNoQuietLineForListsNotDrawn() {
        val crashes = Crashes()
        val api = fake(FakeScene.VAULTS)
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        m.onSnapshot(api.snapshot)
        val state = assertNotNull(api.content, "the bed: an open vault").state
        val view = HealthView(
            HealthTilesView(0, 0, 0, null, null, 0, 0, 0),
            emptyList(), emptyList(), emptyList(), emptyList(),
            false, false, null, false, null, null, null, null,
        )
        val rows = IphoneHealthRows.rows(IphoneForm(m, null, {}, {}), state, view, api.snapshot, screens.actions)
        val all = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(rows) { out += it } }
        assertTrue(all.isNotEmpty(), "the bed: the page")
        for (r in all) {
            assertFalse(r.id.endsWith("notDrawn"), r.id)
            if (r is IphoneRow.Line) assertNotEquals(IphonePlaceholder.SCREEN_NOT_DRAWN, (r.text as? IphoneText.Ph)?.placeholder, r.id)
        }
        crashes.none()
    }
}
