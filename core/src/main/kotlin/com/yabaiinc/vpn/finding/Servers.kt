package com.yabaiinc.vpn.finding

import com.yabaiinc.vpn.engine.Profile
import com.yabaiinc.vpn.engine.ProfileError
import java.util.Base64

/** The server list could not be downloaded or understood. */
class FeedError(message: String) : Exception(message)

data class Server(
    val hostname: String,
    val ip: String,
    val country: String,
    val code: String,
    val sessions: Int,
    val profile: Profile,
    val source: String,
) {
    /** Identifies a server in saved results. */
    val key: String get() = "$hostname|$ip"
}

/** Reads VPN Gate's public list. */
object Feed {
    const val SOURCE = "vpngate"

    fun parse(text: String): List<Server> {
        val (header, rows) = split(text)
        if (header.isEmpty()) throw FeedError("The server list was not in the expected format.")
        val names = header.drop(1).split(',')
        val servers = LinkedHashMap<String, Server>()
        for (row in rows.values) {
            val fields = columns(row)
            if (fields.size != names.size) continue
            val data = names.zip(fields).toMap()
            val profile = try {
                Profile.parse(String(Base64.getDecoder().decode(data["OpenVPN_ConfigData_Base64"].orEmpty())))
            } catch (_: IllegalArgumentException) {
                continue
            } catch (_: ProfileError) {
                continue // One unusable entry should not hide the others.
            }
            val server = Server(data["HostName"].orEmpty(), data["IP"].orEmpty(), data["CountryLong"].orEmpty().ifEmpty { "Unknown" },
                // It writes "-" when it has no measurement.
                data["CountryShort"].orEmpty(), data["NumVpnSessions"]?.toIntOrNull()?.coerceAtLeast(0) ?: 0, profile, SOURCE)
            servers[server.key] = server
        }
        if (servers.isEmpty()) throw FeedError("The server list did not contain any usable servers.")
        return servers.values.toList()
    }

    /** The header line, and each server's line by its key, without reading further. */
    fun split(text: String): Pair<String, Map<String, String>> {
        var header = ""
        val rows = LinkedHashMap<String, String>()
        for (line in text.lineSequence().map(String::trim)) {
            if (line.startsWith("#HostName")) header = line
            else if (header.isNotEmpty() && line.isNotEmpty() && line[0] !in "*#") {
                rows[line.split(',', limit = 3).take(2).joinToString("|")] = line
            }
        }
        return header to rows
    }

    private fun columns(row: String): List<String> {
        if ('"' !in row) return row.split(',')
        val found = ArrayList<String>()
        val field = StringBuilder()
        var quoted = false
        var at = 0
        while (at < row.length) {
            val char = row[at]
            when {
                quoted && char == '"' && row.getOrNull(at + 1) == '"' -> { field.append('"'); at++ }
                char == '"' && (quoted || field.isEmpty()) -> quoted = !quoted
                char == ',' && !quoted -> { found += field.toString(); field.clear() }
                else -> field.append(char)
            }
            at++
        }
        return found + field.toString()
    }
}
