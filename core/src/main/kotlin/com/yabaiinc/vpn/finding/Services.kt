package com.yabaiinc.vpn.finding

import com.yabaiinc.vpn.engine.Bytes
import com.yabaiinc.vpn.engine.Page
import com.yabaiinc.vpn.engine.Tunnel
import com.yabaiinc.vpn.engine.TunnelError
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.IOException
import java.net.URI

const val FULL = "full"
const val ORIGINALS = "originals"
const val BLOCKED = "blocked"
const val ERROR = "error"

/** The right country, from a service that only says later if it accepts a VPN. */
const val COUNTRY = "country"
const val WRONG_COUNTRY = "wrong_country"
const val UNCONFIRMED = "unconfirmed"

/** As FULL, but seen by a signed-in member. See [Confirmed]. */
const val CONFIRMED = "confirmed"

/** It accepts visitors, but is known to refuse members at many such servers. */
const val UNSURE = "unsure"

class Service(
    val key: String,
    val name: String,
    val url: String = "",
    /** Where it is offered. Empty: in many places. */
    val countries: Set<String> = emptySet(),
    val namesCountry: Boolean = false,
    val headers: Map<String, String> = emptyMap(),
    val data: String? = null,
    val enough: ((Bytes) -> Boolean)? = null,
    val read: (Page) -> Found = { Found(ERROR) },
) {
    val site: String get() = "https://" + Services.SITES.getValue(key)

    fun offeredIn(country: String) = countries.isEmpty() || country in countries
}

/**
 * Finds out which streaming services accept an internet address.
 *
 * This is unofficial. Each service is asked one small question that its own website or player also
 * asks, without an account, and the answer shows which country it sees or whether it has recognised a
 * VPN. That does not prove that a video will play. Netflix needs more than one question.
 *
 * The rules are those of the desktop app, and are tested with the same examples.
 */
object Services {
    // -- reading answers ----------------------------------------------------

    private fun country(pattern: String, text: String) = Regex(pattern).find(text)?.groupValues?.get(1)?.uppercase().orEmpty()

    /** For services that give one of a few well-known answers. */
    private fun choose(works: String, abroad: String, vpn: String = ""): (Page) -> Found = { page ->
        val text = page.text
        Found(if (vpn.isNotEmpty() && vpn in text) BLOCKED else if (works in text) FULL else if (abroad in text) WRONG_COUNTRY else ERROR)
    }

    /** For services that tell visitors which country they are in. */
    private fun sees(pattern: String, status: String = COUNTRY): (Page) -> Found = { page ->
        val country = country(pattern, page.text)
        Found(if (country.isEmpty()) ERROR else status, country)
    }

    private fun byStatus(vararg meanings: Pair<Int, String>): (Page) -> Found = { Found(meanings.toMap()[it.status] ?: ERROR) }

    private fun unlessSentTo(place: String): (Page) -> Found = {
        Found(if (place in it.place) WRONG_COUNTRY else if (it.status == 200) FULL else ERROR)
    }

    private fun has(pattern: String): (Bytes) -> Boolean {
        val regex = Regex(pattern)
        return { it.has(regex) }
    }

    private val SOME: (Bytes) -> Boolean = { it.size > 0 }
    private val JSON = mapOf("Content-Type" to "application/json")
    private const val TERRITORY = "\"currentTerritory\":\"(\\w\\w)\""

    // -- the services -------------------------------------------------------

    private val JAPAN = setOf("JP")
    private val KOREA = setOf("KR")
    private val RUSSIA = setOf("RU")
    private val TAIWAN = setOf("TW")
    private val USA = setOf("US")
    private val UK = setOf("GB")
    private val CANADA = setOf("CA")
    private val AUSTRALIA = setOf("AU")
    private val GERMANY = setOf("DE")
    private val FRANCE = setOf("FR")
    private val VIETNAM = setOf("VN")
    private val INDIA = setOf("IN")

