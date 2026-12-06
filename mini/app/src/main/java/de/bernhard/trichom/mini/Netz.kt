package de.bernhard.trichom.mini

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.net.Inet4Address
import java.net.NetworkInterface

object MiniNetz {
    /** eigene WLAN-Adresse mit Port, z. B. "192.168.178.42:8765" */
    fun adresse(ctx: Context): String {
        val ip = runCatching {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback }
                .sortedByDescending { it.name.startsWith("wlan") }
                .flatMap { it.inetAddresses.toList() }
                .firstOrNull { it is Inet4Address && !it.isLoopbackAddress }?.hostAddress
        }.getOrNull()
        return if (ip == null) "kein WLAN" else "$ip:${MiniEinstellungen.PORT}"
    }
}

/** Nach dem Neustart (oder App-Update) die Überwachung wieder starten, wenn sie vorher lief */
class StartEmpfaenger : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (MiniEinstellungen.aktiv(ctx)) runCatching { UeberwachungsDienst.starte(ctx) }
    }
}
