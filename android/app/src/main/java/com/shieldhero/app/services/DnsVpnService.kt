package com.shieldhero.app.services

import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.ParcelFileDescriptor
import com.shieldhero.app.container
import com.shieldhero.app.services.dns.DnsPacket
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Local, on-device DNS filter. Only traffic to a virtual DNS address is routed into the tunnel;
 * blocked names get NXDOMAIN, everything else is forwarded to the configured upstream resolver
 * through a protected socket. No remote VPN server is involved.
 */
class DnsVpnService : VpnService() {
    private var tun: ParcelFileDescriptor? = null
    @Volatile private var reader: Thread? = null
    private val forwarders = Executors.newFixedThreadPool(4)
    private val watcher = Executors.newSingleThreadScheduledExecutor()
    @Volatile private var appliedSafeApps: Set<String> = emptySet()
    @Volatile private var watching = false

    private fun activeSafeApps(): Set<String> {
        val raw = applicationContext.container.engine.settings()?.safeApps ?: return emptySet()
        return com.shieldhero.app.domain.SafeApps.activePackages(raw, System.currentTimeMillis())
    }

    /** Safe apps bypass the tunnel; rebuild it when a cooldown ends or an app is removed. */
    private fun watchSafeApps() {
        if (watching) return
        watching = true
        watcher.scheduleWithFixedDelay({
            runCatching {
                if (tun != null && activeSafeApps() != appliedSafeApps) {
                    shutdown()
                    start()
                }
            }
        }, 60, 60, TimeUnit.SECONDS)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            shutdown()
            stopSelf()
            return START_NOT_STICKY
        }
        if (tun == null) start()
        return START_STICKY
    }

    private fun start() {
        val builder = Builder()
            .setSession("ShieldHero DNS filter")
            .addAddress(TUN_ADDRESS, 32)
            .addDnsServer(VIRTUAL_DNS)
            .addRoute(VIRTUAL_DNS, 32)
            .setBlocking(true)
            .setConfigureIntent(Notifications.openAppIntent(this, 77))
        runCatching { builder.addDisallowedApplication(packageName) }
        val safe = activeSafeApps()
        safe.forEach { pkg -> runCatching { builder.addDisallowedApplication(pkg) } }
        appliedSafeApps = safe
        tun = try {
            builder.establish()
        } catch (_: Exception) {
            null
        }
        val fd = tun ?: run { stopSelf(); return }
        _running.value = true
        reader = Thread({ loop(fd) }, "dns-filter").also { it.start() }
        watchSafeApps()
    }

    private fun loop(fd: ParcelFileDescriptor) {
        val input = FileInputStream(fd.fileDescriptor)
        val output = FileOutputStream(fd.fileDescriptor)
        val buffer = ByteArray(32_767)
        while (!Thread.currentThread().isInterrupted) {
            val n = try {
                input.read(buffer)
            } catch (_: Exception) {
                break
            }
            if (n <= 0) continue
            val udp = DnsPacket.parseIpv4Udp(buffer, n) ?: continue
            if (udp.dstPort != 53) continue
            val name = DnsPacket.questionName(udp.payload)
            val engine = applicationContext.container.engine
            val now = System.currentTimeMillis()
            val hit = if (name != null && engine.protectionActive(now)) engine.policy(now)?.checkHost(name) else null
            val safeIp = if (hit == null && name != null && engine.protectionActive(now)) com.shieldhero.app.domain.SafeSearch.dnsOverride(name) else null
            if (safeIp != null) {
                val response = DnsPacket.answerA(udp.payload, safeIp) ?: continue
                write(output, DnsPacket.buildIpv4Udp(udp.dstIp, udp.srcIp, 53, udp.srcPort, response))
            } else if (hit != null) {
                engine.record(hit, now)
                val response = DnsPacket.nxdomain(udp.payload) ?: continue
                write(output, DnsPacket.buildIpv4Udp(udp.dstIp, udp.srcIp, 53, udp.srcPort, response))
            } else {
                forwarders.execute { forward(output, udp) }
            }
        }
    }

    private fun forward(output: FileOutputStream, udp: DnsPacket.UdpPacket) {
        val upstream = applicationContext.container.engine.settings()?.upstreamDns ?: com.shieldhero.app.domain.FilteredDns.DEFAULT
        try {
            DatagramSocket().use { socket ->
                protect(socket)
                socket.soTimeout = 5_000
                socket.send(DatagramPacket(udp.payload, udp.payload.size, InetAddress.getByName(upstream), 53))
                val buf = ByteArray(4096)
                val reply = DatagramPacket(buf, buf.size)
                socket.receive(reply)
                write(output, DnsPacket.buildIpv4Udp(udp.dstIp, udp.srcIp, 53, udp.srcPort, buf.copyOf(reply.length)))
            }
        } catch (_: Exception) {
            // Timeout / no network: the client will retry.
        }
    }

    @Synchronized
    private fun write(output: FileOutputStream, packet: ByteArray) {
        runCatching { output.write(packet) }
    }

    private fun shutdown() {
        reader?.interrupt()
        reader = null
        runCatching { tun?.close() }
        tun = null
        _running.value = false
    }

    override fun onRevoke() {
        shutdown()
        PermissionWatchdog.checkAsync(applicationContext, delayMs = 1_000)
        super.onRevoke()
    }

    override fun onDestroy() {
        shutdown()
        forwarders.shutdownNow()
        watcher.shutdownNow()
        forwarders.awaitTermination(1, TimeUnit.SECONDS)
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.shieldhero.app.vpn.START"
        const val ACTION_STOP = "com.shieldhero.app.vpn.STOP"
        private const val TUN_ADDRESS = "10.111.222.1"
        const val VIRTUAL_DNS = "10.111.222.2"

        private val _running = MutableStateFlow(false)
        val running: StateFlow<Boolean> = _running

        fun start(context: Context) {
            if (prepare(context) != null) return // user consent still needed
            context.startService(Intent(context, DnsVpnService::class.java).setAction(ACTION_START))
        }

        fun stop(context: Context) {
            context.startService(Intent(context, DnsVpnService::class.java).setAction(ACTION_STOP))
        }
    }
}
