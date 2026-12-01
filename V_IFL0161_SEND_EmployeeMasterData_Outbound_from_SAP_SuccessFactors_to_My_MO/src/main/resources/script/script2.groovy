import com.sap.gateway.ip.core.customdev.util.Message
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

def Message processData(Message message) {

    def now = ZonedDateTime.now(ZoneId.of('Europe/Zurich'))
    def runDate = now.toLocalDate()

    int lookback
    int maxAttempts
    int retryDelay

    try {
        lookback = (
            message.getProperty('LeaverLookbackDays') ?: '60'
        ).toString().trim().toInteger()

        maxAttempts = (
            message.getProperty('MaxAttempts') ?: '3'
        ).toString().trim().toInteger()

        retryDelay = (
            message.getProperty('RetryDelaySeconds') ?: '60'
        ).toString().trim().toInteger()
    } catch (Exception ignored) {
        throw new IllegalStateException(
            '[TECHNICAL] Invalid numeric run parameters.'
        )
    }

    if (lookback < 0 || maxAttempts < 1 || retryDelay < 0) {
        throw new IllegalStateException(
            '[TECHNICAL] Invalid lookback, attempt or retry-delay setting.'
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

    message.setHeader(
        'SAP_ApplicationID',
        'EMP-' + runDate.toString()
    )

    def log = messageLogFactory.getMessageLog(message)

    if (log) {
        log.addCustomHeaderProperty(
            'RunDate',
            runDate.toString()
        )
    }

    return message
}