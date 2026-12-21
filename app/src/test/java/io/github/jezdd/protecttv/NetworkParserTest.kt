package io.github.jezdd.protecttv

import org.json.JSONException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Invented data in the shape of real replies (documentation IP ranges, locally administered MACs). */
object Fixtures {
    const val SITE = "11111111-2222-4333-8444-555555555555"
    const val SWITCH = "aaaaaaaa-0000-4000-8000-000000000001"
    const val GATEWAY = "aaaaaaaa-0000-4000-8000-000000000002"
    const val MODEM = "aaaaaaaa-0000-4000-8000-000000000003"
    const val AP = "aaaaaaaa-0000-4000-8000-000000000004"

    const val INFO = """{"applicationVersion":"9.8.76"}"""

    const val SITES = """{"offset":0,"limit":25,"count":1,"totalCount":1,"data":[
        {"id":"$SITE","internalReference":"default","name":"Default"}]}"""

    const val DEVICES = """{"offset":0,"limit":200,"count":4,"totalCount":4,"data":[
        {"id":"$SWITCH","macAddress":"02:00:00:00:00:01","ipAddress":"192.0.2.13","name":"Rack Switch","model":"USW 24 PoE","state":"ONLINE","supported":true,"firmwareVersion":"4.1.20","firmwareUpdatable":false,"features":["switching"],"interfaces":["ports"]},
        {"id":"$GATEWAY","macAddress":"02:00:00:00:00:02","ipAddress":"203.0.113.20","name":"Test House","model":"UDM SE","state":"ONLINE","supported":true,"firmwareVersion":"5.2.31","firmwareUpdatable":false,"features":["switching"],"interfaces":["ports"]},
        {"id":"$MODEM","macAddress":"02:00:00:00:00:03","ipAddress":"192.0.2.100","name":"Shed Bridge","model":"Third Party Box","state":"ONLINE","supported":true,"firmwareVersion":"0.9.44","firmwareUpdatable":false,"features":[],"interfaces":["ports"]},
        {"id":"$AP","macAddress":"02:00:00:00:00:04","ipAddress":"192.0.2.61","name":"Hall AP","model":"U6 Lite","state":"ONLINE","supported":true,"firmwareVersion":"3.7.52","firmwareUpdatable":false,"features":["accessPoint"],"interfaces":["radios"]}]}"""

    const val SWITCH_DETAIL = """{"id":"$SWITCH","macAddress":"02:00:00:00:00:01","ipAddress":"192.0.2.13","name":"Rack Switch","model":"USW 24 PoE","supported":true,"state":"ONLINE","firmwareVersion":"4.1.20","firmwareUpdatable":false,"adoptedAt":"2024-02-11T08:14:03Z","provisionedAt":"2026-01-19T06:45:12Z","configurationId":"0123456789abcdef","uplink":{"deviceId":"$GATEWAY"},"features":{"switching":{"lags":[]}},"interfaces":{"ports":[
        {"idx":1,"state":"UP","connector":"RJ45","maxSpeedMbps":1000,"speedMbps":100,"poe":{"standard":"802.3at","type":2,"enabled":true,"state":"UP"}},
        {"idx":2,"state":"DOWN","connector":"RJ45","maxSpeedMbps":1000,"poe":{"standard":"802.3at","type":2,"enabled":true,"state":"DOWN"}},
        {"idx":3,"state":"UP","connector":"RJ45","maxSpeedMbps":2500,"speedMbps":2500,"poe":{"standard":"802.3bt","type":3,"enabled":true,"state":"LIMITED"}},
        {"idx":4,"state":"DOWN","connector":"SFPPLUS","maxSpeedMbps":10000},
        {"idx":5,"state":"UP","connector":"SFPPLUS","maxSpeedMbps":10000,"speedMbps":10000}]}}"""

