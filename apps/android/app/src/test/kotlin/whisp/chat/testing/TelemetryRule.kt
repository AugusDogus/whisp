package whisp.chat.testing

import org.junit.rules.TestWatcher
import org.junit.runner.Description
import whisp.chat.observability.Observability
import whisp.chat.observability.TelemetryRecord
import java.util.Collections

/** Captures what [Observability.record] would send, as if crash reporting were on. */
class TelemetryRule : TestWatcher() {
    val records: MutableList<TelemetryRecord> = Collections.synchronizedList(mutableListOf())

    /** Each record's `action`, in order. */
    val actions: List<String?> get() = records.map { it.data["action"] }

    override fun starting(description: Description) {
        Observability.testSink = { records += it }
    }

    override fun finished(description: Description) {
        Observability.testSink = null
    }
}
