package com.wgtunnelx.xray

import com.wgtunnelx.xray.config.RuleProblem
import com.wgtunnelx.xray.config.RuleValidator
import com.wgtunnelx.xray.config.SessionParams
import com.wgtunnelx.xray.config.XrayConfigBuilder
import com.wgtunnelx.xray.data.RoutingSettingsStore
import com.wgtunnelx.xray.data.RuleCodec
import com.wgtunnelx.xray.geo.GeoCatalog
import com.wgtunnelx.xray.model.DnsOptions
import com.wgtunnelx.xray.model.RouteTarget
import com.wgtunnelx.xray.model.RoutingPresets
import com.wgtunnelx.xray.model.RoutingRule
import com.wgtunnelx.xray.model.RoutingSettings
import com.wgtunnelx.xray.model.TelegramApps
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class XrayConfigBuilderTest {

    private val params =
        SessionParams(
            socksPort = 40000,
            socksUser = "u",
            socksPass = "p",
            tunnelDns = listOf("10.2.0.1"),
            tunnelNetworks = listOf("10.2.0.0/24"),
            tunnelHasIpv6 = false,
            packageUids = mapOf("org.telegram.messenger" to 10123),
        )

    private fun build(settings: RoutingSettings): JsonObject =
        Json.parseToJsonElement(XrayConfigBuilder.build(settings, params)).jsonObject

    private fun JsonObject.rules(): List<JsonObject> =
        this["routing"]!!.jsonObject["rules"]!!.jsonArray.map { it.jsonObject }

    private fun JsonObject.outbound(): String = this["outboundTag"]!!.jsonPrimitive.content

    @Test
    fun `socks outbound points at the local tunnel proxy`() {
        val config = build(RoutingSettings(enabled = true))
        val proxy = config["outbounds"]!!.jsonArray.first().jsonObject
        assertEquals("proxy", proxy["tag"]!!.jsonPrimitive.content)
        // flat: Xray-core 26.12.22 refuses the nested "servers"
        assertEquals(
            Json.parseToJsonElement(
                """{"address":"127.0.0.1","port":40000,"user":"u","pass":"p"}"""
            ),
            proxy["settings"],
        )
    }

    @Test
    fun `tun inbound sniffs for routing only`() {
        val tun = build(RoutingSettings()).let { it["inbounds"]!!.jsonArray.first().jsonObject }
        assertEquals("tun", tun["protocol"]!!.jsonPrimitive.content)
        val sniffing = tun["sniffing"]!!.jsonObject
        assertEquals("true", sniffing["routeOnly"]!!.jsonPrimitive.content)
        assertEquals(
            listOf("http", "tls", "quic"),
            sniffing["destOverride"]!!.jsonArray.map { it.jsonPrimitive.content },
        )
    }

    @Test
    fun `rule order is dns hijack, dns servers, tunnel networks, lan, ipv6, user rules, catch all`() {
        val rules = build(RoutingSettings(rules = RoutingPresets.RUSSIA_DIRECT.rules)).rules()
        assertEquals("dns-out", rules[0].outbound())
        assertEquals("proxy", rules[1].outbound()) // dns-remote
        assertEquals("direct", rules[2].outbound()) // dns-direct
        assertEquals(
            listOf("10.2.0.0/24"),
            rules[3]["ip"]!!.jsonArray.map { it.jsonPrimitive.content },
        )
        assertEquals("proxy", rules[3].outbound())
        assertEquals("direct", rules[4].outbound()) // LAN
        assertEquals("block", rules[5].outbound()) // IPv6, the tunnel has none
        assertEquals(
            "geosite:category-ru",
            rules[6]["domain"]!!.jsonArray.first().jsonPrimitive.content,
        )
        assertEquals("direct", rules[6].outbound())
        val last = rules.last()
        assertEquals("tcp,udp", last["network"]!!.jsonPrimitive.content)
        assertEquals("proxy", last.outbound())
    }

    @Test
    fun `disallowed ips go direct ahead of tunnel networks and user rules`() {
        val settings =
            RoutingSettings(
                rules =
                    listOf(
                        RoutingRule(target = RouteTarget.TUNNEL, ips = listOf("203.0.113.0/24")),
                    ),
            )
        val withBypass =
            params.copy(
                tunnelNetworks = listOf("10.0.0.0/8"),
                directNetworks = listOf("10.5.0.0/16", "203.0.113.7/32", "10.5.0.0/16"),
            )
        val rules =
            Json.parseToJsonElement(XrayConfigBuilder.build(settings, withBypass))
                .jsonObject
                .rules()
        assertEquals("direct", rules[3].outbound())
        assertEquals(
            listOf("10.5.0.0/16", "203.0.113.7/32"),
            rules[3]["ip"]!!.jsonArray.map { it.jsonPrimitive.content },
        )
        assertEquals(
            listOf("10.0.0.0/8"),
            rules[4]["ip"]!!.jsonArray.map { it.jsonPrimitive.content },
        )
        assertEquals("proxy", rules[4].outbound())

        // without DisallowedIPs the config has no such rule
        assertEquals(build(settings).rules().size, rules.size - 1)
    }

    @Test
    fun `ipv6 is refused before user rules only when the tunnel cannot carry it`() {
        val settings = RoutingSettings(rules = RoutingPresets.RUSSIA_DIRECT.rules)
        fun ipv6Rule(rules: List<JsonObject>) = rules.indexOfFirst { r ->
            r["ip"]?.jsonArray?.any { it.jsonPrimitive.content == "::/0" } == true
        }

        val rules = build(settings).rules()
        val refused = ipv6Rule(rules)
        assertTrue(refused >= 0)
        assertEquals("block", rules[refused].outbound())
        // after the DNS hijack (the TUN's IPv6 resolver must keep working) and the LAN bypass
        assertTrue(refused > rules.indexOfFirst { it["port"]?.jsonPrimitive?.content == "53" })
        assertTrue(refused < rules.indexOfFirst { it.containsKey("ruleTag") })

        val withIpv6 =
            Json.parseToJsonElement(
                    XrayConfigBuilder.build(settings, params.copy(tunnelHasIpv6 = true)),
                )
                .jsonObject
                .rules()
        assertEquals(-1, ipv6Rule(withIpv6))
    }

    @Test
    fun `quic that would enter the tunnel is refused, direct quic is left alone`() {
        val settings =
            RoutingSettings(
                rules =
                    listOf(
                        RoutingRule(
                            name = "ru",
                            target = RouteTarget.DIRECT,
                            domains = listOf("domain:ru"),
                        ),
                        RoutingRule(name = "yt", domains = listOf("geosite:youtube")),
                        RoutingRule(name = "tcp only", network = "tcp", domains = listOf("a.com")),
                        RoutingRule(
                            name = "other ports",
                            ports = "80,8000-9000",
                            domains = listOf("b.com"),
                        ),
                        RoutingRule(name = "range", ports = "400-500", domains = listOf("c.com")),
                    ),
            )
        val rules = build(settings).rules()
        val tags = rules.mapNotNull { it["ruleTag"]?.jsonPrimitive?.content }
        assertEquals(
            listOf("ru", "yt (QUIC)", "yt", "tcp only", "other ports", "range (QUIC)", "range"),
            tags,
        )
        val quic = rules.single { it["ruleTag"]?.jsonPrimitive?.content == "yt (QUIC)" }
        assertEquals("block", quic.outbound())
        assertEquals("udp", quic["network"]!!.jsonPrimitive.content)
        assertEquals("443", quic["port"]!!.jsonPrimitive.content)
        assertEquals("geosite:youtube", quic["domain"]!!.jsonArray.single().jsonPrimitive.content)
        // the tunnel catch-all gets its own refusal right in front of it
        val beforeLast = rules[rules.size - 2]
        assertEquals("block", beforeLast.outbound())
        assertEquals("443", beforeLast["port"]!!.jsonPrimitive.content)

        val off = build(settings.copy(blockQuicInTunnel = false)).rules()
        assertTrue(
            off.none { it.outbound() == "block" && it["port"]?.jsonPrimitive?.content == "443" },
        )
        val direct = build(settings.copy(defaultTarget = RouteTarget.DIRECT)).rules()
        assertEquals("direct", direct.last().outbound())
        assertEquals("range", direct[direct.size - 2]["ruleTag"]!!.jsonPrimitive.content)
    }

    @Test
    fun `russian presets send the telegram apps through the tunnel ahead of direct ip rules`() {
        listOf(RoutingPresets.RUSSIA_DIRECT, RoutingPresets.RUSSIA_BLOCKED_ONLY).forEach { preset ->
            val ids = preset.rules.map { it.id }
            val telegram = ids.indexOf(TelegramApps.RULE.id)
            assertTrue("$preset", telegram >= 0)
            assertEquals(RouteTarget.TUNNEL, preset.rules[telegram].target)
            // domain rules for Russian sites stay first, so Telegram's in-app browser keeps them
            // direct; address rules come after, so no Telegram address is decided by them
            val firstIpRule = preset.rules.indexOfFirst { it.ips.isNotEmpty() }
            assertTrue("$preset", telegram < firstIpRule)
        }
        val tg =
            build(RoutingSettings(rules = RoutingPresets.RUSSIA_DIRECT.rules)).rules().single {
                it["ruleTag"]?.jsonPrimitive?.content == TelegramApps.RULE.name
            }
        assertEquals("proxy", tg.outbound())
        assertEquals(listOf("10123"), tg["process"]!!.jsonArray.map { it.jsonPrimitive.content })
    }

    @Test
    fun `version 1 settings from a russian preset get the telegram rule in preset order`() {
        listOf(RoutingPresets.RUSSIA_DIRECT, RoutingPresets.RUSSIA_BLOCKED_ONLY).forEach { preset ->
            val old =
                RoutingSettings(
                    version = 1,
                    rules = preset.rules.filter { it.id != TelegramApps.RULE.id },
                )
            val migrated = old.migrated()
            assertEquals(RoutingSettings.CURRENT_VERSION, migrated.version)
            assertEquals("$preset", preset.rules.map { it.id }, migrated.rules.map { it.id })
            assertEquals(migrated, migrated.migrated())
        }
    }

    @Test
    fun `migration leaves hand written and telegram aware rules alone`() {
        val custom = listOf(RoutingRule(id = "mine", domains = listOf("example.com")))
        assertEquals(custom, RoutingSettings(version = 1, rules = custom).migrated().rules)

        val ownTelegram =
            RoutingPresets.RUSSIA_DIRECT.rules.filter { it.id != TelegramApps.RULE.id } +
                RoutingRule(
                    id = "my-tg",
                    target = RouteTarget.DIRECT,
                    packages = listOf("org.telegram.messenger"),
                )
        val migrated = RoutingSettings(version = 1, rules = ownTelegram).migrated()
        assertEquals(ownTelegram, migrated.rules)
        assertEquals(RoutingSettings.CURRENT_VERSION, migrated.version)
    }

    @Test
    fun `default direct sends the catch all direct`() {
        val rules = build(RoutingSettings(defaultTarget = RouteTarget.DIRECT)).rules()
        assertEquals("direct", rules.last().outbound())
    }

    @Test
    fun `disabled and empty rules are skipped`() {
        val settings =
            RoutingSettings(
                bypassLan = false,
                blockQuicInTunnel = false,
                rules =
                    listOf(
                        RoutingRule(name = "off", enabled = false, domains = listOf("a.com")),
                        RoutingRule(name = "empty"),
                        RoutingRule(name = "on", domains = listOf("b.com")),
                    ),
            )
        val userRules = build(settings).rules().filter { it.containsKey("ruleTag") }
        assertEquals(listOf("on"), userRules.map { it["ruleTag"]!!.jsonPrimitive.content })
    }

    @Test
    fun `app rules become uid process matchers and missing apps drop the rule`() {
        val settings =
            RoutingSettings(
                blockQuicInTunnel = false,
                rules =
                    listOf(
                        RoutingRule(name = "tg", packages = listOf("org.telegram.messenger")),
                        RoutingRule(name = "ghost", packages = listOf("not.installed")),
                    ),
            )
        val userRules = build(settings).rules().filter { it.containsKey("ruleTag") }
        assertEquals(1, userRules.size)
        assertEquals("10123", userRules[0]["process"]!!.jsonArray.first().jsonPrimitive.content)
    }

    @Test
    fun `dns servers follow the routing`() {
        val dns =
            build(RoutingSettings(rules = RoutingPresets.RUSSIA_DIRECT.rules))["dns"]!!.jsonObject
        val servers = dns["servers"]!!.jsonArray.map { it.jsonObject }
        // direct domains are resolved by the direct resolver, everything else through the tunnel
        assertEquals("localhost", servers[0]["address"]!!.jsonPrimitive.content)
        assertTrue(
            servers[0]["domains"]!!.jsonArray.any {
                it.jsonPrimitive.content == "geosite:category-ru"
            },
        )
        assertEquals("10.2.0.1", servers[1]["address"]!!.jsonPrimitive.content)
        assertNull(servers[1]["domains"])
        assertEquals("UseIPv4", dns["queryStrategy"]!!.jsonPrimitive.content)
    }

    @Test
    fun `remote dns falls back to cloudflare without tunnel dns`() {
        val resolved =
            XrayConfigBuilder.resolveRemoteDns(DnsOptions(), params.copy(tunnelDns = emptyList()))
        assertEquals(DnsOptions.FALLBACK_REMOTE_DNS, resolved)
        assertEquals(
            "tcp://8.8.8.8",
            XrayConfigBuilder.resolveRemoteDns(DnsOptions(remote = "tcp://8.8.8.8"), params),
        )
    }

    @Test
    fun `fake dns adds pool and disables routeOnly`() {
        val config = build(RoutingSettings(dns = DnsOptions(fakeDns = true)))
        assertTrue(config.containsKey("fakedns"))
        val sniffing = config["inbounds"]!!.jsonArray.first().jsonObject["sniffing"]!!.jsonObject
        assertEquals("false", sniffing["routeOnly"]!!.jsonPrimitive.content)
        assertEquals(
            "IPIfNonMatch",
            config["routing"]!!.jsonObject["domainStrategy"]!!.jsonPrimitive.content,
        )
    }

    @Test
    fun `custom config placeholders are replaced`() {
        val custom =
            """{"outbounds":[{"port":{{SOCKS_PORT}},"user":"{{SOCKS_USER}}","pass":"{{SOCKS_PASS}}"}]}"""
        val out =
            XrayConfigBuilder.build(
                RoutingSettings(useCustomConfig = true, customConfig = custom),
                params,
            )
        assertEquals("""{"outbounds":[{"port":40000,"user":"u","pass":"p"}]}""", out)
    }

    private fun buildCustom(custom: String): String =
        XrayConfigBuilder.build(
            RoutingSettings(useCustomConfig = true, customConfig = custom),
            params,
        )

    private fun customSettings(custom: String): List<JsonObject?> =
        Json.parseToJsonElement(buildCustom(custom)).jsonObject["outbounds"]!!.jsonArray.map {
            it.jsonObject["settings"]?.jsonObject
        }

    @Test
    fun `nested outbounds of a saved custom config are flattened`() {
        val out =
            customSettings(
                """
                {
                  // saved by an older version
                  "outbounds": [
                    {"tag": "proxy", "protocol": "socks", "settings": {"servers": [
                      {"address": "127.0.0.1", "port": {{SOCKS_PORT}},
                       "users": [{"user": "{{SOCKS_USER}}", "pass": "{{SOCKS_PASS}}"}]}]}},
                    {"protocol": "vless", "settings": {"vnext": [
                      {"address": "a.example", "port": 443,
                       "users": [{"id": "x", "encryption": "none"}]}]}},
                    {"protocol": "trojan", "settings": {"servers": [
                      {"address": "b.example", "port": 443, "password": "s"}]}},
                    {"protocol": "freedom"}
                  ],
                  "dns": {"servers": ["1.1.1.1"]}
                }
                """
            )
        assertEquals(
            listOf(
                """{"address":"127.0.0.1","port":40000,"user":"u","pass":"p"}""",
                """{"address":"a.example","port":443,"id":"x","encryption":"none"}""",
                """{"address":"b.example","port":443,"password":"s"}""",
            )
                .map { Json.parseToJsonElement(it) } + null,
            out,
        )
    }

    @Test
    fun `custom config without nested outbounds stays as written`() {
        val flat =
            """{ "outbounds": [ {"protocol":"socks","settings":{"address":"h","port":1}} ], "dns": {"servers":["1.1.1.1"]} } // mine"""
        assertEquals(flat, buildCustom(flat))
        assertEquals("not json", buildCustom("not json"))
        val two =
            """{"outbounds":[{"protocol":"socks","settings":{"servers":[{"address":"a"},{"address":"b"}]}}]}"""
        assertEquals(two, buildCustom(two))
    }

    @Test
    fun `validator reports unknown categories and missing files`() {
        val rule =
            RoutingRule(
                name = "r",
                domains = listOf("geosite:youtube", "geosite:nope"),
                ips = listOf("geoip:ru"),
            )
        val problems = RuleValidator.validateRule(rule, setOf("youtube"), null)
        assertTrue(problems.contains(RuleProblem.UnknownCategory("r", "geosite.dat", "nope")))
        assertTrue(problems.contains(RuleProblem.MissingGeoFile("r", "geoip.dat")))
        assertEquals(2, problems.size)
    }

    @Test
    fun `validator checks ips ports and networks`() {
        val rule =
            RoutingRule(
                name = "r",
                ips = listOf("10.0.0.0/8", "fc00::/7", "300.1.1.1", "1.1.1.1/40"),
                ports = "53,443,1000-2000",
                network = "tcp,udp",
                protocols = listOf("tls", "ftp"),
            )
        val invalid =
            RuleValidator.validateRule(rule, emptySet(), emptySet()).map {
                (it as RuleProblem.InvalidValue).value
            }
        assertEquals(listOf("300.1.1.1", "1.1.1.1/40", "ftp"), invalid)
        assertTrue(
            RuleValidator.validateRule(RoutingRule(ports = "70000"), null, null).isNotEmpty(),
        )
        assertFalse(RuleValidator.isIpOrCidr("example.com"))
    }

    @Test
    fun `presets only use categories present in the runetfreedom database`() {
        val known =
            setOf(
                "category-ru",
                "ru-available-only-inside",
                "ru-blocked",
                "youtube",
                "instagram",
                "facebook",
                "twitter",
                "discord",
                "telegram",
                "openai",
                "anthropic",
                "category-ads-all",
                "ru",
                "private",
            )
        RoutingPresets.entries.forEach { preset ->
            val problems =
                RuleValidator.validate(RoutingSettings(rules = preset.rules), known, known)
            assertTrue("$preset: $problems", problems.isEmpty())
        }
    }

    @Test
    fun `v2rayNG rules round trip through the codec`() {
        val input =
            """
            [
              {"remarks":"Block udp443","outboundTag":"block","port":"443","network":"udp"},
              {"remarks":"Direct RU","outboundTag":"direct","domain":["geosite:category-ru"]},
              {"remarks":"Proxy","outboundTag":"proxy","ip":["geoip:telegram"],"enabled":false},
              {"remarks":"Other","outboundTag":"my-balancer","domain":["x.com"]},
              {"inboundTag":["socks"],"outboundTag":"direct","port":"53"}
            ]
            """
        val result = RuleCodec.import(input)
        assertEquals(3, result.rules.size)
        assertEquals(2, result.skipped)
        assertEquals(RouteTarget.BLOCK, result.rules[0].target)
        assertFalse(result.rules[2].enabled)
        val again = RuleCodec.import(RuleCodec.export(result.rules)).rules
        assertEquals(result.rules.map { it.copy(id = "") }, again.map { it.copy(id = "") })
    }

    @Test
    fun `xray config rules are imported`() {
        val input =
            """{"routing":{"rules":[{"type":"field","outboundTag":"direct","ip":["geoip:private"]}]}}"""
        val result = RuleCodec.import(input)
        assertEquals(listOf("geoip:private"), result.rules.single().ips)
    }

    @Test
    fun `settings json tolerates unknown fields and keeps defaults`() {
        val json = """{"enabled":true,"futureField":42,"defaultTarget":"direct"}"""
        val settings =
            RoutingSettingsStore.JSON.decodeFromString(RoutingSettings.serializer(), json)
        assertTrue(settings.enabled)
        assertEquals(RouteTarget.DIRECT, settings.defaultTarget)
        assertEquals(RoutingSettings().rules, settings.rules)
    }

    @Test
    fun `geo catalog reads category codes`() {
        val bytes = geoList("YOUTUBE", "CATEGORY-RU")
        assertEquals(
            listOf("YOUTUBE", "CATEGORY-RU"),
            GeoCatalog.readCodes(ByteArrayInputStream(bytes)),
        )
    }

    /** Builds a minimal GeoSiteList: entry{ country_code, domain{ value } }. */
    private fun geoList(vararg codes: String): ByteArray {
        val out = ByteArrayOutputStream()
        codes.forEach { code ->
            val entry = ByteArrayOutputStream()
            entry.write(0x0A)
            entry.write(code.length)
            entry.write(code.toByteArray())
            val domain = byteArrayOf(0x12, 0x05, 0x08, 0x02, 0x12, 0x01, 'a'.code.toByte())
            entry.write(domain)
            out.write(0x0A)
            out.write(entry.size())
            out.write(entry.toByteArray())
        }
        return out.toByteArray()
    }
}