    const val AP_DETAIL = """{"id":"$AP","macAddress":"02:00:00:00:00:04","ipAddress":"192.0.2.61","name":"Hall AP","model":"U6 Lite","supported":true,"state":"ONLINE","firmwareVersion":"3.7.52","firmwareUpdatable":false,"adoptedAt":"2024-02-11T08:21:40Z","provisionedAt":"2026-02-02T17:30:09Z","configurationId":"fedcba9876543210","uplink":{"deviceId":"$SWITCH"},"features":{"accessPoint":{}},"interfaces":{"radios":[
        {"wlanStandard":"802.11ax","frequencyGHz":2.4,"txPowerMode":"AUTO","channelWidthMHz":20,"channel":6},
        {"wlanStandard":"802.11ax","frequencyGHz":5,"txPowerMode":"AUTO","channelWidthMHz":40,"channel":44},
        {"wlanStandard":"802.11ax","frequencyGHz":6,"txPowerMode":"AUTO","channelWidthMHz":160}]}}"""

    /** A device with no uplink, no features and one port, like a third-party bridge. */
    const val MODEM_DETAIL = """{"id":"$MODEM","macAddress":"02:00:00:00:00:03","ipAddress":"192.0.2.100","name":"Shed Bridge","model":"Third Party Box","supported":true,"state":"ONLINE","firmwareVersion":"0.9.44","firmwareUpdatable":false,"adoptedAt":"2024-02-12T19:02:57Z","configurationId":"0011223344556677","features":{},"interfaces":{"ports":[{"idx":1,"state":"UP","connector":"RJ45","maxSpeedMbps":2500,"speedMbps":2500}]}}"""

    const val GATEWAY_STATS = """{"uptimeSec":1234567,"lastHeartbeatAt":"2026-03-14T09:26:11Z","nextHeartbeatAt":"2026-03-14T09:26:41Z","loadAverage1Min":0.42,"loadAverage5Min":0.51,"loadAverage15Min":0.63,"cpuUtilizationPct":17.25,"memoryUtilizationPct":21.75,"uplink":{"txRateBps":18500,"rxRateBps":27250},"interfaces":{}}"""

    const val AP_STATS = """{"uptimeSec":765432,"lastHeartbeatAt":"2026-03-14T09:26:03Z","nextHeartbeatAt":"2026-03-14T09:26:33Z","loadAverage1Min":1.5,"loadAverage5Min":1.25,"loadAverage15Min":1.1,"cpuUtilizationPct":4.25,"memoryUtilizationPct":37.5,"uplink":{"txRateBps":0,"rxRateBps":0},"interfaces":{"radios":[{"frequencyGHz":2.4,"txRetriesPct":11.5},{"frequencyGHz":5,"txRetriesPct":9.25},{"frequencyGHz":6,"txRetriesPct":18.75}]}}"""

    /** No load averages and no uplink, as some devices report. */
    const val SPARSE_STATS = """{"uptimeSec":1500150,"lastHeartbeatAt":"2026-03-14T09:26:07Z","nextHeartbeatAt":"2026-03-14T09:26:37Z","cpuUtilizationPct":30.5,"memoryUtilizationPct":87.25,"interfaces":{}}"""

    const val CLIENTS = """{"offset":0,"limit":200,"count":4,"totalCount":4,"data":[
        {"type":"WIRELESS","id":"cccccccc-0000-4000-8000-000000000001","name":"Kitchen Lamp","connectedAt":"2026-02-20T06:07:08Z","ipAddress":"192.0.2.211","macAddress":"02:00:00:00:10:01","uplinkDeviceId":"$AP","access":{"type":"DEFAULT"}},
        {"type":"WIRED","id":"cccccccc-0000-4000-8000-000000000002","name":"Media Box","connectedAt":"2026-03-13T08:00:00Z","ipAddress":"192.0.2.40","macAddress":"02:00:00:00:10:02","uplinkDeviceId":"$SWITCH","access":{"type":"DEFAULT"}},
        {"type":"VPN","id":"cccccccc-0000-4000-8000-000000000003","name":"Laptop (VPN)","access":{"type":"DEFAULT"}},
        {"type":"WIRELESS","id":"cccccccc-0000-4000-8000-000000000004","name":"Visitor Phone","connectedAt":"2026-03-14T08:00:00Z","ipAddress":"192.0.2.230","macAddress":"02:00:00:00:10:04","uplinkDeviceId":"$AP","access":{"type":"GUEST","authorized":true}}]}"""

