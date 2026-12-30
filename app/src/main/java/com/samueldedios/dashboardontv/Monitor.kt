// SPDX-License-Identifier: GPL-3.0-only
package com.samueldedios.dashboardontv

import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ExecutorService
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

enum class State { WAITING, OK, DOWN, ERROR }

/** Una medida: [label] es una clave que la pantalla traduce. */
data class Metric(val label: String, val value: String)

data class Reading(val state: State, val metrics: List<Metric> = emptyList(), val error: String? = null, val cert: String = "") {
    companion object { val NONE = Reading(State.WAITING) }
}

/** Consulta cada equipo a su ritmo, solo mientras el panel está en pantalla. */
class Monitor(private val store: Store, private val probe: (DeviceConfig) -> Reading) {
    private val readings = ConcurrentHashMap<String, Pair<DeviceConfig, Reading>>()
    private val due = ConcurrentHashMap<String, Long>()
    private val busy = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    private var clock: ScheduledExecutorService? = null
    private var pool: ExecutorService? = null
    @Volatile var changed: () -> Unit = {}

    fun reading(id: String): Reading {
        val (measured, reading) = readings[id] ?: return Reading.NONE
        val now = store.config.devices.find { it.id == id } ?: return Reading.NONE
        // Una lectura de otra dirección ya no vale.
        return if (now.address == measured.address && now.type == measured.type) reading else Reading.NONE
    }

    @Synchronized fun start() {
        if (clock != null) return
        due.clear()
        pool = Executors.newFixedThreadPool(4)
        clock = Executors.newSingleThreadScheduledExecutor().apply { scheduleWithFixedDelay(::tick, 0, 500, TimeUnit.MILLISECONDS) }
    }

    @Synchronized fun stop() {
        clock?.shutdownNow(); clock = null
        pool?.shutdownNow(); pool = null
        busy.clear()
    }

    fun refresh(id: String) { due.remove(id) }

    private fun tick() {
        val pool = pool ?: return
        val now = System.nanoTime() / 1_000_000
        for (d in store.config.devices) {
            if (now < (due[d.id] ?: Long.MIN_VALUE) || !busy.add(d.id)) continue
            due[d.id] = now + d.every * 1000L
            runCatching {
                pool.execute {
                    try {
                        val result = try { probe(d) } catch (e: Exception) { Reading(State.ERROR, error = "unknown") }
                        if (Thread.currentThread().isInterrupted) return@execute
                        readings[d.id] = d to result
                        if (d.cert.isEmpty() && result.cert.isNotEmpty()) store.update { c ->
                            c.copy(devices = c.devices.map { if (it == d) it.copy(cert = result.cert) else it })
                        }
                        changed()
                    } finally { busy.remove(d.id) }
                }
            }.onFailure { busy.remove(d.id) }
        }
    }
}

/** Equipos y lecturas inventados para ver el panel completo sin configurar nada. */
object Demo {
    val devices = listOf(
        device("adguard", "AdGuard Home", "adguard", "network"), device("internet", "Internet", "ping", "network"),
        device("router1", "MikroTik Router", "mikrotik", "network"), device("router2", "MikroTik 02", "mikrotik", "network"),
        device("nas", "NAS", "port", "devices"), device("nvr", "NVR", "port", "devices"),
        device("camera", "Cámara", "port", "devices"), device("ftp", "FileZilla Server", "port", "devices"),
        device("torrent", "qBittorrent", "qbittorrent", "devices"), device("docker", "Docker", "port", "devices"),
    )

    private fun device(id: String, name: String, type: String, group: String) = DeviceConfig("demo-$id", name, type, "", group = group)

    fun reading(id: String, seconds: Long): Reading {
        val wave = (seconds / 3 % 5).toInt()
        return when (id) {
            "demo-adguard" -> Reading(State.OK, listOf(Metric("queries", Probe.count(1_757_962 + seconds % 100_000)), Metric("blocked", Probe.count(81_910 + seconds % 100_000 / 20)), Metric("latency", "${26 + wave} ms")))
            "demo-internet" -> Reading(State.OK, listOf(Metric("latency", "${11 + wave} ms")))
            "demo-router1" -> Reading(State.OK, listOf(Metric("uptime", "1d 8h"), Metric("cpu", "${6 + wave} %"), Metric("memory", "11 %"), Metric("leases", "11")))
            "demo-router2" -> Reading(State.OK, listOf(Metric("uptime", "1d 8h"), Metric("cpu", "${1 + wave / 2} %"), Metric("memory", "72 %"), Metric("leases", "4")))
            "demo-nvr", "demo-camera" -> Reading(State.DOWN)
            "demo-torrent" -> Reading(State.OK, listOf(Metric("torrents", "6"), Metric("download", "${3 + wave} MB/s"), Metric("upload", "120 kB/s")))
            else -> Reading(State.OK, listOf(Metric("latency", "${2 + wave} ms")))
        }
    }
}
