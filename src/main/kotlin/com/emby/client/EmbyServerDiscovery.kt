package com.emby.client

import com.emby.client.model.*
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.*
import java.util.concurrent.*

/**
 * Discovers Emby media servers on the local network.
 *
 * Uses a multi-strategy approach to find Emby servers:
 *
 * 1. **UDP broadcast** (fast) — Sends "who is EmbyServer?" to UDP port 7359.
 *    This is the Emby-native discovery protocol and the fastest method when it works.
 *    Some networks/firewalls block broadcast traffic.
 *
 * 2. **Network scan** (reliable) — Detects local network interfaces, performs
 *    concurrent TCP port scans for port 8096, then probes each open host with
 *    the Emby public API (`/System/Info/Public`) to verify it's actually an Emby
 *    server and retrieve metadata. This is the most reliable method.
 *
 * 3. **SSDP multicast** (supplementary) — Sends UPnP M-SEARCH queries.
 *    Some Emby servers advertise via SSDP/DLNA. This supplements the other methods.
 *
 * Discovery runs all strategies concurrently and merges results, so you get the
 * fastest possible response with the most complete coverage.
 *
 * ## Usage
 *
 * ```kotlin
 * // Discover all Emby servers on the network
 * val servers = EmbyServerDiscovery.discover()
 * servers.forEach { println("Found: $it") }
 *
 * // Discover and automatically create an EmbyController
 * val controller = EmbyServerDiscovery.discoverAndConnect()
 *     ?: error("No Emby servers found on the network")
 * val user = controller.suggestLoginUsername() ?: error("No public users")
 * controller.authenticate(user, "")
 * ```
 *
 * @see DiscoveredServer
 * @see EmbyController
 */
object EmbyServerDiscovery {

    /** Default Emby HTTP API port. */
    private const val DEFAULT_EMBY_PORT = 8096

    /** Emby UDP discovery port. */
    private const val UDP_DISCOVERY_PORT = 7359

    /** SSDP multicast address. */
    private const val SSDP_ADDRESS = "239.255.255.250"

    /** SSDP multicast port. */
    private const val SSDP_PORT = 1900

    /** Emby-related strings in SSDP responses. */
    private val EMBY_SSDP_IDENTIFIERS = listOf("emby", "Emby", "MediaBrowser")

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    // ── Public API ──────────────────────────────────────────