    const val NETWORKS = """{"offset":0,"limit":200,"count":2,"totalCount":2,"data":[
        {"management":"GATEWAY","id":"dddddddd-0000-4000-8000-000000000001","name":"Cameras","enabled":true,"vlanId":42,"metadata":{"origin":"USER_DEFINED"},"zoneId":"eeeeeeee-0000-4000-8000-000000000001","default":false},
        {"management":"GATEWAY","id":"dddddddd-0000-4000-8000-000000000002","name":"Main","enabled":true,"vlanId":1,"metadata":{"origin":"SYSTEM_DEFINED","configurable":true},"zoneId":"eeeeeeee-0000-4000-8000-000000000001","default":true}]}"""

    const val WIFI = """{"offset":0,"limit":200,"count":2,"totalCount":2,"data":[
        {"type":"STANDARD","id":"ffffffff-0000-4000-8000-000000000001","name":"TestNet","enabled":true,"metadata":{"origin":"USER_DEFINED"},"network":{"type":"NATIVE"},"securityConfiguration":{"type":"WPA2_WPA3_PERSONAL"},"broadcastingFrequenciesGHz":[2.4,5,6]},
        {"type":"IOT_OPTIMIZED","id":"ffffffff-0000-4000-8000-000000000002","name":"TestNet IoT","enabled":false,"metadata":{"origin":"USER_DEFINED"},"network":{"type":"SPECIFIC","networkId":"dddddddd-0000-4000-8000-000000000001"},"securityConfiguration":{"type":"WPA2_PERSONAL"}}]}"""

    const val WANS = """{"offset":0,"limit":200,"count":2,"totalCount":2,"data":[
        {"id":"99999999-0000-4000-8000-000000000001","name":"Primary WAN"},{"id":"99999999-0000-4000-8000-000000000002","name":"Backup WAN"}]}"""

    const val EMPTY_PAGE = """{"offset":0,"limit":200,"count":0,"totalCount":0,"data":[]}"""

    const val PENDING = """{"offset":0,"limit":200,"count":1,"totalCount":1,"data":[
        {"macAddress":"02:00:00:00:20:01","ipAddress":"192.0.2.77","model":"U6 Mesh","state":"PENDING_ADOPTION","supported":true,"firmwareUpdatable":false,"features":["accessPoint"],"adoptionTargetSiteIds":["$SITE"]}]}"""
}

class NetworkParserTest {

    @Test
    fun info() {
        assertEquals("9.8.76", NetworkParser.parseInfo(Fixtures.INFO).applicationVersion)
        assertNull(NetworkParser.parseInfo("{}").applicationVersion)
    }

    @Test
    fun sites() {
        val page = NetworkParser.parseSites(Fixtures.SITES)
        assertEquals(listOf(NetSite(Fixtures.SITE, "Default", "default")), page.items)
        assertEquals(1, page.count)
        assertEquals(1L, page.totalCount)
        // A site whose id is missing or unusable in a URL path is skipped, not fatal.
        val odd = NetworkParser.parseSites("""{"data":[{"name":"No id"},{"id":"../../x","name":"Bad"},{"id":"ok-1"}]}""")
        assertEquals(listOf(NetSite("ok-1", null, null)), odd.items)
        assertEquals("count falls back to what was sent", 3, odd.count)
    }