    val NETFLIX = Service("netflix", "Netflix", namesCountry = true)

    // U-NEXT answers only questions worded exactly like those of its own website.
    private val UNEXT_QUERY = $$"""
        query cosmo_getPlaylistUrl(
          $code: String
          $playMode: String
          $bitrateLow: Int
          $bitrateHigh: Int
          $validationOnly: Boolean
        ) {
          webfront_playlistUrl(
            code: $code
            playMode: $playMode
            bitrateLow: $bitrateLow
            bitrateHigh: $bitrateHigh
            validationOnly: $validationOnly
          ) {
            subTitle
            playToken
            playTokenHash
            beaconSpan
            result {
              errorCode
              errorMessage
              __typename
            }
            resultStatus
            licenseExpireDate
            urlInfo {
              code
              startPoint
              resumePoint
              endPoint
              endrollStartPosition
              holderId
              saleTypeCode
              sceneSearchList {
                IMS_AD1
                IMS_L
                IMS_M
                IMS_S
                __typename
              }
              movieProfile {
                cdnId
                type
                playlistUrl
                movieAudioList {
                  audioType
                  __typename
                }
                licenseUrlList {
                  type
                  licenseUrl
                  __typename
                }
                __typename
              }
              umcContentId
              movieSecurityLevelCode
              captionFlg
              dubFlg
              commodityCode
              movieAudioList {
                audioType
                __typename
              }
              moviePartsPositionList {
                type
                fromSeconds
                endSeconds
                hasRemainingPart
                __typename
              }
              __typename
            }
            __typename
          }
        }
    """.trimIndent()

    // The key is public: Sky's website gives it to every visitor.
    private const val SKY_KEY =
        "BCpkADawqM0OXCLe4eIkpyuir8Ssf3kIQAM62a1KMa4-1_vTOWQIxoHHD4-oL-dPmlp-rLoS-WIAcaAMKuZVMR57QY4uLAmP" +
        "4Ov3V416hHbqr0GNNtzVXamJ6d4-rA3Xi98W-8wtypdEyjGEZNepUCt3D7UdMthbsG-Ean3V4cafT4nZX03st5HlyK1chp51" +
        "SfA-vKcAOhHZ4_Oa9TTN61tEH6YqML9PWGyKrbuN5myICcGsFzP3R2aOF8c5rPCHT2ZAiG7MoavHx8WMjhfB0QdBr2fphX24" +
        "CSpUKlcjEnQJnBiA1AdLg9iyReWrAdQylX4Eyhw5OwKiCGJznfgY6BDtbUmeq1I9r9RfmhP5bfxVGjILSEFZgXbMqGOvYdrd" +
        "are0aW2fTCxeHdHt0vyKOWTC6CS1lrGJF2sFPKn1T1csjVR8s4MODqCBY1PTbHY4A9aZ-2MDJUVJDkOK52hGej6aXE5b9N9_" +
        "xOT2B9wbXL1B1ZB4JLjeAdBuVtaUOJ44N0aCd8Ns0o02E1APxucQqrjnEociLFNB0Bobe1nkGt3PS74IQcs-eBvWYSpolldM" +
        "H6TKLu8JqgdnM4WIp3FZtTWJRADgAmvF9tVDUG9pcJoRx_CZ4im-rn-AzN3FeOQrM4rTlU3Q8YhSmyEIoxYYqsFDwbFlhsAc" +
        "vqQkgaElYtuciCL5i3U8N4W9rIhPhQJzsPafmLdWxBP_FXicyek25GHFdQzCiT8nf1o860Jv2cHQ4xUNcnP-9blIkLy9JmuB" +
        "2RgUXOHzWsrLGGW6hq9wLUtqwEoxcEAAcNJgmoC0k8HE-Ga-NHXng6EFWnqiOg_mZ_MDd7gmHrrKLkQV"

