package com.shieldhero.app.domain

/** Adds up per-app foreground time from Android's activity events. */
object ForegroundTime {
    enum class Type { RESUMED, PAUSED, STOPPED, DEVICE_OFF }

    data class Event(val type: Type, val pkg: String, val activity: String, val at: Long)

    private class App {
        /** Resumed activities of the app; the app is in front while there is at least one. */
        val open = HashSet<String>()
        /** Paused activities whose "stopped" event is still to come. */
        val awaitingStop = HashSet<String>()
        var since = 0L
        var total = 0L

        fun close(activity: String, at: Long) {
            if (open.remove(activity) && open.isEmpty()) total += at - since
        }
    }

    /**
     * Package -> foreground milliseconds between [start] and [now], from [events] in time order.
     *
     * Moving between two screens of one app gives: A paused, B resumed, A stopped. That late "stopped"
     * must not end B's time, so activities are tracked one by one, and a stop after a pause is ignored.
     */
    fun totals(events: Sequence<Event>, start: Long, now: Long): Map<String, Long> {
        val apps = HashMap<String, App>()
        for (e in events) {
            if (e.type == Type.DEVICE_OFF) {
                apps.values.forEach { a -> a.open.toList().forEach { a.close(it, e.at) }; a.awaitingStop.clear() }
                continue
            }
            val firstEvent = e.pkg !in apps
            val app = apps.getOrPut(e.pkg) { App() }
            when (e.type) {
                Type.RESUMED -> {
                    if (app.open.isEmpty()) app.since = e.at
                    app.open += e.activity
                }
                Type.PAUSED -> {
                    // Already in front when the day began: its "resumed" event was yesterday.
                    if (firstEvent) { app.since = start; app.open += e.activity }
                    app.close(e.activity, e.at)
                    app.awaitingStop += e.activity
                }
                Type.STOPPED -> if (!app.awaitingStop.remove(e.activity)) app.close(e.activity, e.at)
                Type.DEVICE_OFF -> Unit
            }
        }
        return apps.mapValues { (_, a) -> if (a.open.isEmpty()) a.total else a.total + (now - a.since) }.filterValues { it > 0 }
    }
}