    @Test
    fun deviceList() {
        val page = NetworkParser.parseDevices(Fixtures.DEVICES)
        assertEquals(4, page.items.size)
        assertEquals(4L, page.totalCount)
        val sw = page.items[0]
        assertEquals(Fixtures.SWITCH, sw.id)
        assertEquals("Rack Switch", sw.name)
        assertEquals("USW 24 PoE", sw.model)
        assertEquals("02:00:00:00:00:01", sw.mac)
        assertEquals("192.0.2.13", sw.ip)
        assertEquals(DeviceState.ONLINE, sw.state)
        assertEquals("4.1.20", sw.firmwareVersion)
        assertEquals(false, sw.firmwareUpdatable)
        assertEquals(true, sw.supported)
        assertEquals(DeviceFeatures(switching = true), sw.features)
        assertNull("the list has no ports", sw.ports)
        assertNull(sw.radios)
        assertNull(sw.uplinkDeviceId)
        assertNull(sw.adoptedAt)
        assertEquals(DeviceFeatures(), page.items[2].features)
        assertEquals(DeviceFeatures(accessPoint = true), page.items[3].features)
    }

    @Test
    fun deviceListGatewayFeature() {
        val d = NetworkParser.parseDevice("""{"id":"g1","features":["gateway","switching","somethingNew"]}""")
        assertTrue(d.features.gateway)
        assertTrue(d.features.switching)
        assertFalse(d.features.accessPoint)
    }

    @Test
    fun switchDetail() {
        val d = NetworkParser.parseDevice(Fixtures.SWITCH_DETAIL)
        assertEquals(Fixtures.GATEWAY, d.uplinkDeviceId)
        assertEquals(java.time.Instant.parse("2024-02-11T08:14:03Z").toEpochMilli(), d.adoptedAt)
        assertEquals(DeviceFeatures(switching = true), d.features)
        assertNull(d.radios)
        val ports = d.ports!!
        assertEquals(5, ports.size)
        assertEquals(NetPort(1, LinkState.UP, "RJ45", 1000, 100, NetPoe("802.3at", true, PoeState.UP)), ports[0])
        assertEquals(LinkState.DOWN, ports[1].state)
        assertNull("a port that is down has no speed", ports[1].speedMbps)
        assertEquals(PoeState.LIMITED, ports[2].poe!!.state)
        assertEquals("802.3bt", ports[2].poe!!.standard)
        assertEquals(NetPort(4, LinkState.DOWN, "SFPPLUS", 10000, null, null), ports[3])
        assertEquals(10000, ports[4].speedMbps)
    }

    @Test
    fun portsAreSortedByNumberNotByTheOrderSent() {
        // Consoles send ports in text order: 1, 10, 11, 2, 3, …
        val sent = listOf(1, 10, 11, 2, 3, 4, 5, 6, 7, 8, 9)
        val body = sent.joinToString(",", prefix = "{\"id\":\"g1\",\"interfaces\":{\"ports\":[", postfix = ",{\"state\":\"DOWN\"}]}}") {
            "{\"idx\":$it,\"state\":\"UP\",\"maxSpeedMbps\":1000,\"speedMbps\":${if (it >= 10) 100 else 1000}}"
        }
        val ports = NetworkParser.parseDevice(body).ports!!
        assertEquals((1..11).toList() + listOf<Int?>(null), ports.map { it.idx })
        assertEquals("each port keeps its own values", listOf(10, 11), ports.filter { it.speedMbps == 100 }.map { it.idx })

        // The issue sentence follows the same order.
        val device = NetworkParser.parseDevice(body)
        val snapshot = NetworkSnapshot(
            NetSite("site-1", "Default", "default"), listOf(DeviceStatus(device.copy(name = "Core"), detail = device)),
            listOf(), null, null, null, null, fetchedAt = 0L,
        )
        val slow = deriveIssues(snapshot).single { it.kind == IssueKind.PORT_SLOW }
        assertEquals("Core ports 10 and 11 are linked at 100 Mbps", slow.message)
    }

