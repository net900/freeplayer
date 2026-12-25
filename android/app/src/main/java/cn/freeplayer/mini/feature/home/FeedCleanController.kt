package cn.freeplayer.mini.feature.home

/** Main-thread, event-driven idle timer. Repeated READY notifications must not postpone it. */
internal class FeedCleanController(
    private val eligible: () -> Boolean,
    private val schedule: (Runnable, Long) -> Unit,
    private val cancel: (Runnable) -> Unit,
    private val render: (Boolean) -> Unit,
) {
    private var pending: Runnable? = null
    private var touching = false
    var clean = false
        private set

    fun refresh() {
        if (touching || !eligible()) {
            reveal()
        } else if (pending == null && !clean) {
            val task = object : Runnable {
                override fun run() {
                    if (pending !== this) return
                    pending = null
                    if (!touching && eligible()) {
                        clean = true
                        render(true)
                    }
                }
            }
            pending = task
            schedule(task, 4_000L)
        }
    }

    fun touch(down: Boolean) {
        touching = down
        refresh()
    }

    fun reveal() {
        pending?.let(cancel)
        pending = null
        if (clean) {
            clean = false
            render(false)
        }
    }

    fun stop() {
        touching = false
        reveal()
    }
}
