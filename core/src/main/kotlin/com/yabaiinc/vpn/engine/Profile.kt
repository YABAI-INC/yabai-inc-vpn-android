package com.yabaiinc.vpn.engine

/** The profile is missing something we need, or contains something odd. */
class ProfileError(message: String) : Exception(message)

/**
 * What we need to know to log in to a server.
 *
 * Profiles come from strangers, so nothing of them is passed on: the few values we need are read
 * and checked, and everything else is ignored.
 */
data class Profile(
    val host: String,
    val port: Int,
    val tcp: Boolean,
    val cipher: String,
    val auth: String,
    val ca: String,
    val cert: String = "",
    val key: String = "",
    /** Only for servers that are not VPN Gate's: log in with a certificate or password, and agree on a cipher. */
    val negotiate: Boolean = false,
    val needsLogin: Boolean = false,
    val username: String = "",
    val password: String = "",
    /** What the server's certificate must be called. */
    val name: String = "",
) {
    fun withLogin(username: String, password: String): Profile {
        checkLogin(username, password)
        return copy(username = username, password = password)
    }

    companion object {
        val CIPHERS = mapOf(
            "AES-128-CBC" to 16, "AES-192-CBC" to 24, "AES-256-CBC" to 32,
            "AES-128-GCM" to 16, "AES-192-GCM" to 24, "AES-256-GCM" to 32,
        )
        private val DIGESTS = setOf("SHA1", "SHA256", "SHA384", "SHA512")
        private val HOSTNAME = Regex("[A-Za-z0-9](?:[A-Za-z0-9.-]{0,251}[A-Za-z0-9])?")
        private val IPV4 = Regex("""(?:(?:25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)(?:\.(?!$)|$)){4}""")
        private val PEM = Regex("-----BEGIN ([A-Z ]+)-----\n(?:[A-Za-z0-9+/=]+\n)+-----END \\1-----")
        private val PEM_IN_TEXT = Regex("-----BEGIN ([A-Z ]+)-----.*?-----END \\1-----", RegexOption.DOT_MATCHES_ALL)
        private val BLOCKS = Regex("^<([\\w-]+)>.*?^</\\1>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.MULTILINE))
        private val SPACE = Regex("\\s+")

        fun isIpv4(text: String) = IPV4.matches(text)

        /** [personal] profiles are not VPN Gate's, and may need a login. */
        fun parse(source: String, personal: Boolean = false): Profile {
            val text = source.replace("\r\n", "\n")
            val options = HashMap<String, List<String>>()
            for (line in BLOCKS.replace(text, "").lines()) {
                val words = line.trim().split(SPACE)
                if (words[0].isNotEmpty() && words[0][0] !in "#;") options.putIfAbsent(words[0], words.drop(1))
            }
            val remote = options["remote"].orEmpty()
            if (remote.size < 2) throw ProfileError("missing remote")
            val host = remote[0]
            // Something like 999.1.1.1 is neither an address nor a name.
            if (!isIpv4(host) && (!HOSTNAME.matches(host) || host.all { it.isDigit() || it == '.' })) {
                throw ProfileError("invalid host")
            }
            val port = remote[1].takeIf { it.matches(Regex("[0-9]{1,5}")) }?.toInt() ?: 0
            if (port !in 1..65535) throw ProfileError("invalid port")
            if (personal) tidy(options, remote)

            fun choice(name: String, default: String, allowed: Set<String>): String =
                (options[name]?.firstOrNull() ?: default).uppercase().also {
                    if (it !in allowed) throw ProfileError("unsupported $name")
                }

            val plain = Profile(
                host = host,
                port = port,
                tcp = choice("proto", "udp", setOf("TCP", "UDP")) == "TCP",
                cipher = choice("cipher", "AES-128-CBC", CIPHERS.keys),
                auth = choice("auth", "SHA1", DIGESTS),
                ca = pem(text, "ca"),
            )
            return if (personal) login(plain, text, options)
            else plain.copy(cert = pem(text, "cert"), key = pem(text, "key"))
        }

        /** Bring the many ways to write a profile down to the one [parse] knows. */
        private fun tidy(options: HashMap<String, List<String>>, remote: List<String>) {
            if (listOf("tls-crypt-v2", "tls-crypt", "tls-auth", "static-challenge", "pkcs12", "secret").any { it in options }) {
                throw ProfileError("unsupported way to log in")
            }
            if ((options["comp-lzo"]?.firstOrNull() ?: "no") != "no" || !options["compress"].isNullOrEmpty()) {
                throw ProfileError("unsupported compression")
            }
            val proto = remote.getOrNull(2) ?: options["proto"]?.firstOrNull() ?: "udp"
            options["proto"] = listOf(proto.lowercase().replace(Regex("[46]?(-client)?$"), ""))
            val listed = (options["data-ciphers"] ?: options["ncp-ciphers"])?.firstOrNull().orEmpty().split(":")
            options["cipher"] = listOf((listed + options["cipher"].orEmpty() + "AES-256-GCM").first { it.uppercase() in CIPHERS })
        }

        private fun login(plain: Profile, text: String, options: Map<String, List<String>>): Profile {
            var found = plain.copy(negotiate = true, needsLogin = "auth-user-pass" in options)
            if (Regex("^<(cert|key)>", RegexOption.MULTILINE).containsMatchIn(text)) {
                found = found.copy(cert = pem(text, "cert"), key = pem(text, "key"))
                if ("ENCRYPTED" in found.key) throw ProfileError("the key has a password")
            } else if ("cert" in options || "key" in options) {
                throw ProfileError("missing <cert>") // They are in files of their own.
            }
            if (!found.needsLogin && found.cert.isEmpty()) throw ProfileError("no way to log in")
            val wanted = options["verify-x509-name"] ?: return found
            val name = wanted.firstOrNull().orEmpty().trim('\'', '"')
            // Ignoring a form we do not understand would be unsafe.
            if (wanted.drop(1) != listOf("name") || !HOSTNAME.matches(name)) throw ProfileError("unsupported verify-x509-name")
            return found.copy(name = name)
        }

        private fun pem(text: String, tag: String): String {
            val block = Regex("^<$tag>\\s*$(.*?)^</$tag>\\s*$", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.MULTILINE))
                .find(text) ?: throw ProfileError("missing <$tag>")
            val items = PEM_IN_TEXT.findAll(block.groupValues[1]).map { match ->
                match.value.lines().map(String::trim).filter(String::isNotEmpty).joinToString("\n").also {
                    if (!PEM.matches(it)) throw ProfileError("malformed <$tag>")
                }
            }.toList()
            if (items.isEmpty()) throw ProfileError("empty <$tag>")
            return items.joinToString("\n")
        }

        private fun checkLogin(vararg texts: String) {
            if (texts.any { it.length !in 1..256 || it.any(Char::isISOControl) }) {
                throw ProfileError("invalid user name or password")
            }
        }
    }
}
