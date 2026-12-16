package io.silencelen.andvari.core.app.fake

import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.content.FakeVaultContent
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A vault made on the Sharing page of the demo is, as the engine has it, this account's own, verified and open for
 * writing: the content lists it, and a new item can go there, after the personal vault and Home.
 */
class DemoVaultMadeVaultTest {
    /** Attack: the stand-in engine making a vault the account lists but the content never offers, unlike the engine. */
    @Test
    fun aVaultMadeOnTheSharingPageIsOfferedForANewItem() {
        for (platform in listOf(AppPlatform.IOS, AppPlatform.ANDROID)) {
            val b = DemoVault.build(FakeAppApi(platform, null))
            assertEquals(listOf(FakeVaultContent.PERSONAL_VAULT_ID, b.homeId), b.content.vaultsForNewItems().map { it.vaultId }, "$platform: the bed: the demo's two vaults")
            assertEquals(VaultActionResult.DONE, runBlocking { b.api.vaults.createVault("Travel") }, "$platform: the vault is made")
            val made = requireNotNull(b.api.snapshot.account) { "$platform: the bed: signed in" }.vaults.single { it.name == "Travel" }.vaultId
            // Only a vault open for writing is offered for a new item.
            val offered = b.content.vaultsForNewItems()
            assertEquals(listOf(FakeVaultContent.PERSONAL_VAULT_ID, b.homeId, made), offered.map { it.vaultId }, "$platform: offered for a new item, after the personal vault and Home")
            assertEquals("Travel", offered.single { it.vaultId == made }.name, "$platform: by its name")
            assertTrue(b.content.state.vaults.any { it.vaultId == made }, "$platform: the content lists it")
        }
    }
}
