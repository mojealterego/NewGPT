package com.mojealterego.newgpt.domain.cognitive

import java.net.InetAddress

/** Domain boundary for resolving host names before outbound URL policy checks. */
fun interface PublicAddressResolver {
    fun resolve(host: String): List<InetAddress>
}