    /**
     * Discover Emby servers on the local network using all available strategies.
     *
     * Automatically detects local network interfaces and uses UDP broadcast,
     * TCP port scanning + API probing, and SSDP multicast concurrently to
     * find all reachable Emby servers.
     *
     * @param timeoutMs Timeout for each individual probe in milliseconds (default 3000ms).
     * @param scanConcurrency Maximum number of concurrent port scan threads (default 100).
     * @param useUdp Whether to try Emby UDP broadcast discovery (default true).
     * @param useSsdp Whether to try SSDP/UPnP discovery (default true).
     * @param useNetworkScan Whether to perform TCP port scanning (default true).
     * @param embyPort The Emby HTTP API port to scan for (default 8096).
     * @param onProgress Optional callback for progress updates (e.g., "Scanning 192.168.68.0/24...").
     * @return A list of [DiscoveredServer] instances found on the network, sorted by IP.
     */
    fun discover(
        timeoutMs: Long = 3000,
        scanConcurrency: Int = 100,
        useUdp: Boolean = true,
        useSsdp: Boolean = true,
        useNetworkScan: Boolean = true,
        embyPort: Int = DEFAULT_EMBY_PORT,
        onProgress: ((String) -> Unit)? = null
    ): List<DiscoveredServer> {
        val found = ConcurrentHashMap<String, DiscoveredServer>() // keyed by host IP
        val subnets = detectLocalSubnets()
        val executor = Executors.newCachedThreadPool()
        val futures = mutableListOf<Future<*>>()

        // Strategy 1: UDP broadcast (fast, Emby-native)
        if (useUdp) {
            futures.add(executor.submit {
                try {
                    onProgress?.invoke("Sending Emby UDP broadcast on port $UDP_DISCOVERY_PORT...")
                    val udpResults = udpBroadcastDiscover(timeoutMs, subnets.map { it.broadcastAddress })
                    for (result in udpResults) {
                        val host = result.first
                        val serverUrl = result.second
                        // Probe to get full metadata
                        val server = probeEmbyApi(host, embyPort, timeoutMs)
                        if (server != null) {
                            found.merge(host, server.copy(
                                discoveredVia = server.discoveredVia + DiscoveryMethod.UDP_BROADCAST
                            )) { existing, new ->
                                existing.copy(discoveredVia = existing.discoveredVia + new.discoveredVia)
                            }
                        } else {
                            // UDP gave us a URL but API probe failed — still record it
                            val port = try {
                                URI(serverUrl).port.takeIf { it > 0 } ?: embyPort
                            } catch (_: Exception) { embyPort }
                            found.putIfAbsent(host, DiscoveredServer(
                                host = host,
                                port = port,
                                discoveredVia = setOf(DiscoveryMethod.UDP_BROADCAST)
                            ))
                        }
                    }
                } catch (e: Exception) {
                    onProgress?.invoke("UDP broadcast failed: ${e.message}")
                }
            })
        }

        // Strategy 2: SSDP multicast (supplementary)
        if (useSsdp && subnets.isNotEmpty()) {
            futures.add(executor.submit {
                try {
                    onProgress?.invoke("Sending SSDP M-SEARCH queries...")
                    val ssdpCandidates = ssdpDiscover(timeoutMs, subnets.map { it.address })
                    for (candidate in ssdpCandidates) {
                        if (!found.containsKey(candidate)) {
                            val server = probeEmbyApi(candidate, embyPort, timeoutMs)
                            if (server != null) {
                                found.merge(candidate, server.copy(
                                    discoveredVia = server.discoveredVia + DiscoveryMethod.SSDP
                                )) { existing, new ->
                                    existing.copy(discoveredVia = existing.discoveredVia + new.discoveredVia)
                                }
                            }
                        } else {
                            // Already found via another method, just add SSDP tag
                            found.computeIfPresent(candidate) { _, existing ->
                                existing.copy(discoveredVia = existing.discoveredVia + DiscoveryMethod.SSDP)
                            }
                        }
                    }
                } catch (e: Exception) {
                    onProgress?.invoke("SSDP discovery failed: ${e.message}")
                }
            })
        }

        // Strategy 3: Network scan (most reliable)
        if (useNetworkScan) {
            for (subnet in subnets) {
                futures.add(executor.submit {
                    try {
                        onProgress?.invoke("Scanning ${subnet.prefix}.0/${subnet.prefixLength} for port $embyPort...")
                        val servers = scanSubnet(
                            subnet = subnet.prefix,
                            prefixLength = subnet.prefixLength,
                            port = embyPort,
                            probeTimeoutMs = timeoutMs,
                            maxConcurrent = scanConcurrency
                        )
                        for (server in servers) {
                            found.merge(server.host, server) { existing, new ->
                                existing.copy(discoveredVia = existing.discoveredVia + new.discoveredVia)
                            }
                        }
                    } catch (e: Exception) {
                        onProgress?.invoke("Network scan of ${subnet.prefix} failed: ${e.message}")
                    }
                })
            }
        }

        // Wait for all strategies to complete
        val deadline = System.currentTimeMillis() + timeoutMs + 5000
        for (future in futures) {
            try {
                val remaining = (deadline - System.currentTimeMillis()).coerceAtLeast(100)
                future.get(remaining, TimeUnit.MILLISECONDS)
            } catch (_: TimeoutException) {
                future.cancel(true)
            } catch (_: Exception) {
                // continue
            }
        }

        executor.shutdown()
        onProgress?.invoke("Discovery complete. Found ${found.size} server(s).")

        return found.values.toList().sortedBy { it.host }
    }

    /**
     * Discover Emby servers and return the first one found, or null.
     *
     * @param timeoutMs Timeout for each probe in milliseconds (default 3000ms).
     * @param onProgress Optional callback for progress updates.
     * @return The first [DiscoveredServer] found, or null.
     */
    fun discoverOne(
        timeoutMs: Long = 3000,
        onProgress: ((String) -> Unit)? = null
    ): DiscoveredServer? {
        return discover(timeoutMs, onProgress = onProgress).firstOrNull()
    }