    @Test
    fun accessPointDetail() {
        val d = NetworkParser.parseDevice(Fixtures.AP_DETAIL)
        assertEquals(DeviceFeatures(accessPoint = true), d.features)
        assertNull(d.ports)
        val radios = d.radios!!
        assertEquals(NetRadio(2.4, 6, 20, "802.11ax"), radios[0])
        assertEquals(NetRadio(5.0, 44, 40, "802.11ax"), radios[1])
        assertEquals(NetRadio(6.0, null, 160, "802.11ax"), radios[2])
    }

    @Test
    fun detailWithoutUplinkOrFeatures() {
        val d = NetworkParser.parseDevice(Fixtures.MODEM_DETAIL)
        assertNull(d.uplinkDeviceId)
        assertEquals(DeviceFeatures(), d.features)
        assertEquals(1, d.ports!!.size)
        assertNull(d.ports!![0].poe)
    }

    @Test
    fun deviceWithEverythingMissingOrWrong() {
        val empty = NetworkParser.parseDevice("{}")
        assertNull(empty.id)
        assertNull(empty.name)
        assertNull(empty.ip)
        assertEquals(DeviceState.UNKNOWN, empty.state)
        assertNull(empty.firmwareUpdatable)
        assertNull(empty.supported)
        assertEquals("Device", empty.displayName)

        val wrong = NetworkParser.parseDevice(
            """{"id":null,"name":"","model":42,"ipAddress":null,"state":"REBOOTING_SOON","supported":"yes","firmwareUpdatable":1,
               "features":"gateway","interfaces":{"ports":[{"idx":"x","state":"FLAPPING","maxSpeedMbps":"1000","poe":{"state":"OVERLOAD"}},7,null],"radios":{}},
               "uplink":"none","adoptedAt":"yesterday"}"""
        )
        assertNull(wrong.id)
        assertNull(wrong.name)
        assertEquals("42", wrong.model)
        assertEquals("42", wrong.displayName)
        assertEquals(DeviceState.UNKNOWN, wrong.state)
        assertNull(wrong.supported)
        assertNull(wrong.firmwareUpdatable)
        assertEquals(DeviceFeatures(), wrong.features)
        assertNull(wrong.uplinkDeviceId)
        assertNull(wrong.adoptedAt)
        assertNull(wrong.radios)
        val port = wrong.ports!!.single()
        assertNull(port.idx)
        assertEquals(LinkState.UNKNOWN, port.state)
        assertEquals(1000, port.maxSpeedMbps)
        assertEquals(PoeState.UNKNOWN, port.poe!!.state)
        assertNull(port.poe!!.enabled)
    }

    @Test
    fun everyKnownDeviceStateAndUnknownOnes() {
        for (state in DeviceState.entries) assertEquals(state, NetworkParser.deviceState(state.name))
        assertEquals(DeviceState.UNKNOWN, NetworkParser.deviceState("SOMETHING_NEW"))
        assertEquals(DeviceState.UNKNOWN, NetworkParser.deviceState(null))
        assertEquals(DeviceState.OFFLINE, NetworkParser.deviceState("offline"))
        assertEquals(ClientType.UNKNOWN, NetworkParser.clientType("SATELLITE"))
        assertEquals(AccessType.UNKNOWN, NetworkParser.accessType("VIP"))
        assertEquals(WifiSecurity.UNKNOWN, NetworkParser.wifiSecurity("WPA4_PERSONAL"))
        assertEquals(LinkState.UNKNOWN, NetworkParser.linkState("TESTING"))
        assertEquals(PoeState.UNKNOWN, NetworkParser.poeState(null))
    }

    @Test
    fun stats() {
        val s = NetworkParser.parseDeviceStats(Fixtures.GATEWAY_STATS, fetchedAt = 123L)
        assertEquals(1234567L, s.uptimeSec)
        assertEquals(17.25, s.cpuPct!!, 0.0001)
        assertEquals(21.75, s.memPct!!, 0.0001)
        assertEquals(0.42, s.loadAverage1Min!!, 0.0001)
        assertEquals(0.51, s.loadAverage5Min!!, 0.0001)
        assertEquals(0.63, s.loadAverage15Min!!, 0.0001)
        assertEquals(18500L, s.uplinkTxBps)
        assertEquals(27250L, s.uplinkRxBps)
        assertEquals(java.time.Instant.parse("2026-03-14T09:26:11Z").toEpochMilli(), s.lastHeartbeatAt)
        assertEquals(java.time.Instant.parse("2026-03-14T09:26:41Z").toEpochMilli(), s.nextHeartbeatAt)
        assertEquals(emptyList<NetRadioStats>(), s.radios)
        assertEquals(123L, s.fetchedAt)
    }

