// SPDX-License-Identifier: GPL-3.0-only
package com.samueldedios.dashboardontv

import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ExecutorService
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/** STOPPED es algo apagado a propósito, como una máquina virtual; STALE, el último dato antes de perder el servidor. */
enum class State { WAITING, OK, DOWN, ERROR, STOPPED, STALE }

/** Una medida: [label] es una clave que la pantalla traduce. */
data class Metric(val label: String, val value: String)

data class Reading(
    val state: State, val metrics: List<Metric> = emptyList(), val error: String? = null, val cert: String = "",
    /** Desde cuándo está así, en segundos; 0 si no se sabe. */
    val since: Long = 0,
    /** La última hora de cada medida, un valor por minuto. */
    val trend: Map<String, List<Float>> = emptyMap(),
) {
    companion object { val NONE = Reading(State.WAITING) }
}

/** Consulta cada equipo a su ritmo, solo mientras el panel está en pantalla. */
class Monitor(private val store: Store, private val client: Source, private val probe: (DeviceConfig) -> Reading) {
    private val readings = ConcurrentHashMap<String, Pair<DeviceConfig, Reading>>()
    private val seen = ConcurrentHashMap<String, Long>()
    private val due: MutableMap<String, Long> = ConcurrentHashMap() // con el tipo general: el de Java 8 falla en Android 6
    private val busy = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    private var clock: ScheduledExecutorService? = null
    /** Un grupo de hilos por servidor: si uno tarda en responder, no frena al otro. */
    private var pools: Map<String, ExecutorService> = emptyMap()

    private class Health {
        @Volatile var problem: String? = null
        @Volatile var answered = 0L
        @Volatile var syncDue = 0L
    }
    private val health = mapOf("ha" to Health(), "homepage" to Health())
    @Volatile var changed: () -> Unit = {}
    /** Avisa cuando cambia la lista de equipos, no solo sus lecturas. */
    @Volatile var listChanged: () -> Unit = {}
    /** Por qué el servidor no está dando datos; null si todo va bien. */
    fun problem(kind: String) = health.getValue(kind).problem
    /** Cuándo respondió el servidor por última vez, en milisegundos; 0 si todavía no lo hizo. */
    fun answered(kind: String) = health.getValue(kind).answered

    init { client.pushed = { id -> if (id == null) forget("ha") else refresh(id) } }

    private fun down(c: Config) = c.active.map { it.kind }.filterTo(HashSet()) { problem(it) != null }

    /** Ningún servidor responde y hay equipos para consultar directamente. */
    val fallback get() = store.config.run { active.isNotEmpty() && down(this).size == active.size && devices.isNotEmpty() }

    fun devices(): List<DeviceConfig> = store.config.run { if (active.isNotEmpty() && !fallback) shown(down(this)) else devices }

    fun reading(id: String): Reading {
        val (measured, reading) = readings[id] ?: return Reading.NONE
        val now = store.config.run { devices + ha.devices + homepage.devices }.find { it.id == id } ?: return Reading.NONE
        // Una lectura de otra dirección ya no vale.
        return if (now.address == measured.address && now.type == measured.type) reading else Reading.NONE
    }

    @Synchronized fun start() {
        if (clock != null) return
        due.clear()
        health.values.forEach { it.syncDue = 0 }
        pools = mapOf("" to Executors.newFixedThreadPool(4), "ha" to Executors.newFixedThreadPool(2), "homepage" to Executors.newFixedThreadPool(4))
        clock = Executors.newSingleThreadScheduledExecutor().apply { scheduleWithFixedDelay(::tick, 0, 1000, TimeUnit.MILLISECONDS) }
    }

    @Synchronized fun stop() {
        clock?.shutdownNow(); clock = null
        pools.values.forEach { it.shutdownNow() }; pools = emptyMap()
        busy.clear()
        client.close()
    }

    /** Si el panel no está en pantalla, no deja una conexión abierta. */
    @Synchronized fun rest() { if (clock == null) client.close() }

    /** Cuándo se leyó este equipo por última vez, en milisegundos; 0 si todavía no. */
    fun seen(id: String) = seen[id] ?: 0L

    fun refresh(id: String) { due.remove(id) }

    fun refreshAll() { health.values.forEach { it.problem = null; it.syncDue = 0 }; due.clear() }

    private fun forget(kind: String) { due.keys.filter { Server.owner(it) == kind }.forEach(due::remove) }

    /** Relee la lista del servidor: cada diez minutos, o cada minuto mientras no responda. */
    private fun sync(h: Server) {
        val next = try {
            val (services, cert) = client.services(h)
            store.update { c ->
                val now = c.server(h.kind)
                if (now.address != h.address || !now.on) c else c.with(now.copy(services = services, cert = cert))
            }
            health.getValue(h.kind).answered = System.currentTimeMillis()
            null
        } catch (e: Exception) { (e as? Fail)?.code ?: if (h.kind == "ha") "not_ha" else "not_homepage" }
        if (store.config.server(h.kind).run { on && address == h.address }) report(h.kind, next)
    }

