import com.sap.gateway.ip.core.customdev.util.Message
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

def Message processData(Message message) {

    def now = ZonedDateTime.now(ZoneId.of('Europe/Zurich'))
    def runDate = now.toLocalDate()

    int lookback
    int attempts
    int delay

    try {
        lookback = (
            message.getProperty('LeaverLookbackDays') ?: '60'
        ).toString().trim().toInteger()

        attempts = (
            message.getProperty('MaxAttempts') ?: '3'
        ).toString().trim().toInteger()

        delay = (
            message.getProperty('RetryDelaySeconds') ?: '60'
        ).toString().trim().toInteger()
    } catch (Exception ignored) {
        throw new IllegalStateException(
            '[TECHNICAL] Run parameters contain invalid numbers.'
        )
    }

    if (lookback < 0 || attempts < 1 || delay < 0) {
        throw new IllegalStateException(
            '[TECHNICAL] Run parameters are outside allowed ranges.'
        )
    }

    message.setProperty('RunDate', runDate.toString())
    message.setProperty(
        'LeaverCutoff',
        runDate.minusDays(lookback).toString()
    )

    message.setProperty(
        'FileName',
        'mymo_stammdaten_' +
        now.format(DateTimeFormatter.ofPattern('yyyyMMddHHmmss')) +
        '.csv'
    )

    message.setProperty('Attempt', '0')
    message.setProperty('Retry', 'true')
    message.setProperty('MyMoAccepted', 'false')

    message.setHeader('SAP_ApplicationID', 'EMP-' + runDate)

    def log = messageLogFactory.getMessageLog(message)
    log?.addCustomHeaderProperty('RunDate', runDate.toString())

    return message
}