    val MAJOR = listOf(
        NETFLIX,
        Service("disney", "Disney+", "https://disney.api.edge.bamgrid.com/graph/v1/device/graphql", namesCountry = true,
            // The public key of Disney's website, the same for every visitor.
            headers = JSON + ("Authorization" to "ZGlzbmV5JmJyb3dzZXImMS4wLjA.Cu56AgSfBTDag5NiRA81oLHkDZfu5L3CKadnefEAY84"),
            data = buildJsonObject {
                put("query", "mutation registerDevice(\$input: RegisterDeviceInput!) { registerDevice(registerDevice: \$input) { grant { grantType assertion } } }")
                putJsonObject("variables") {
                    putJsonObject("input") {
                        put("deviceFamily", "browser")
                        put("applicationRuntime", "chrome")
                        put("deviceProfile", "windows")
                        put("deviceLanguage", "en")
                        putJsonObject("attributes") {
                            putJsonArray("osDeviceIds") {}
                            put("manufacturer", "microsoft")
                            put("model", JsonNull)
                            put("operatingSystem", "windows")
                            put("operatingSystemVersion", "10.0")
                            put("browserName", "chrome")
                            put("browserVersion", "131.0.0")
                        }
                    }
                }
            }.toString()) { page ->
            val country = country("\"countryCode\":\"(\\w\\w)\"", page.text)
            if (country.isNotEmpty()) Found(if ("\"inSupportedLocation\":true" in page.text) FULL else BLOCKED, country)
            // Both are how it turns a recognised VPN away.
            else Found(if (page.status == 403 || "Forbidden location" in page.text) BLOCKED else ERROR)
        },
        Service("prime", "Prime Video", "https://www.primevideo.com/offers/nonprimehomepage", namesCountry = true,
            enough = has(TERRITORY), read = sees(TERRITORY)),
    )