    /**
     * Discover Emby servers and automatically create an [EmbyController]
     * connected to the first one found.
     *
     * The returned controller is connected but **not yet authenticated** —
     * call [EmbyController.authenticate] after receiving it.
     *
     * @param timeoutMs Timeout for each probe in milliseconds (default 3000ms).
     * @param clientName The client name for the Emby auth header.
     * @param deviceName The device name for the Emby auth header.
     * @param deviceId A unique device ID for the Emby auth header.
     * @param clientVersion The client version string.
     * @param onProgress Optional callback for progress updates.
     * @return An [EmbyController] connected to the discovered server, or null if none found.
     */
    fun discoverAndConnect(
        timeoutMs: Long = 3000,
        clientName: String = "EmbyKotlinClient",
        deviceName: String = "KotlinController",
        deviceId: String = "emby-kotlin-${System.currentTimeMillis()}",
        clientVersion: String = "1.0.0",
        onProgress: ((String) -> Unit)? = null
    ): EmbyController? {
        val server = discoverOne(timeoutMs, onProgress) ?: return null
        return EmbyController.create(
            serverUrl = server.url,
            clientName = clientName,
            deviceName = deviceName,
            deviceId = deviceId,
            clientVersion = clientVersion
        )
    }

    /**
     * Discover all Emby servers and return [EmbyController] instances for each.
     *
     * @param timeoutMs Timeout for each probe in milliseconds.
     * @param onProgress Optional callback for progress updates.
     * @return A list of pairs: (DiscoveredServer, EmbyController).
     */
    fun discoverAll(
        timeoutMs: Long = 3000,
        onProgress: ((String) -> Unit)? = null
    ): List<Pair<DiscoveredServer, EmbyController>> {
        return discover(timeoutMs, onProgress = onProgress).map { server ->
            server to EmbyController.create(serverUrl = server.url)
        }
    }

    // ── Subnet Scanning ─────────────────────────────────────

    /**
     * Scan a specific subnet for Emby servers.
     *
     * Performs a concurrent TCP port scan to find hosts with the Emby port open,
     * then probes each with the Emby public API to verify it's an Emby server
     * and retrieve metadata (server name, version, ID, local addresses).
     *
     * @param subnet The subnet prefix (e.g., "192.168.68").
     * @param prefixLength The CIDR prefix length (default 24 for /24 subnet).
     * @param port The Emby HTTP API port to scan (default 8096).
     * @param probeTimeoutMs Timeout for each probe in milliseconds (default 3000ms).
     * @param maxConcurrent Maximum number of concurrent scan threads (default 100).
     * @return A list of [DiscoveredServer] instances found.
     */
    fun scanSubnet(
        subnet: String,
        prefixLength: Int = 24,
        port: Int = DEFAULT_EMBY_PORT,
        probeTimeoutMs: Long = 3000,
        maxConcurrent: Int = 100
    ): List<DiscoveredServer> {
        val hostRange = calculateHostRange(prefixLength)

        // Phase 1: Fast TCP port scan
        val openHosts = portScan(subnet, hostRange, port, (probeTimeoutMs / 2).coerceAtLeast(250), maxConcurrent)
        if (openHosts.isEmpty()) return emptyList()

        // Phase 2: Probe each open host with Emby API
        val executor = Executors.newFixedThreadPool(openHosts.size.coerceAtMost(maxConcurrent))
        val futures = openHosts.map { host ->
            executor.submit(Callable { probeEmbyApi(host, port, probeTimeoutMs) })
        }

        val servers = futures.mapNotNull { future ->
            try {
                future.get(probeTimeoutMs + 1000, TimeUnit.MILLISECONDS)
            } catch (_: Exception) {
                null
            }
        }

        executor.shutdown()
        return servers
    }

