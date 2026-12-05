package com.mojealterego.newgpt.data.remote

import com.mojealterego.newgpt.domain.cognitive.PublicAddressResolver
import java.net.InetAddress
import javax.inject.Inject
import javax.inject.Singleton

/** Android/JVM DNS adapter; the domain policy receives a replaceable resolver. */
@Singleton
class SystemPublicAddressResolver @Inject constructor() : PublicAddressResolver {
    override fun resolve(host: String): List<InetAddress> =
        InetAddress.getAllByName(host).toList()
}
