import com.jdcr.jdcrble.notifyBleCallback
import kotlinx.coroutines.CancellationException
import kotlin.test.*

class BleCallbackTest {
    @Test fun failedCallbacksAreNotRetriedAndLaterNotificationsStillRun() {
        val events = mutableListOf<String>()
        for (name in listOf("received", "failure")) {
            notifyBleCallback(name) {
                events += name
                error("device-id-must-not-be-logged")
            }
        }
        notifyBleCallback("received") { events += "next" }
        assertEquals(listOf("received", "failure", "next"), events)
    }

    @Test fun cancellationAndFatalErrorsAreNotConvertedToDiagnostics() {
        assertFailsWith<CancellationException> {
            notifyBleCallback("received") { throw CancellationException("cancel") }
        }
        assertFailsWith<AssertionError> {
            notifyBleCallback("failure") { throw AssertionError() }
        }
    }
}