    /**
     * Scan a subnet with explicit host range.
     *
     * Convenience overload for scanning a custom range within a /24 subnet.
     *
     * @param subnet The subnet prefix (e.g., "192.168.68").
     * @param startHost Starting host number (default 1).
     * @param endHost Ending host number (default 254).
     * @param port The Emby API port (default 8096).
     * @param probeTimeoutMs Timeout per probe in milliseconds.
     * @param maxConcurrent Maximum concurrent scan threads.
     * @return A list of [DiscoveredServer] instances found.
     */
    fun scanSubnetRange(
        subnet: String,
        startHost: Int = 1,
        endHost: Int = 254,
        port: Int = DEFAULT_EMBY_PORT,
        probeTimeoutMs: Long = 3000,
        maxConcurrent: Int = 100
    ): List<DiscoveredServer> {
        val range = startHost..endHost
        val openHosts = portScan(subnet, range, port, (probeTimeoutMs / 2).coerceAtLeast(250), maxConcurrent)
        if (openHosts.isEmpty()) return emptyList()

        val executor = Executors.newFixedThreadPool(openHosts.size.coerceAtMost(maxConcurrent))
        val futures = openHosts.map { host ->
            executor.submit(Callable { probeEmbyApi(host, port, probeTimeoutMs) })
        }

        val servers = futures.mapNotNull { future ->
            try {
                future.get(probeTimeoutMs + 1000, TimeUnit.MILLISECONDS)
            } catch (_: Exception) {
                null
            }
        }

        executor.shutdown()
        return servers
    }

    // ── Network Interface Detection ─────────────────────────

    /**
     * Detect local network interfaces and their subnets.
     *
     * Filters out loopback, link-local, point-to-point (VPN), and non-IPv4 addresses.
     * Returns subnet information for each active network interface suitable for
     * local device discovery.
     */
    internal fun detectLocalSubnets(): List<SubnetInfo> {
        val subnets = mutableListOf<SubnetInfo>()

        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return subnets

            for (iface in interfaces.asSequence()) {
                if (iface.isLoopback || !iface.isUp) continue
                if (iface.isPointToPoint) continue // skip VPNs/tunnels

                for (addr in iface.interfaceAddresses) {
                    val address = addr.address ?: continue
                    if (address !is Inet4Address) continue
                    if (address.isLoopbackAddress || address.isLinkLocalAddress) continue

                    val ip = address.hostAddress ?: continue
                    val prefixLength = addr.networkPrefixLength.toInt()

                    // Calculate subnet prefix (first 3 octets for /24)
                    val ipBytes = address.address
                    val mask = if (prefixLength >= 32) -1 else (-1 shl (32 - prefixLength))
                    val ipInt = ((ipBytes[0].toInt() and 0xFF) shl 24) or
                            ((ipBytes[1].toInt() and 0xFF) shl 16) or
                            ((ipBytes[2].toInt() and 0xFF) shl 8) or
                            (ipBytes[3].toInt() and 0xFF)
                    val networkInt = ipInt and mask
                    val prefix = "${(networkInt shr 24) and 0xFF}.${(networkInt shr 16) and 0xFF}.${(networkInt shr 8) and 0xFF}"

                    // Calculate broadcast address
                    val broadcastInt = networkInt or mask.inv()
                    val broadcastAddr = "${(broadcastInt shr 24) and 0xFF}.${(broadcastInt shr 16) and 0xFF}.${(broadcastInt shr 8) and 0xFF}.${broadcastInt and 0xFF}"

                    subnets.add(SubnetInfo(
                        address = ip,
                        prefix = prefix,
                        prefixLength = prefixLength,
                        interfaceName = iface.displayName,
                        broadcastAddress = broadcastAddr
                    ))
                }
            }
        } catch (_: Exception) {
            // Can't detect interfaces — return empty
        }