    @Test
    fun statsWithRadios() {
        val s = NetworkParser.parseDeviceStats(Fixtures.AP_STATS)
        assertEquals(listOf(NetRadioStats(2.4, 11.5), NetRadioStats(5.0, 9.25), NetRadioStats(6.0, 18.75)), s.radios)
        assertEquals(0L, s.uplinkRxBps)
        assertNull(s.fetchedAt)
    }

    @Test
    fun statsWithMissingFields() {
        val sparse = NetworkParser.parseDeviceStats(Fixtures.SPARSE_STATS)
        assertNull(sparse.loadAverage1Min)
        assertNull(sparse.uplinkRxBps)
        assertNull(sparse.uplinkTxBps)
        assertEquals(87.25, sparse.memPct!!, 0.0001)

        val empty = NetworkParser.parseDeviceStats("{}")
        assertNull(empty.uptimeSec)
        assertNull(empty.cpuPct)
        assertNull(empty.memPct)
        assertNull(empty.lastHeartbeatAt)
        assertNull(empty.nextHeartbeatAt)
        assertEquals(emptyList<NetRadioStats>(), empty.radios)

        val odd = NetworkParser.parseDeviceStats(
            """{"uptimeSec":-5,"cpuUtilizationPct":"12.5","memoryUtilizationPct":null,"uplink":{"rxRateBps":3000000000},
               "nextHeartbeatAt":"not a date","interfaces":{"radios":[{},{"txRetriesPct":30}]}}"""
        )
        assertNull(odd.uptimeSec)
        assertEquals(12.5, odd.cpuPct!!, 0.0001)
        assertNull(odd.memPct)
        assertEquals("larger than an int", 3_000_000_000L, odd.uplinkRxBps)
        assertNull(odd.nextHeartbeatAt)
        assertEquals(listOf(NetRadioStats(null, null), NetRadioStats(null, 30.0)), odd.radios)
    }

    @Test
    fun timestamps() {
        assertEquals(0L, NetworkParser.parseTime("1970-01-01T00:00:00Z"))
        assertEquals(1500L, NetworkParser.parseTime("1970-01-01T00:00:01.500Z"))
        assertEquals(0L, NetworkParser.parseTime("1970-01-01T02:00:00+02:00"))
        assertNull(NetworkParser.parseTime(""))
        assertNull(NetworkParser.parseTime(null))
        assertNull(NetworkParser.parseTime("12345"))
    }

    @Test
    fun clients() {
        val page = NetworkParser.parseClients(Fixtures.CLIENTS)
        assertEquals(4, page.items.size)
        val wireless = page.items[0]
        assertEquals(ClientType.WIRELESS, wireless.type)
        assertEquals("Kitchen Lamp", wireless.name)
        assertEquals("192.0.2.211", wireless.ip)
        assertEquals("02:00:00:00:10:01", wireless.mac)
        assertEquals(Fixtures.AP, wireless.uplinkDeviceId)
        assertEquals(java.time.Instant.parse("2026-02-20T06:07:08Z").toEpochMilli(), wireless.connectedAt)
        assertEquals(AccessType.DEFAULT, wireless.access)
        assertEquals(ClientType.WIRED, page.items[1].type)
        val vpn = page.items[2]
        assertEquals(ClientType.VPN, vpn.type)
        assertNull(vpn.ip)
        assertNull(vpn.mac)
        assertNull(vpn.connectedAt)
        assertNull(vpn.uplinkDeviceId)
        assertEquals(AccessType.GUEST, page.items[3].access)
    }