    private fun report(kind: String, next: String?) {
        val now = health.getValue(kind)
        if (now.problem == next) return
        now.problem = next
        forget(kind)
        if (next != null) now.syncDue = System.nanoTime() / 1_000_000 + retry(next)
        listChanged()
    }

    /** Un token rechazado no se arregla solo, y Home Assistant avisa al usuario en cada intento. */
    private fun retry(problem: String) = if (problem == "ha_login") 600_000 else 60_000

    private fun read(d: DeviceConfig): Reading {
        val owner = Server.owner(d.id)
        if (owner.isEmpty()) return probe(d)
        val h = store.config.server(owner)
        val service = h.services.find { it.id == d.id } ?: return Reading.NONE
        problem(owner)?.let { return lost(d.id, it) }
        val result = client.read(h, service)
        if (result.error in Server.ERRORS) { report(owner, result.error); return lost(d.id, result.error!!) }
        health.getValue(owner).answered = System.currentTimeMillis()
        return result
    }

    /** Sin servidor se conserva la última lectura, marcada como antigua. */
    private fun lost(id: String, problem: String): Reading {
        val old = reading(id)
        return when (old.state) {
            State.WAITING, State.ERROR -> Reading(State.ERROR, error = problem)
            else -> old.copy(state = State.STALE)
        }
    }

    /** Si la fuente no dice desde cuándo está caído, vale el momento en que se vio caer. Si ya estaba así al empezar, no se sabe. */
    private fun dated(d: DeviceConfig, r: Reading): Reading {
        if (r.state != State.DOWN || r.since > 0) return r
        val old = reading(d.id)
        val now = System.currentTimeMillis()
        return when {
            old.state == State.DOWN -> r.copy(since = old.since)
            old.state == State.OK && now - seen(d.id) < d.every * 3_000L + 30_000 -> r.copy(since = now / 1000)
            else -> r
        }
    }

    private fun tick() {
        val pools = pools.ifEmpty { return }
        val now = System.nanoTime() / 1_000_000
        for (server in store.config.active) {
            val state = health.getValue(server.kind)
            if (now < state.syncDue || !busy.add(server.kind)) continue
            state.syncDue = now + (state.problem?.let(::retry) ?: 600_000)
            runCatching { pools.getValue(server.kind).execute { try { sync(server) } finally { busy.remove(server.kind) } } }
                .onFailure { busy.remove(server.kind) }
        }
        for (d in devices()) {
            if (now < (due[d.id] ?: Long.MIN_VALUE) || !busy.add(d.id)) continue
            due[d.id] = now + d.every * 1000L
            runCatching {
                pools.getValue(Server.owner(d.id)).execute {
                    try {
                        val result = dated(d, try { read(d) } catch (e: Exception) { Reading(State.ERROR, error = "unknown") })
                        if (Thread.currentThread().isInterrupted) return@execute
                        readings[d.id] = d to result
                        if (result.state != State.STALE) seen[d.id] = System.currentTimeMillis()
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
        device("internet", "Internet", "internet", "network"), device("adguard", "AdGuard Home", "adguard", "network"),
        device("router1", "MikroTik Router", "mikrotik", "network"), device("router2", "MikroTik 02", "mikrotik", "network"),
        device("nas", "NAS", "port", "devices"), device("nvr", "NVR", "port", "devices"),
        device("camera", "Cámara patio", "port", "devices"), device("ftp", "FileZilla Server", "port", "devices"),
        device("torrent", "qBittorrent", "qbittorrent", "devices"), device("docker", "Docker", "port", "devices"),
    )

    private fun device(id: String, name: String, type: String, group: String) = DeviceConfig("demo-$id", name, type, "", group = group)

    private fun hour(base: Float, swing: Float) = List(60) { base + swing * (Math.sin(it / 7.0) + Math.sin(it / 2.3) / 3 + it / 60.0).toFloat() }

    fun reading(id: String, seconds: Long): Reading {
        val wave = (seconds / 3 % 5).toInt()
        return when (id) {
            "demo-adguard" -> Reading(State.OK, listOf(Metric("queries", Probe.count(1_757_962 + seconds % 100_000)), Metric("blocked", Probe.count(81_910 + seconds % 100_000 / 20)), Metric("latency", "${26 + wave} ms")))
            "demo-internet" -> Reading(State.OK, listOf(Metric("download", "${46 + wave} Mb/s"), Metric("upload", "${6 + wave / 2} Mb/s"), Metric("latency", "${11 + wave} ms")),
                trend = mapOf("download" to hour(30f, 14f), "upload" to hour(6f, 2f)))
            "demo-router1" -> Reading(State.OK, listOf(Metric("uptime", "1d 8h"), Metric("cpu", "${6 + wave} %"), Metric("memory", "11 %"), Metric("leases", "11")))
            "demo-router2" -> Reading(State.DOWN, since = System.currentTimeMillis() / 1000 - 180)
            "demo-camera" -> Reading(State.DOWN, since = System.currentTimeMillis() / 1000 - 720)
            "demo-torrent" -> Reading(State.OK, listOf(Metric("torrents", "6"), Metric("download", "${3 + wave} MB/s"), Metric("upload", "120 kB/s")))
            else -> Reading(State.OK, listOf(Metric("latency", "${2 + wave} ms")))
        }
    }
}