    // What each of these really answers, at home and abroad, was seen through servers in those
    // countries when the desktop app was made.
    val LOCAL = listOf(
        // Japan
        Service("abema", "ABEMA", "https://api.abema.io/v1/ip/check?device=android", JAPAN, namesCountry = true) { page ->
            if ("anonymous_ip" in page.text) Found(BLOCKED) else sees("\"isoCountryCode\":\"(\\w\\w)\"", FULL)(page)
        },
        // It also says "foreign" to VPNs inside Japan.
        Service("dmm", "DMM TV", "https://api.beacon.dmm.com/v1/streaming/start", JAPAN, headers = JSON,
            data = """{"player_name": "dmmtv_browser", "player_version": "0.0.0", "content_type_detail": "VOD_SVOD", "content_id": "11uvjcm4fw2wdu7drtd1epnvz", "purchase_product_id": null}""",
            read = choose("UNAUTHORIZED", "FOREIGN")),
        Service("fod", "FOD", "https://geocontrol1.stream.ne.jp/fod-geo/check.xml", JAPAN, read = choose("TYPE=\"true\"", "TYPE=\"false\"")),
        // The empty question is either misunderstood, in Japan, or not even read.
        Service("lemino", "Lemino", "https://if.lemino.docomo.ne.jp/v1/user/delivery/watch/ready", JAPAN, headers = JSON, data = "{}",
            read = choose("WEBW300100", "WEBW100100")),
        Service("radiko", "radiko", "https://radiko.jp/area", JAPAN, read = choose("class=\"JP", "class=\"OUT\"")),
        Service("telasa", "TELASA", "https://api-videopass-anon.kddi-video.com/v1/playback/system_status", JAPAN,
            headers = mapOf("X-Device-ID" to "d36f8e6b-e344-4f5e-9a55-90aeb3403799"), read = choose("\"type\":\"OK\"", "IPLocationNotAllowed")),
        Service("unext", "U-NEXT", "https://cc.unext.jp/", JAPAN, headers = JSON + ("Origin" to "https://video.unext.jp"),
            data = buildJsonObject {
                put("operationName", "cosmo_getPlaylistUrl")
                put("query", UNEXT_QUERY)
                putJsonObject("variables") {
                    put("code", "ED00479780")
                    put("playMode", "dub")
                    put("bitrateLow", 192)
                    put("bitrateHigh", JsonNull)
                    put("validationOnly", true)
                }
            }.toString()) { page ->
            // 475 asks the visitor to sign in, so the country was accepted. 467 is "abroad".
            Found(when (country("\"resultStatus\":(\\d+)", page.text)) { "200", "475" -> FULL; "467" -> WRONG_COUNTRY; else -> ERROR })
        },
        Service("danime", "d Anime Store", "https://animestore.docomo.ne.jp/animestore/reg_pc", JAPAN) { page ->
            Found(if ("/animestore/auth" in page.place) FULL else if ("overseas_warn" in page.text + page.place) WRONG_COUNTRY else ERROR)
        },
        Service("tver", "TVer", "https://playback.api.streaks.jp/v1/projects/tver-simul-ntv/medias/ref:simul-ntv", JAPAN,
            headers = mapOf("Origin" to "https://tver.jp", "Referer" to "https://tver.jp/"), read = choose("\"project_id\"", "GEO_RESTRICTED")),
        // Korea
        Service("kbs", "KBS", "https://cfpwwwapi.kbs.co.kr/api/v1/landing/live/channel_code/11", KOREA,
            read = choose("\"service_url\":\"https", "\"service_url\":\"\"")),
        Service("mbc", "MBC", "https://mediaapi.imbc.com/Player/OnAirURLUtil?type=PC", KOREA,
            headers = mapOf("Referer" to "https://onair.imbc.com/"), read = choose("\"MediaURL\":\"https", "GEO Block")),
        Service("sbs", "SBS", "https://apis.sbs.co.kr/play-api/1.0/onair/channel/S01?v_type=2&platform=pcweb&protocol=hls&ssl=Y", KOREA,
            read = choose("\"overseas_yn\":\"Y\"", "\"overseas_yn\":\"N\"")),
        Service("tving", "TVING", "https://www.tving.com/", KOREA, enough = has("\"provisionRes\":\\{\"region\"|\"provisioningErrorCode\":\"\\d"),
            read = choose("\"provisionRes\":{\"region\":\"KR\"", "\"provisioningErrorCode\":\"6001\"")),
        // It sends visitors to the language of the place they are in.
        Service("watcha", "Watcha", "https://watcha.com/", KOREA, enough = SOME) { page ->
            Found(if ("/ko/" in page.place) COUNTRY else if ("/browse/" in page.place) WRONG_COUNTRY else ERROR)
        },
        // Russia
        Service("amediateka", "Amediateka", "https://www.amediateka.ru/", RUSSIA, enough = SOME, read = unlessSentTo("/unavailable")),
        Service("onetv", "Channel One", "https://stream.1tv.ru/api/playlist/1tvch-v1_as_array.json", RUSSIA, namesCountry = true,
            read = sees("\"country\":\"(\\w\\w)\"")),
        Service("ivi", "ivi", "https://api.ivi.ru/mobileapi/geocheck/whoami/v6/?app_version=870", RUSSIA, namesCountry = true) { page ->
            val found = sees("\"country_code\":\"(\\w\\w)\"", FULL)(page)
            if ("\"is_anonymous\":true" in page.text) found.copy(status = BLOCKED) else found
        },
        Service("wink", "Wink", "https://wink.ru/", RUSSIA, enough = SOME, read = unlessSentTo("block.wink.ru")),
        // United States
        Service("cw", "The CW", "https://www.cwtv.com/", USA, enough = SOME, read = byStatus(200 to FULL, 452 to WRONG_COUNTRY)),
        Service("fubo", "Fubo", "https://api.fubo.tv/v3/location", USA, headers = mapOf("Origin" to "https://www.fubo.tv"),
            read = choose("\"network_allowed\":true", "NO_SERVICE_IN_COUNTRY", vpn = "\"network_allowed\":false")),
        Service("nbc", "NBC", "https://geolocation.digitalsvc.apps.nbcuni.com/geolocation/live/nbc", USA,
            headers = JSON + mapOf("Accept" to "application/media.geo-v2+json", "app_session_id" to "1"),
            data = """{"adobeMvpdId":null,"serviceZip":null,"device":"web"}""", read = choose("\"restricted\":false", "\"restricted\":true")),
        Service("paramount", "Paramount+", "https://www.paramountplus.com/", USA, enough = SOME, read = unlessSentTo("/intl")),
        Service("peacock", "Peacock", "https://www.peacocktv.com/", USA, enough = SOME, read = unlessSentTo("/unavailable")),
        Service("pluto", "Pluto TV", "https://pluto.tv/", USA, enough = SOME, read = unlessSentTo("/intl")),
        // United Kingdom
        Service("iplayer", "BBC iPlayer", "https://open.live.bbc.co.uk/mediaselector/6/select/version/2.0/mediaset/pc/vpid/bbc_one_london/format/json", UK,
            read = choose("\"media\"", "geolocation")),
        // Inside the UK the question, which names no programme, is simply not found.
        Service("itvx", "ITVX", "https://simulcast.itv.com/playlist/itvonline/ITV", UK) { page ->
            if (page.status == 404) Found(FULL) else choose("\"Playlist\"", "\"geoblock\"", vpn = "\"vpn\"")(page)
        },
        // Canada
        Service("cbc", "CBC Gem", "https://www.cbc.ca/g/stats/js/cbc-stats-top.js", CANADA, namesCountry = true,
            enough = has("\"country\":\"[A-Z]{2}\""), read = sees("\"country\":\"([A-Z]{2})\"")),
        Service("icitele", "ICI Télé", "https://services.radio-canada.ca/media/validation/v2/?appCode=medianetlive&connectionType=hd&deviceType=ipad&idMedia=cbft&multibitrate=true&output=json&tech=hls",
            CANADA, read = choose("/cancb", "/xcancb")),
        // Australia
        Service("nine", "9Now", "https://login.nine.com.au/", AUSTRALIA) { page ->
            Found(if ("/login" in page.place && page.status in listOf(200, 302)) FULL else if ("Geoblocked" in page.text) WRONG_COUNTRY else ERROR)
        },
        Service("ten", "Network 10", "https://e410fasadvz.global.ssl.fastly.net/geo", AUSTRALIA, read = choose("\"allow\": true", "\"allow\": false")),
        Service("seven", "7plus", "https://market-cdn.swm.digital/v1/market/ip/?apikey=web", AUSTRALIA, read = choose("\"postcode\"", "Australia only")),
        Service("iview", "ABC iview", "https://api.iview.abc.net.au/v2/show/abc-kids-live-stream/video/LS1604H001S00?embed=highlightVideo,selectedSeries", AUSTRALIA,
            read = choose("\"playable\":true", "\"playable\":false")),
        Service("sbsau", "SBS On Demand", "https://www.sbs.com.au/api/v3/network?context=odwebsite", AUSTRALIA, namesCountry = true,
            read = sees("\"country_code\":\"(\\w\\w)\"")),
        // Germany, Switzerland, France
        Service("skyde", "Sky", "https://edge.api.brightcove.com/playback/v1/accounts/1050888051001/videos/6247131490001", GERMANY,
            headers = mapOf("Accept" to "application/json;pk=$SKY_KEY", "Origin" to "https://www.sky.de"),
            read = choose("\"sources\"", "CLIENT_GEO", vpn = "anonymizing_proxy")),
        Service("zdf", "ZDF", "https://ssl.zdf.de/geo/de/geo.txt", GERMANY, read = byStatus(200 to FULL, 403 to WRONG_COUNTRY)),
        Service("canal", "Canal+", "https://boutique-tunnel.canalplus.com/", FRANCE) { page ->
            Found(if ("othercountry" in page.place) WRONG_COUNTRY else if (page.status == 403 && "Access Denied" in page.text) BLOCKED
                else if (page.status == 200) FULL else ERROR)
        },
        Service("francetv", "France.tv", "https://geo-info.ftven.fr/ws/edgescape.json", FRANCE, namesCountry = true,
            read = sees("\"country_code\":\"(\\w\\w)\"")),
        // 502 is what it gives to addresses it distrusts, even in France.
        Service("molotov", "Molotov", "https://fapi.molotov.tv/v1/open-europe/is-france", FRANCE) { page ->
            if (page.status == 502) Found(BLOCKED) else choose("\"is_france\":true", "\"is_france\":false")(page)
        },
        Service("tf1", "TF1+", "https://mediainfo.tf1.fr/mediainfocombo/L_TF1?context=MYTF1&pver=5010000", FRANCE, namesCountry = true,
            read = sees("\"country\":\"(\\w\\w)\"")),
        // Spain, Italy
        Service("rtve", "RTVE Play", "https://api.rtve.es/api/videos/1688877.json", setOf("ES"), namesCountry = true,
            read = sees("\"country\":\"(\\w\\w)\"")),
        Service("rai", "RaiPlay", "https://mediapolis.rai.it/relinker/relinkerServlet.htm?cont=2606803&output=64", setOf("IT")) { page ->
            Found(if ("no_available" in page.text) WRONG_COUNTRY else if ("<Mediapolis>" in page.text && "https://" in page.text) FULL else ERROR)
        },
        // Elsewhere in Asia
        Service("vieon", "VieON", "https://api.vieon.vn/backend/cm/v5/geo-check?platform=web", VIETNAM, namesCountry = true,
            read = sees("\"geo_country\":\"(\\w\\w)\"", FULL)),
        // Inside Vietnam the incomplete question is merely not found.
        Service("galaxy", "Galaxy Play", "https://api.glxplay.io/account/device/new", VIETNAM,
            read = choose("\"statusCode\":404", "not available in your region")),
        Service("monomax", "Monomax", "https://www.monomax.me/", setOf("TH"), namesCountry = true,
            enough = has("data-country-code=\"\\w\\w\""), read = sees("data-country-code=\"(\\w\\w)\"")),
        Service("hami", "Hami Video", "https://hamivideo.hinet.net/api/play.do?id=OTT_VOD_0000249064&freeProduct=1", TAIWAN,
            read = choose("06001-107", "06001-106")),
        Service("kktv", "KKTV", "https://api.kktv.me/v3/ipcheck", TAIWAN, read = choose("\"is_allowed\":true", "\"is_allowed\":false")),
        Service("viutv", "ViuTV", "https://api.viu.now.com/p8/3/getLiveURL", setOf("HK"), headers = JSON,
            data = """{"callerReferenceNo":"20210726112323","contentId":"099","contentType":"Channel","channelno":"099","mode":"prod","deviceId":"29b3cb117a635d5b56","deviceType":"ANDROID_WEB"}""",
            read = choose("\"drmToken\"", "GEO_CHECK_FAIL")),
        Service("sonyliv", "SonyLIV", "https://apiv2.sonyliv.com/AGL/1.4/A/ENG/WEB/ALL/USER/ULD", INDIA, namesCountry = true) { page ->
            if ("Geoblocked" in page.text) Found(WRONG_COUNTRY) else sees("\"country_code\": ?\"(\\w\\w)\"")(page)
        },
        Service("zee5", "ZEE5", "https://xtra.zee5.com/country", INDIA, namesCountry = true, read = sees("\"country_code\":\"(\\w\\w)\"")),
        // Several countries
        Service("arte", "ARTE", "https://api.arte.tv/api/player/v2/config/fr/LIVE", setOf("DE", "FR"), namesCountry = true) { page ->
            val country = country("\"userCountryCode\":\"(\\w\\w)\"", page.text)
            Found(if ("\"restrictedArea\":false" in page.text) FULL else if (country.isNotEmpty()) WRONG_COUNTRY else ERROR, country)
        },
        Service("dazn", "DAZN", "https://www.dazn.com/", setOf("JP", "US", "GB", "CA", "DE", "AT", "CH", "IT", "ES", "PT", "FR", "BE"),
            enough = { it.size > 4000 }) { page ->
            Found(if (page.status == 403 && "VPN" in page.text) BLOCKED else if (page.status == 200) FULL else ERROR)
        },
        Service("rakuten", "Rakuten TV", "https://gizmo.rakuten.tv/v3/me/start?device_identifier=web&device_stream_audio_quality=2.0&device_stream_hdr_type=NONE&device_stream_video_quality=FHD",
            setOf("ES", "IT", "FR", "DE", "AT", "CH", "GB", "IE", "PT", "NL", "BE", "PL", "SE", "DK", "NO", "FI"),
            headers = JSON + ("Origin" to "https://www.rakuten.tv"),
            data = """{"device_identifier": "web", "device_metadata": {"app_version": "v5.5.22", "audio_quality": "2.0", "brand": "chrome", "firmware": "XX.XX.XX", "hdr": false, "model": "GENERIC", "os": "Windows 10", "sdk": "112.0.0", "serial_number": "not implemented", "trusted_uid": false, "uid": "00000000-0000-4000-8000-000000000000", "year": 1970}}""",
            read = choose("streaming_drm_types", "forbidden_market", vpn = "forbidden_vpn")),
        Service("viu", "Viu", "https://www.viu.com/", setOf("HK", "TH", "SG", "MY", "ID", "PH"), namesCountry = true, enough = SOME) { page ->
            val country = country("/ott/(\\w\\w)(?:/|$)", page.place)
            if ("no-service" in page.place) Found(WRONG_COUNTRY) else Found(if (country.isEmpty()) ERROR else COUNTRY, country)
        },
    )

