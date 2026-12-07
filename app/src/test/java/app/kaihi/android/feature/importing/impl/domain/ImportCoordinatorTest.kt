package app.kaihi.android.feature.importing.impl.domain

import app.kaihi.android.core.mode.OnboardingState
import app.kaihi.android.core.mode.AppModeRepository
import app.kaihi.android.core.storage.InMemoryAppStorage
import app.kaihi.android.core.vpn.FakeHttpTransport
import app.kaihi.android.core.vpn.SubscriptionFetchFailure
import app.kaihi.android.core.vpn.SubscriptionFetchResult
import app.kaihi.android.core.vpn.SubscriptionContent
import app.kaihi.android.core.vpn.SubscriptionFetcher
import app.kaihi.android.core.vpn.SubscriptionMetadata
import app.kaihi.android.core.vpn.ShareLinkResult
import app.kaihi.android.core.vpn.XraySubscription
import app.kaihi.android.core.vpn.XraySubscriptionSource
import app.kaihi.android.core.vpn.XraySubscriptionStore
import app.kaihi.android.core.vpn.XraySubscriptionUserInfo
import app.kaihi.android.core.vpn.XrayVpnProfile
import app.kaihi.android.core.vpn.XrayJsonSubscription
import app.kaihi.android.core.vpn.VpnPreferences
import app.kaihi.android.core.vpn.parseShareLink
import app.kaihi.android.core.vpn.spec.XrayProtocol
import app.kaihi.android.core.vpn.spec.XraySecurity
import app.kaihi.android.core.vpn.spec.XrayTransport
import java.io.IOException
import java.net.SocketTimeoutException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ImportCoordinatorTest {
    @Test
    fun `several links create Imported group with parsed counts`() = runTest {
        val (coordinator, store, transport, storage) = fixture()

        val preview = preparePreview(coordinator, "$REALITY_RAW_LINK\n$REALITY_XHTTP_LINK\n$UNSUPPORTED_LINK")
        val outcome = coordinator.add(preview)

        assertTrue(outcome is ImportOutcome.Success)
        val success = outcome as ImportOutcome.Success
        assertEquals(2, success.counts.added)
        assertEquals(0, success.counts.duplicates)
        assertEquals(1, success.counts.unsupported)
        assertEquals(0, success.counts.invalid)
        assertEquals(success.firstAddedServerId, store.current().single().servers.first().id)
        val imported = store.current().single()
        assertEquals(XraySubscription.IMPORTED_ID, imported.id)
        assertEquals("", imported.name)
        assertEquals(XraySubscriptionSource.Imported, imported.source)
        assertEquals(2, imported.servers.size)
        assertTrue(storage.isCompleted())
        assertEquals(0, transport.requestedUrls.size)
    }

    @Test
    fun `importing the same link again counts a duplicate without writing`() = runTest {
        val (coordinator, store) = fixture()
        coordinator.add(preparePreview(coordinator, REALITY_RAW_LINK))
        val preview = preparePreview(coordinator, REALITY_RAW_LINK)
        assertEquals(1, preview.counts.duplicates)
        val outcome = coordinator.add(preview)

        assertTrue(outcome is ImportOutcome.NothingNew)
        val nothingNew = outcome as ImportOutcome.NothingNew
        assertEquals(0, nothingNew.counts.added)
        assertEquals(1, nothingNew.counts.duplicates)
        assertEquals(1, store.current().single().servers.size)
    }

    @Test
    fun `same pasted link twice gives one profile and one duplicate`() = runTest {
        val (coordinator, _) = fixture()

        val preview = preparePreview(coordinator, "$REALITY_RAW_LINK\n$REALITY_RAW_LINK")

        assertEquals(1, preview.profiles.size)
        assertEquals(1, preview.counts.duplicates)
    }

    @Test
    fun `stored endpoint is duplicate but same server over xhttp can be imported`() = runTest {
        val raw = "vless://11111111-1111-4111-8111-111111111111@a.example.com:443" +
            "?type=raw&security=reality&sni=cover.example&pbk=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA&sid=0011#NL"
        val xhttp = raw.replace("type=raw", "type=xhttp")
        val (coordinator, store) = fixture()
        coordinator.add(preparePreview(coordinator, raw))

        val duplicate = preparePreview(coordinator, raw)
        assertEquals(1, duplicate.counts.duplicates)
        assertTrue(coordinator.add(duplicate) is ImportOutcome.NothingNew)
        val distinctTransport = preparePreview(coordinator, xhttp)
        assertEquals(0, distinctTransport.counts.duplicates)
        val outcome = coordinator.add(distinctTransport) as ImportOutcome.Success

        assertEquals(1, outcome.counts.added)
        assertEquals(0, outcome.counts.duplicates)
        assertEquals(2, store.current().single().servers.size)
    }

    @Test
    fun `link matching only part of a stored row can be imported`() = runTest {
        val a = parseProfile(REALITY_RAW_LINK)
        val b = parseProfile(REALITY_XHTTP_LINK)
        val existing = XraySubscription(
            id = XraySubscription.IMPORTED_ID,
            name = "",
            servers = listOf(a.copy(endpoints = a.endpoints + b.endpoints)),
            source = XraySubscriptionSource.Imported,
        )
        val (coordinator, store) = fixture(initial = listOf(existing))

        val preview = preparePreview(coordinator, REALITY_XHTTP_LINK)

        assertEquals(0, preview.counts.duplicates)
        val outcome = coordinator.add(preview) as ImportOutcome.Success
        assertEquals(1, outcome.counts.added)
        assertEquals(0, outcome.counts.duplicates)
        assertEquals(existing.servers + preview.profiles, store.current().single().servers)
    }

    @Test
    fun `unsupported and invalid links are counted and nothing is stored`() = runTest {
        val (coordinator, store, _, storage) = fixture()

        val preparation = coordinator.prepare("$UNSUPPORTED_LINK\n$INVALID_LINK")

        assertTrue(preparation is ImportPreparation.NothingImportable)
        val counts = (preparation as ImportPreparation.NothingImportable).counts
        assertEquals(0, counts.added)
        assertEquals(1, counts.unsupported)
        assertEquals(1, counts.invalid)
        assertTrue(store.current().isEmpty())
        assertFalse(storage.isCompleted())
    }

    @Test
    fun `remote success maps metadata and uses its title as the group name`() = runTest {
        val metadata = SubscriptionMetadata(
            title = "Transit",
            userInfo = XraySubscriptionUserInfo(uploadBytes = 10, downloadBytes = 20, totalBytes = 30),
            updateIntervalHours = 12,
            supportUrl = "https://support.example/help",
            webPageUrl = "https://support.example/",
            announce = "Updated",
        )
        val (coordinator, store, transport, storage) = fixture(
            fetchResult = SubscriptionFetchResult.Success(
                content = SubscriptionContent.ShareLinks(listOf(REALITY_RAW_LINK, REALITY_XHTTP_LINK)),
                metadata = metadata,
                truncated = true,
            ),
        )

        val preview = preparePreview(coordinator, SUBSCRIPTION_URL) as ImportPreview.Subscription
        val outcome = coordinator.add(preview)

        assertTrue(outcome is ImportOutcome.Success)
        val success = outcome as ImportOutcome.Success
        assertEquals(2, success.counts.added)
        assertTrue(success.counts.truncated)
        val subscription = store.current().single()
        assertEquals("Transit", subscription.name)
        val source = subscription.source as XraySubscriptionSource.Remote
        assertEquals(SUBSCRIPTION_URL, source.url)
        assertEquals(metadata.title, source.title)
        assertEquals(metadata.userInfo, source.userInfo)
        assertEquals(metadata.updateIntervalHours, source.updateIntervalHours)
        assertEquals(metadata.supportUrl, source.supportUrl)
        assertEquals(metadata.webPageUrl, source.webPageUrl)
        assertEquals(metadata.announce, source.announce)
        assertEquals(preview.fetchedAtMillis, source.lastUpdatedMillis)
        assertNotNull(source.lastUpdatedMillis)
        assertTrue(storage.isCompleted())
        assertEquals(listOf(SUBSCRIPTION_URL, SUBSCRIPTION_URL), transport.requestedUrls)
    }

    @Test
    fun `JSON preview keeps aggregate country and transport rows and drops only equal endpoint sets`() = runTest {
        val base = parseProfile(REALITY_RAW_LINK)
        val a = base.endpoints.single().copy(address = "a.example.com", transport = XrayTransport.Raw())
        val b = a.copy(address = "b.example.com")
        val c = a.copy(address = "c.example.com")
        val rows = listOf(
            base.copy(name = "Fastest", endpoints = listOf(a, b, c)),
            base.copy(name = "NL", endpoints = listOf(a)),
            base.copy(name = "DE", endpoints = listOf(b, c)),
            base.copy(name = "NL-XHTTP", endpoints = listOf(a.copy(transport = XrayTransport.Xhttp()))),
        )

        listOf(false, true).forEach { withDuplicate ->
            val parsedRows = if (withDuplicate) rows + base.copy(name = "DE duplicate", endpoints = listOf(c, b)) else rows
            val (coordinator, store) = fixture(
                fetchResult = SubscriptionFetchResult.Success(
                    content = SubscriptionContent.XrayJson(XrayJsonSubscription(parsedRows, unsupported = 0, invalid = 0)),
                    metadata = SubscriptionMetadata(),
                    truncated = false,
                ),
            )

            val preview = preparePreview(coordinator, SUBSCRIPTION_URL)

            assertEquals(rows.map { it.name }, preview.profiles.map { it.name })
            assertEquals(rows.map { it.endpoints }, preview.profiles.map { it.endpoints })
            assertEquals(if (withDuplicate) 1 else 0, preview.counts.duplicates)
            val outcome = coordinator.add(preview) as ImportOutcome.Success
            assertEquals(4, outcome.counts.added)
            assertEquals(preview.profiles, store.current().single().servers)
        }
    }

    @Test
    fun `remote JSON preview keeps parser diagnostics`() = runTest {
        val (coordinator, _, _, _) = fixture(
            fetchResult = SubscriptionFetchResult.Success(
                content = SubscriptionContent.XrayJson(
                    XrayJsonSubscription(
                        profiles = listOf(parseProfile(REALITY_RAW_LINK)),
                        unsupported = 2,
                        invalid = 0,
                    ),
                ),
                metadata = SubscriptionMetadata(),
                truncated = false,
            ),
        )

        val preparation = coordinator.prepare(SUBSCRIPTION_URL)

        assertTrue(preparation is ImportPreparation.Ready)
        val preview = (preparation as ImportPreparation.Ready).preview
        assertEquals(1, preview.profiles.size)
        assertEquals(2, preview.counts.unsupported)
        assertEquals(0, preview.counts.invalid)
    }

    @Test
    fun `remote without title uses URL host as the group name`() = runTest {
        val (coordinator, store) = fixture(
            fetchResult = SubscriptionFetchResult.Success(
                content = SubscriptionContent.ShareLinks(listOf(REALITY_RAW_LINK)),
                metadata = SubscriptionMetadata(),
                truncated = false,
            ),
        )

        val outcome = coordinator.add(preparePreview(coordinator, SUBSCRIPTION_URL))

        assertTrue(outcome is ImportOutcome.Success)
        assertEquals("sub.example", store.current().single().name)
    }

    @Test
    fun `existing remote URL returns AlreadyAdded without fetching`() = runTest {
        val profile = parseProfile(REALITY_RAW_LINK)
        val existing = XraySubscription(
            id = "existing-subscription",
            name = "Existing",
            servers = listOf(profile),
            source = XraySubscriptionSource.Remote(url = SUBSCRIPTION_URL),
        )
        val (coordinator, _, transport, storage) = fixture(initial = listOf(existing))

        val preparation = coordinator.prepare(SUBSCRIPTION_URL)

        assertEquals(ImportPreparation.AlreadyAdded(existing.name, profile.id), preparation)
        assertEquals(0, transport.requestedUrls.size)
        assertFalse(storage.isCompleted())
    }

    @Test
    fun `fetch failure does not store or mark setup complete`() = runTest {
        val (coordinator, store, transport, storage) = fixture(
            fetchResult = SubscriptionFetchResult.Failure(SubscriptionFetchFailure.TIMEOUT),
        )

        val preparation = coordinator.prepare(SUBSCRIPTION_URL)

        assertEquals(ImportPreparation.FetchFailed(SubscriptionFetchFailure.TIMEOUT), preparation)
        assertTrue(store.current().isEmpty())
        assertFalse(storage.isCompleted())
        assertEquals(2, transport.requestedUrls.size)
    }

    @Test
    fun `wizard completed flag is written only after an import succeeds`() = runTest {
        val (coordinator, _, _, storage) = fixture(
            fetchResult = SubscriptionFetchResult.Failure(SubscriptionFetchFailure.NETWORK),
        )

        coordinator.prepare("not a VPN link")
        assertFalse(storage.isCompleted())
        coordinator.prepare(SUBSCRIPTION_URL)
        assertFalse(storage.isCompleted())
        coordinator.add(preparePreview(coordinator, REALITY_RAW_LINK))
        assertTrue(storage.isCompleted())
    }

    @Test
    fun `prepare writes nothing`() = runTest {
        val (linksCoordinator, linksStore, _, linksStorage) = fixture()

        assertTrue(linksCoordinator.prepare(REALITY_RAW_LINK) is ImportPreparation.Ready)
        assertTrue(linksStore.current().isEmpty())
        assertFalse(linksStorage.isCompleted())

        val (remoteCoordinator, remoteStore, _, remoteStorage) = fixture(
            fetchResult = SubscriptionFetchResult.Success(
                content = SubscriptionContent.ShareLinks(listOf(REALITY_RAW_LINK)),
                metadata = SubscriptionMetadata(),
                truncated = false,
            ),
        )
        assertTrue(remoteCoordinator.prepare(SUBSCRIPTION_URL) is ImportPreparation.Ready)
        assertTrue(remoteStore.current().isEmpty())
        assertFalse(remoteStorage.isCompleted())
    }

    @Test
    fun `add saves exactly the previewed subscription without fetching again`() = runTest {
        val (coordinator, store, transport) = fixture(
            fetchResults = listOf(
                SubscriptionFetchResult.Success(
                    content = SubscriptionContent.ShareLinks(listOf(REALITY_RAW_LINK)),
                    metadata = SubscriptionMetadata(title = "First response"),
                    truncated = false,
                ),
                SubscriptionFetchResult.Success(
                    content = SubscriptionContent.ShareLinks(listOf(REALITY_XHTTP_LINK)),
                    metadata = SubscriptionMetadata(title = "Second response"),
                    truncated = false,
                ),
            ),
        )

        val preview = preparePreview(coordinator, SUBSCRIPTION_URL) as ImportPreview.Subscription
        val outcome = coordinator.add(preview)

        assertTrue(outcome is ImportOutcome.Success)
        assertEquals(2, transport.requestedUrls.size)
        assertEquals(preview.profiles, store.current().single().servers)
    }

    @Test
    fun `add of links recounts duplicates against the current store`() = runTest {
        val (coordinator, store) = fixture()
        val preview = preparePreview(coordinator, "$REALITY_RAW_LINK\n$REALITY_XHTTP_LINK") as ImportPreview.Links
        val concurrentlyAdded = preview.profiles.first()
        store.update { subscriptions ->
            subscriptions + XraySubscription(
                id = XraySubscription.IMPORTED_ID,
                name = "",
                servers = listOf(concurrentlyAdded),
                source = XraySubscriptionSource.Imported,
            )
        }

        val outcome = coordinator.add(preview)

        assertTrue(outcome is ImportOutcome.Success)
        val counts = (outcome as ImportOutcome.Success).counts
        assertEquals(1, counts.added)
        assertEquals(1, counts.duplicates)
    }

    @Test
    fun `prepare of links already stored returns Ready with duplicates counted`() = runTest {
        val existing = XraySubscription(
            id = XraySubscription.IMPORTED_ID,
            name = "",
            servers = listOf(parseProfile(REALITY_RAW_LINK)),
            source = XraySubscriptionSource.Imported,
        )
        val (coordinator, _) = fixture(initial = listOf(existing))

        val preview = preparePreview(coordinator, REALITY_RAW_LINK)
        assertEquals(1, preview.counts.duplicates)
        assertTrue(coordinator.add(preview) is ImportOutcome.NothingNew)
    }

    @Test
    fun `remote import saves the exact hwid sent during prepare`() = runTest {
        val (coordinator, store, transport) = fixture(
            fetchResult = SubscriptionFetchResult.Success(
                content = SubscriptionContent.ShareLinks(listOf(REALITY_RAW_LINK)),
                metadata = SubscriptionMetadata(),
                truncated = false,
            ),
        )

        val preview = preparePreview(coordinator, SUBSCRIPTION_URL) as ImportPreview.Subscription

        assertTrue(preview.hwid.matches(Regex("[0-9a-f]{32}")))
        assertEquals(listOf(preview.hwid, preview.hwid), transport.requestHeaders.map { it["x-hwid"] })
        assertTrue(coordinator.add(preview) is ImportOutcome.Success)
        val source = store.current().single().source as XraySubscriptionSource.Remote
        assertEquals(preview.hwid, source.hwid)
        assertEquals(2, transport.requestHeaders.size)
    }

    @Test
    fun `different remote subscriptions receive different hwids`() = runTest {
        val (coordinator, store, transport) = fixture(
            fetchResult = SubscriptionFetchResult.Success(
                content = SubscriptionContent.ShareLinks(listOf(REALITY_RAW_LINK)),
                metadata = SubscriptionMetadata(),
                truncated = false,
            ),
        )

        val first = preparePreview(coordinator, SUBSCRIPTION_URL) as ImportPreview.Subscription
        assertTrue(coordinator.add(first) is ImportOutcome.Success)
        val second = preparePreview(coordinator, "https://other.example/config") as ImportPreview.Subscription
        assertTrue(coordinator.add(second) is ImportOutcome.Success)

        assertNotEquals(first.hwid, second.hwid)
        assertTrue(second.hwid.matches(Regex("[0-9a-f]{32}")))
        assertEquals(
            listOf(first.hwid, first.hwid, second.hwid, second.hwid),
            transport.requestHeaders.map { it["x-hwid"] },
        )
        assertEquals(
            listOf(first.hwid, second.hwid),
            store.current().map { (it.source as XraySubscriptionSource.Remote).hwid },
        )
    }

    @Test
    fun `subscription preview toString hides the url and hwid`() {
        val preview = ImportPreview.Subscription(
            url = "https://sub.example/s/SECRET_TOKEN",
            hwid = "0123456789abcdef0123456789abcdef",
            host = "sub.example",
            metadata = SubscriptionMetadata(),
            profiles = listOf(parseProfile(REALITY_RAW_LINK)),
            counts = ImportCounts(),
            fetchedAtMillis = 123L,
        )

        assertFalse(preview.toString().contains("SECRET_TOKEN"))
        assertFalse(preview.toString().contains(preview.hwid))
    }

    private suspend fun preparePreview(coordinator: ImportCoordinator, text: String): ImportPreview {
        val preparation = coordinator.prepare(text)
        assertTrue("Expected a ready preview, got $preparation", preparation is ImportPreparation.Ready)
        return (preparation as ImportPreparation.Ready).preview
    }

    private fun parseProfile(link: String): XrayVpnProfile =
        (parseShareLink(link, 1L) as ShareLinkResult.Success).profile

    private suspend fun TestScope.fixture(
        initial: List<XraySubscription> = emptyList(),
        fetchResult: SubscriptionFetchResult = SubscriptionFetchResult.Failure(SubscriptionFetchFailure.EMPTY),
        fetchResults: List<SubscriptionFetchResult> = listOf(fetchResult),
    ): Fixture {
        val storage = InMemoryAppStorage()
        val store = XraySubscriptionStore(storage, StandardTestDispatcher(testScheduler))
        if (initial.isNotEmpty()) store.update { initial }
        val transport = FakeHttpTransport().apply { fetchResults.forEach { enqueueFetchResult(it) } }
        val fetcher = SubscriptionFetcher(transport, VpnPreferences(storage), AppModeRepository(storage))
        val onboardingState = OnboardingState(storage)
        return Fixture(ImportCoordinator(store, fetcher, onboardingState), store, transport, onboardingState)
    }

    private data class Fixture(
        val coordinator: ImportCoordinator,
        val store: XraySubscriptionStore,
        val transport: FakeHttpTransport,
        val storage: OnboardingState,
    )

    private suspend fun XraySubscriptionStore.current(): List<XraySubscription> = subscriptions.first()

    private fun FakeHttpTransport.enqueueFetchResult(result: SubscriptionFetchResult) {
        when (result) {
            is SubscriptionFetchResult.Success -> {
                when (val content = result.content) {
                    is SubscriptionContent.ShareLinks -> {
                        val links = if (result.truncated && content.links.isNotEmpty()) {
                            content.links + List(500) { content.links.first() }
                        } else {
                            content.links
                        }
                        enqueue(FakeHttpTransport.ok(links.joinToString("\n"), result.metadata.toHeaders()))
                    }
                    is SubscriptionContent.XrayJson -> {
                        enqueue(FakeHttpTransport.ok(content.subscription.toJsonBody(), result.metadata.toHeaders()))
                    }
                }
            }
            is SubscriptionFetchResult.Failure -> when (result.reason) {
                SubscriptionFetchFailure.TIMEOUT -> enqueueFailure(SocketTimeoutException())
                SubscriptionFetchFailure.NETWORK -> enqueueFailure(IOException())
                SubscriptionFetchFailure.HTTP_STATUS -> enqueue(FakeHttpTransport.response(503))
                SubscriptionFetchFailure.TOO_LARGE -> enqueue(
                    FakeHttpTransport.response(200, body = ByteArray(1024 * 1024 + 1)),
                )
                SubscriptionFetchFailure.TOO_MANY_REDIRECTS -> repeat(4) { index ->
                    enqueue(FakeHttpTransport.response(302, headers = mapOf("Location" to listOf("/$index"))))
                }
                SubscriptionFetchFailure.UNSUPPORTED_FORMAT -> enqueue(
                    FakeHttpTransport.response(
                        200,
                        headers = mapOf("Content-Type" to listOf("application/json")),
                        body = "{}",
                    ),
                )
                SubscriptionFetchFailure.EMPTY -> enqueue(FakeHttpTransport.ok(""))
                SubscriptionFetchFailure.INSECURE_URL -> enqueue(FakeHttpTransport.response(400))
            }
        }
    }

    private fun XrayJsonSubscription.toJsonBody(): String = buildJsonArray {
        profiles.forEach { profile ->
            add(buildJsonObject {
                put("remarks", profile.name)
                putJsonArray("outbounds") {
                    profile.endpoints.forEach { endpoint ->
                        require(endpoint.protocol == XrayProtocol.VLESS)
                        val reality = endpoint.security as XraySecurity.Reality
                        val transport = endpoint.transport
                        require(transport is XrayTransport.Raw || transport is XrayTransport.Xhttp)
                        add(buildJsonObject {
                            put("protocol", "vless")
                            putJsonObject("settings") {
                                putJsonArray("vnext") {
                                    add(buildJsonObject {
                                        put("address", endpoint.address)
                                        put("port", endpoint.port)
                                        putJsonArray("users") {
                                            add(buildJsonObject {
                                                put("id", endpoint.credential)
                                                put("encryption", "none")
                                                (transport as? XrayTransport.Raw)?.flow?.let { put("flow", it.wireValue) }
                                            })
                                        }
                                    })
                                }
                            }
                            putJsonObject("streamSettings") {
                                put("network", if (transport is XrayTransport.Raw) "raw" else "xhttp")
                                put("security", "reality")
                                putJsonObject("realitySettings") {
                                    put("serverName", reality.serverName)
                                    put("publicKey", reality.publicKey)
                                    put("shortId", reality.shortId)
                                }
                                if (transport is XrayTransport.Xhttp) {
                                    putJsonObject("xhttpSettings") {
                                        put("path", transport.path)
                                        put("mode", transport.mode.wireValue)
                                    }
                                }
                            }
                        })
                    }
                }
            })
        }
        repeat(unsupported) { add(buildJsonObject { putJsonArray("outbounds") {} }) }
        repeat(invalid) { add(JsonNull) }
    }.toString()

    private fun SubscriptionMetadata.toHeaders(): Map<String, List<String>> = buildMap {
        title?.let { put("profile-title", listOf(it)) }
        userInfo?.let { info ->
            put(
                "subscription-userinfo",
                listOf(
                    listOfNotNull(
                        info.uploadBytes?.let { "upload=$it" },
                        info.downloadBytes?.let { "download=$it" },
                        info.totalBytes?.let { "total=$it" },
                        info.expireEpochSeconds?.let { "expire=$it" },
                    ).joinToString(";"),
                ),
            )
        }
        updateIntervalHours?.let { put("profile-update-interval", listOf(it.toString())) }
        supportUrl?.let { put("support-url", listOf(it)) }
        webPageUrl?.let { put("profile-web-page-url", listOf(it)) }
        announce?.let { put("announce", listOf(it)) }
    }

    private companion object {
        const val SUBSCRIPTION_URL = "https://sub.example/config"
        const val REALITY_RAW_LINK =
            "vless://a1b2c3d4-e5f6-7890-abcd-ef1234567890@203.0.113.8:443" +
                "?type=raw&security=reality&encryption=none&sni=cdn.example.com&pbk=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA&sid=0011" +
                "&flow=xtls-rprx-vision#Panel%20node"
        const val REALITY_XHTTP_LINK =
            "vless://a1b2c3d4-e5f6-7890-abcd-ef1234567890@node.example:443" +
                "?security=reality&sni=cover.example&pbk=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA&sid=" +
                "&fp=firefox&type=xhttp&path=%2Fedge%2Fconnect&mode=packet-up&host=cover.example#EU%20%F0%9F%8C%90"
        const val UNSUPPORTED_LINK =
            "vmess://a1b2c3d4-e5f6-7890-abcd-ef1234567890@example.com:443"
        const val INVALID_LINK =
            "vless://a1b2c3d4-e5f6-7890-abcd-ef1234567890@example.com:443?security=reality&pbk=short&sni=example.com"
    }
}