        return subnets
    }

    // ── UDP Broadcast Discovery ─────────────────────────────

    /**
     * Discover Emby servers via the Emby-native UDP broadcast protocol.
     *
     * Sends "who is EmbyServer?" to port 7359 and parses the JSON response
     * for the server's Address field.
     *
     * @param timeoutMs How long to listen for responses.
     * @param broadcastAddresses Broadcast addresses to send to (plus 255.255.255.255).
     * @return List of (host, serverUrl) pairs.
     */
    private fun udpBroadcastDiscover(
        timeoutMs: Long,
        broadcastAddresses: List<String>
    ): List<Pair<String, String>> {
        val results = mutableListOf<Pair<String, String>>()
        val seen = mutableSetOf<String>()
        val msg = "who is EmbyServer?".toByteArray()

        // Include the global broadcast address
        val targets = (broadcastAddresses + "255.255.255.255").distinct()

        for (target in targets) {
            try {
                val socket = DatagramSocket().apply {
                    soTimeout = timeoutMs.toInt()
                    broadcast = true
                    reuseAddress = true
                }

                try {
                    val packet = DatagramPacket(
                        msg, msg.size,
                        InetAddress.getByName(target), UDP_DISCOVERY_PORT
                    )
                    // Send twice for reliability
                    socket.send(packet)
                    Thread.sleep(50)
                    socket.send(packet)

                    // Collect responses
                    val buf = ByteArray(4096)
                    val deadline = System.currentTimeMillis() + timeoutMs

                    while (System.currentTimeMillis() < deadline) {
                        try {
                            val response = DatagramPacket(buf, buf.size)
                            socket.soTimeout = (deadline - System.currentTimeMillis()).toInt().coerceAtLeast(100)
                            socket.receive(response)

                            val body = String(response.data, 0, response.length)
                            val host = response.address.hostAddress ?: continue

                            if (host in seen) continue
                            seen.add(host)

                            // Parse the Address field from Emby's JSON response
                            val addressRegex = """"Address"\s*:\s*"([^"]+)"""".toRegex()
                            val serverUrl = addressRegex.find(body)?.groupValues?.get(1)
                            if (serverUrl != null) {
                                results.add(host to serverUrl)
                            }
                        } catch (_: SocketTimeoutException) {
                            break
                        }
                    }
                } finally {
                    socket.close()
                }
            } catch (_: Exception) {
                // Try next broadcast address
            }
        }

        return results
    }

    // ── SSDP Discovery (Supplementary) ──────────────────────

    /**
     * Send SSDP M-SEARCH multicast queries and collect candidate Emby server IPs.
     *
     * @param timeoutMs How long to listen for responses.
     * @param localAddresses Local IPs to bind to for sending.
     * @return Set of candidate IP addresses that might be Emby servers.
     */
    private fun ssdpDiscover(timeoutMs: Long, localAddresses: List<String>): Set<String> {
        val candidates = mutableSetOf<String>()
        val searchTargets = listOf(
            "ssdp:all",
            "upnp:rootdevice",
            "urn:schemas-upnp-org:device:MediaServer:1",
            "urn:schemas-upnp-org:device:MediaRenderer:1"
        )

        for (localAddr in localAddresses) {
            for (st in searchTargets) {
                try {
                    val responses = sendSsdpSearch(st, timeoutMs, localAddr)
                    for ((host, responseText) in responses) {
                        if (isEmbySsdpResponse(responseText)) {
                            candidates.add(host)
                        }
                    }
                } catch (_: Exception) {
                    // Continue with next target/interface
                }
            }
        }

        return candidates
    }

    /**
     * Send a single SSDP M-SEARCH from a specific local interface.
     */
    private fun sendSsdpSearch(
        searchTarget: String,
        timeoutMs: Long,
        localAddress: String
    ): List<Pair<String, String>> {
        val responses = mutableListOf<Pair<String, String>>()

        val message = buildString {
            append("M-SEARCH * HTTP/1.1\r\n")
            append("HOST: $SSDP_ADDRESS:$SSDP_PORT\r\n")
            append("MAN: \"ssdp:discover\"\r\n")
            append("MX: ${(timeoutMs / 1000).coerceAtLeast(1)}\r\n")
            append("ST: $searchTarget\r\n")
            append("USER-AGENT: EmbyKotlinClient/1.0\r\n")
            append("\r\n")
        }

        val localAddr = InetAddress.getByName(localAddress)
        val socket = DatagramSocket(0, localAddr).apply {
            soTimeout = timeoutMs.toInt()
            reuseAddress = true
        }

        try {
            val group = InetAddress.getByName(SSDP_ADDRESS)
            val sendData = message.toByteArray(Charsets.UTF_8)
            val sendPacket = DatagramPacket(sendData, sendData.size, group, SSDP_PORT)

            socket.send(sendPacket)
            Thread.sleep(100)
            socket.send(sendPacket) // send twice for UDP reliability

            val buffer = ByteArray(4096)
            val deadline = System.currentTimeMillis() + timeoutMs

            while (System.currentTimeMillis() < deadline) {
                try {
                    val receivePacket = DatagramPacket(buffer, buffer.size)
                    socket.soTimeout = (deadline - System.currentTimeMillis()).toInt().coerceAtLeast(100)
                    socket.receive(receivePacket)

                    val responseText = String(receivePacket.data, 0, receivePacket.length, Charsets.UTF_8)
                    val senderHost = receivePacket.address.hostAddress ?: continue
                    responses.add(senderHost to responseText)
                } catch (_: SocketTimeoutException) {
                    break
                }
            }
        } finally {
            socket.close()
        }

        return responses
    }

    /**
     * Check if an SSDP response might be from an Emby server.
     */
    private fun isEmbySsdpResponse(responseText: String): Boolean {
        val lower = responseText.lowercase()
        return EMBY_SSDP_IDENTIFIERS.any { lower.contains(it.lowercase()) }
    }

    // ── Port Scanning ───────────────────────────────────────

    /**
     * Concurrent TCP port scan on a subnet range.
     *
     * @return List of IP addresses with the specified port open.
     */
    private fun portScan(
        subnet: String,
        hostRange: IntRange,
        port: Int,
        timeoutMs: Long,
        maxConcurrent: Int
    ): List<String> {
        val executor = Executors.newFixedThreadPool(maxConcurrent)
        val futures = mutableListOf<Future<String?>>()

        for (i in hostRange) {
            val host = "$subnet.$i"
            futures.add(executor.submit(Callable {
                if (isPortOpen(host, port, timeoutMs)) host else null
            }))
        }

        val openHosts = futures.mapNotNull { future ->
            try {
                future.get(timeoutMs + 1000, TimeUnit.MILLISECONDS)
            } catch (_: Exception) {
                null
            }
        }

        executor.shutdown()
        return openHosts
    }

    /**
     * Check if a TCP port is open on a host.
     */
    private fun isPortOpen(host: String, port: Int, timeoutMs: Long): Boolean {
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host, port), timeoutMs.toInt())
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    // ── Emby API Probing ────────────────────────────────────

    /**
     * Probe a host's Emby REST API to check if it's an Emby server and retrieve metadata.
     *
     * Calls `GET /System/Info/Public` which requires no authentication and returns
     * server name, version, ID, and local/remote addresses.
     *
     * @return A [DiscoveredServer] with full metadata if the host is an Emby server, null otherwise.
     */
    private fun probeEmbyApi(host: String, port: Int, timeoutMs: Long): DiscoveredServer? {
        val client = OkHttpClient.Builder()
            .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .build()

        return try {
            val request = Request.Builder()
                .url("http://$host:$port/System/Info/Public")
                .get()
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val body = response.body?.string() ?: return null

                val info = json.decodeFromString<PublicServerInfo>(body)
                DiscoveredServer(
                    host = host,
                    port = port,
                    serverName = info.serverName,
                    version = info.version,
                    serverId = info.id,
                    localAddresses = info.localAddresses,
                    discoveredVia = setOf(DiscoveryMethod.NETWORK_SCAN)
                )
            }
        } catch (_: Exception) {
            null
        } finally {
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    // ── Utility ─────────────────────────────────────────────

    /**
     * Calculate the host range for a given CIDR prefix length.
     */
    private fun calculateHostRange(prefixLength: Int): IntRange {
        val hostBits = 32 - prefixLength
        val maxHost = ((1 shl hostBits) - 2).coerceAtMost(254)
        return 1..maxHost
    }

    // ── Internal Data ───────────────────────────────────────

    /**
     * Information about a local network subnet.
     */
    internal data class SubnetInfo(
        /** The local IP address on this interface. */
        val address: String,
        /** The subnet prefix (first 3 octets, e.g., "192.168.68"). */
        val prefix: String,
        /** The CIDR prefix length (e.g., 24 for /24). */
        val prefixLength: Int,
        /** The network interface name. */
        val interfaceName: String,
        /** The broadcast address for this subnet. */
        val broadcastAddress: String
    )
}