    @Test
    fun clientWithUnknownTypeAndNothingElse() {
        val c = NetworkParser.parseClient(JSONObject("""{"type":"HOLOGRAM"}"""))
        assertEquals(ClientType.UNKNOWN, c.type)
        assertEquals(AccessType.UNKNOWN, c.access)
        assertNull(c.id)
        assertNull(c.name)
        assertEquals(ClientType.TELEPORT, NetworkParser.parseClient(JSONObject("""{"type":"TELEPORT"}""")).type)
    }

    @Test
    fun networks() {
        val items = NetworkParser.parseNetworks(Fixtures.NETWORKS).items
        assertEquals(NetNetwork("dddddddd-0000-4000-8000-000000000001", "Cameras", 42, true, false), items[0])
        assertEquals(NetNetwork("dddddddd-0000-4000-8000-000000000002", "Main", 1, true, true), items[1])
        assertEquals(listOf(NetNetwork(null, null, null, null, null)), NetworkParser.parseNetworks("""{"data":[{}]}""").items)
    }

    @Test
    fun wifi() {
        val items = NetworkParser.parseWifi(Fixtures.WIFI).items
        assertEquals("TestNet", items[0].name)
        assertEquals(true, items[0].enabled)
        assertEquals(listOf(2.4, 5.0, 6.0), items[0].frequenciesGHz)
        assertEquals(WifiSecurity.WPA2_WPA3_PERSONAL, items[0].security)
        assertEquals("an IoT network lists no bands", emptyList<Double>(), items[1].frequenciesGHz)
        assertEquals(false, items[1].enabled)
        assertEquals(WifiSecurity.WPA2_PERSONAL, items[1].security)
        val odd = NetworkParser.parseWifi("""{"data":[{"securityConfiguration":{"type":"WPA9"},"broadcastingFrequenciesGHz":[5,"six",null]}]}""").items.single()
        assertEquals(WifiSecurity.UNKNOWN, odd.security)
        assertEquals(listOf(5.0), odd.frequenciesGHz)
        assertNull(odd.name)
    }

    @Test
    fun wans() {
        val items = NetworkParser.parseWans(Fixtures.WANS).items
        assertEquals(listOf("Primary WAN", "Backup WAN"), items.map { it.name })
    }

    @Test
    fun pendingDevices() {
        val page = NetworkParser.parsePendingDevices(Fixtures.PENDING)
        assertEquals(listOf(NetPendingDevice("02:00:00:00:20:01", "192.0.2.77", "U6 Mesh", DeviceState.PENDING_ADOPTION)), page.items)
    }

    @Test
    fun emptyList() {
        for (parse in listOf<(String) -> NetPage<*>>(
            NetworkParser::parseSites, NetworkParser::parseDevices, NetworkParser::parseClients, NetworkParser::parseNetworks,
            NetworkParser::parseWifi, NetworkParser::parseWans, NetworkParser::parsePendingDevices,
        )) {
            val page = parse(Fixtures.EMPTY_PAGE)
            assertTrue(page.items.isEmpty())
            assertEquals(0, page.count)
            assertEquals(0L, page.totalCount)
        }
        // No envelope at all, or data of the wrong type, is an empty page rather than a crash.
        assertTrue(NetworkParser.parseDevices("{}").items.isEmpty())
        assertTrue(NetworkParser.parseDevices("""{"data":"none","count":"x"}""").items.isEmpty())
        assertTrue(NetworkParser.parseDevices("""{"data":[1,"two",null,[]]}""").items.isEmpty())
    }

    @Test
    fun notJsonThrowsJsonException() {
        for (body in listOf("", "<html>Login</html>", "[]", "null")) {
            try {
                NetworkParser.parseDevices(body)
                fail("should throw for: $body")
            } catch (e: JSONException) {
                // expected: the API client turns this into a Failure
            }
        }
    }
}
