package com.yabaiinc.vpn

import com.yabaiinc.vpn.finding.Feed
import com.yabaiinc.vpn.finding.Server
import java.util.Base64

/** The same made-up lists and profiles as in the desktop app's tests. */
object Samples {
    fun pem(kind: String) = "-----BEGIN $kind-----\r\nQUJDREVG\r\nR0hJSg==\r\n-----END $kind-----\r\n"
    val CA = "<ca>\n${pem("CERTIFICATE")}\n</ca>\n"
    private const val HEADER = "#HostName,IP,Score,Ping,Speed,CountryLong,CountryShort,NumVpnSessions,Uptime," +
        "TotalUsers,TotalTraffic,LogType,Operator,Message,OpenVPN_ConfigData_Base64"

    fun profile(remote: String = "198.51.100.1 443", proto: String = "tcp", extra: String = "", ca: String = pem("CERTIFICATE")) =
        "# comment\r\ndev tun\r\nproto $proto\r\nremote $remote\r\ncipher AES-128-CBC\r\nauth SHA1\r\n;http-proxy x\r\n$extra\r\n" +
            "<ca>\r\n$ca\r\n</ca>\r\n<cert>\r\n${pem("CERTIFICATE")}\r\n</cert>\r\n<key>\r\n${pem("RSA PRIVATE KEY")}\r\n</key>\r\n"

    fun row(name: String = "vpn1", ip: String = "198.51.100.1", country: String = "Japan", code: String = "JP",
            sessions: String = "5", message: String = "", config: String = profile("$ip 443")) =
        "$name,$ip,100,10,50000000,$country,$code,$sessions,7200000,9,9,2weeks,$name owner,$message," +
            Base64.getEncoder().encodeToString(config.toByteArray())

    fun feed(vararg rows: String) = (listOf("*vpn_servers", HEADER) + rows + listOf("*", "")).joinToString("\r\n")

    fun servers(vararg names: String, code: String = "JP"): List<Server> =
        Feed.parse(feed(*names.mapIndexed { at, name -> row(name, "198.51.100.${at + 1}", if (code == "JP") "Japan" else code, code) }.toTypedArray()))
}