    val ALL = (MAJOR + LOCAL).associateBy { it.key }

    /** Where to watch, for the buttons that open a service once connected. */
    val SITES = mapOf(
        "netflix" to "www.netflix.com",
        "disney" to "www.disneyplus.com",
        "prime" to "www.primevideo.com",
        "abema" to "abema.tv",
        "dmm" to "tv.dmm.com/vod/",
        "fod" to "fod.fujitv.co.jp",
        "lemino" to "lemino.docomo.ne.jp",
        "radiko" to "radiko.jp",
        "telasa" to "www.telasa.jp",
        "unext" to "video.unext.jp",
        "danime" to "animestore.docomo.ne.jp/animestore/",
        "tver" to "tver.jp",
        "kbs" to "onair.kbs.co.kr",
        "mbc" to "onair.imbc.com",
        "sbs" to "www.sbs.co.kr/live",
        "tving" to "www.tving.com",
        "watcha" to "watcha.com",
        "amediateka" to "www.amediateka.ru",
        "onetv" to "www.1tv.ru/live",
        "ivi" to "www.ivi.ru",
        "wink" to "wink.ru",
        "cw" to "www.cwtv.com",
        "fubo" to "www.fubo.tv",
        "nbc" to "www.nbc.com",
        "paramount" to "www.paramountplus.com",
        "peacock" to "www.peacocktv.com",
        "pluto" to "pluto.tv",
        "iplayer" to "www.bbc.co.uk/iplayer",
        "itvx" to "www.itv.com",
        "cbc" to "gem.cbc.ca",
        "icitele" to "ici.radio-canada.ca/tele",
        "nine" to "www.9now.com.au",
        "ten" to "10.com.au",
        "seven" to "7plus.com.au",
        "iview" to "iview.abc.net.au",
        "sbsau" to "www.sbs.com.au/ondemand",
        "skyde" to "sport.sky.de",
        "zdf" to "www.zdf.de",
        "canal" to "www.canalplus.com",
        "francetv" to "www.france.tv",
        "molotov" to "www.molotov.tv",
        "tf1" to "www.tf1.fr",
        "rtve" to "www.rtve.es/play/",
        "rai" to "www.raiplay.it",
        "vieon" to "vieon.vn",
        "galaxy" to "galaxyplay.vn",
        "monomax" to "www.monomax.me",
        "hami" to "hamivideo.hinet.net",
        "kktv" to "www.kktv.me",
        "viutv" to "viu.tv",
        "sonyliv" to "www.sonyliv.com",
        "zee5" to "www.zee5.com",
        "arte" to "www.arte.tv",
        "dazn" to "www.dazn.com",
        "rakuten" to "www.rakuten.tv",
        "viu" to "www.viu.com",
    )

