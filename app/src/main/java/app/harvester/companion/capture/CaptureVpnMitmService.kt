package app.harvester.companion.capture

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.harvester.companion.HomeActivity
import app.harvester.companion.theme.UhIconId
import app.harvester.companion.theme.UhSystemIconHelper
import com.wgtunnel.hevtunnel.HevTunnelConfig
import com.wgtunnel.hevtunnel.TProxyService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File

// --- Section: CaptureVpnMitmService ---

/**
 * Local loopback VPN MITM capture service scoped strictly to UH Browser's package UID.
 * Uses hevtunnel for native TUN->SOCKS5 bridging and [CaptureMitmProxyEngine] with protected upstream sockets.
 */
class CaptureVpnMitmService : VpnService() {

    companion object {
        const val ACTION_START = "app.harvester.companion.capture.VPN_MITM_START"
        const val ACTION_STOP = "app.harvester.companion.capture.VPN_MITM_STOP"
        private const val CHANNEL_ID = "uh_capture_vpn_mitm"
        private const val NOTIFICATION_ID = 49102

        fun start(context: Context) {
            val intent = Intent(context, CaptureVpnMitmService::class.java).apply {
                action = ACTION_START
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, CaptureVpnMitmService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching { context.startService(intent) }
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var tunInterface: ParcelFileDescriptor? = null
    private var proxyEngine: CaptureMitmProxyEngine? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopMitmTunnel()
            stopSelf()
            return START_NOT_STICKY
        }

        promoteToForeground("Starting Deep Capture VPN MITM…")
        CaptureStudioEngine.setMitmState(
            enabled = true,
            status = CaptureMitmStatus.STARTING,
            error = null,
        )

        serviceScope.launch {
            startMitmTunnel()
        }
        return START_STICKY
    }

    private fun startMitmTunnel() {
        runCatching {
            stopTunnelResources()
            val certMgr = CaptureCertManager.getInstance(this)
            val trusted = certMgr.isCaTrustedByDevice()
            val proxy = CaptureMitmProxyEngine(this, certMgr).also { proxyEngine = it }
            val proxyPort = proxy.start()

            val builder = Builder()
                .setSession("UH Capture MITM")
                .addAddress("10.89.0.1", 24)
                .addRoute("0.0.0.0", 0)
                .addDnsServer("1.1.1.1")
                .addDnsServer("8.8.8.8")
                .setMtu(8500)

            // Restrict capture VPN to UH Browser + tab processes only so other device apps are unaffected.
            runCatching { builder.addAllowedApplication(packageName) }

            val pfd = builder.establish() ?: error("VPN permission not granted")
            tunInterface?.let { runCatching { it.close() } }
            tunInterface = pfd

            val confDir = File(cacheDir, "uh_hevtunnel").apply { mkdirs() }
            val config = HevTunnelConfig(
                mtu = 8500,
                ipv4 = "10.89.0.1",
                ipv6 = "::",
                address = "127.0.0.1",
                port = proxyPort,
                username = "",
                password = "",
            )
            val confFile = TProxyService.createHevTunnelConfig(config, confDir)
            if (TProxyService.TProxyIsRunning()) {
                runCatching { TProxyService.TProxyStopService() }
            }
            val started = TProxyService.TProxyStartService(confFile.absolutePath, pfd.fd)
            if (!started) error("Native tunnel bridge failed to initialize")

            CaptureStudioEngine.init(this)
            if (!CaptureStudioEngine.isActive()) {
                CaptureStudioEngine.start(this)
            }
            CaptureStudioEngine.setMitmState(
                enabled = true,
                status = CaptureMitmStatus.ACTIVE,
                certTrusted = trusted,
                error = null,
            )
            promoteToForeground(
                if (trusted) "Deep Packet Capture active (TLS + JA3 + Headers)"
                else "Deep Capture active — install Local CA cert for HTTPS bodies",
            )
        }.onFailure { err ->
            stopMitmTunnel()
            CaptureStudioEngine.setMitmState(
                enabled = false,
                status = CaptureMitmStatus.ERROR,
                error = err.message ?: "VPN MITM failed to start",
            )
            stopSelf()
        }
    }

    private fun stopTunnelResources() {
        runCatching {
            if (TProxyService.TProxyIsRunning()) {
                TProxyService.TProxyStopService()
            }
        }
        runCatching { proxyEngine?.stop() }
        proxyEngine = null
        runCatching { tunInterface?.close() }
        tunInterface = null
    }

    private fun stopMitmTunnel() {
        stopTunnelResources()
        CaptureStudioEngine.setMitmState(
            enabled = false,
            status = CaptureMitmStatus.OFF,
            error = null,
        )
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
    }

    private fun promoteToForeground(summary: String) {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Capture Studio Deep VPN",
                NotificationManager.IMPORTANCE_LOW,
            )
            nm.createNotificationChannel(channel)
        }
        val openPending = PendingIntent.getActivity(
            this,
            0,
            Intent(this, HomeActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopPending = PendingIntent.getService(
            this,
            1,
            Intent(this, CaptureVpnMitmService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notif: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(UhSystemIconHelper.notificationSmallIconRes(UhIconId.UH_IC_SHIELD_LOCK_24))
            .setContentTitle("Capture Studio Local VPN MITM")
            .setContentText(summary)
            .setOngoing(true)
            .setContentIntent(openPending)
            .addAction(0, "Stop", stopPending)
            .build()

        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notif, fgsType)
    }

    override fun onRevoke() {
        stopMitmTunnel()
        stopSelf()
        super.onRevoke()
    }

    override fun onDestroy() {
        stopMitmTunnel()
        serviceScope.cancel()
        super.onDestroy()
    }
}
