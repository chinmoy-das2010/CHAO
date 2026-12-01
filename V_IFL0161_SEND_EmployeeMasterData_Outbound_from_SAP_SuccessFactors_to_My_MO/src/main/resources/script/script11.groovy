import com.sap.gateway.ip.core.customdev.util.Message

def Message processData(Message message) {

    def value = { String name ->
        (message.getProperty(name) ?: '').toString()
    }

    if (value('MyMoAccepted') != 'true') {
        throw new IllegalStateException(
            '[TECHNICAL] Cannot log an accepted result without acceptance.'
        )
    }

    def log = messageLogFactory.getMessageLog(message)

    if (log) {
        log.addCustomHeaderProperty('FileName', value('FileName'))
        log.addCustomHeaderProperty('Attempts', value('Attempt'))
        log.addCustomHeaderProperty('RecordCount', value('RecordCount'))
        log.addCustomHeaderProperty('MyMoResponse', value('MyMoResponse'))
    }

    message.getHeaders().remove('Authorization')
    message.setHeader('Content-Type', 'text/plain; charset=utf-8')

    message.setBody(
        'INT-01: Complete employee CSV accepted by my-mo.\n' +
        'File: ' + value('FileName') + '\n' +
        'Employee rows: ' + value('RecordCount') + '\n' +
        'Leaver rows: ' + value('LeaverCount') + '\n' +
        'Attempts: ' + value('Attempt') + '\n' +
        'Final asynchronous import must be checked in my-mo.'
    )

    return message
}