    /** The local services in groups: one for each country, and last those of several. */
    val byCountry: List<Pair<Set<String>, List<Service>>> by lazy {
        val (shared, own) = LOCAL.partition { it.countries.size > 1 }
        own.groupBy { it.countries }.toList() + listOf(shared.flatMap { it.countries }.toSet() to shared)
    }

    fun offered(settings: Settings) = ALL.values.filter { it.key in settings.offered }

    /** What a good server should work with. */
    fun wanted(settings: Settings) = offered(settings).filter { it.key in settings.services }

    /** Combine an answer with the country the server should be in. Empty if not tested. */
    fun verdict(service: Service, found: Found?, expected: String): String = when {
        found == null -> ""
        !service.namesCountry || found.status !in listOf(FULL, ORIGINALS, COUNTRY, CONFIRMED) -> found.status
        found.region.isEmpty() || expected.isEmpty() -> UNCONFIRMED
        !found.region.equals(expected, ignoreCase = true) -> WRONG_COUNTRY
        service === NETFLIX && found.status == FULL -> UNSURE
        else -> found.status
    }

    /** As far as is known. */
    fun works(service: Service, found: Found?, expected: String) = verdict(service, found, expected) in listOf(FULL, COUNTRY, CONFIRMED, UNSURE)

    /** Ask a service from a server we are logged in to. Not for Netflix. */
    suspend fun askThrough(tunnel: Tunnel, service: Service): Found {
        val url = URI(service.url)
        val path = url.rawPath + url.rawQuery?.let { "?$it" }.orEmpty()
        repeat(2) {
            try {
                val connection = tunnel.openWebsite(url.host)
                val page = try {
                    connection.get(path, Netflix.BROWSER + service.headers, service.data?.toByteArray(), service.enough)
                } finally {
                    connection.close()
                }
                val found = service.read(page)
                if (found.status != ERROR) return found
            } catch (_: TunnelError) {
            }
        }
        return Found(ERROR)
    }

    /** Ask a service over the phone's current connection. */
    suspend fun ask(service: Service): Found {
        if (service === NETFLIX) return Netflix.check()
        for (follow in listOf(false, true)) {
            // First as in askThrough. Where a page sends us often says enough, and what comes after
            // it, such as the site's login, may not answer us at all.
            val page = try {
                Web.get(service.url, Netflix.BROWSER + service.headers, service.data?.toByteArray(), follow = follow, enough = service.enough)
            } catch (_: IOException) {
                break
            }
            val found = service.read(page)
            if (found.status != ERROR || !follow && page.place.isEmpty()) return found
        }
        return Found(ERROR)
    }

    suspend fun askAll(services: List<Service>): Map<String, Found> = coroutineScope {
        services.map { service ->
            async {
                val first = ask(service)
                // Right after connecting, the first answer is sometimes lost.
                service.key to if (first.status == ERROR) { delay(1500); ask(service) } else first
            }
        }.awaitAll().toMap()
    }
}
