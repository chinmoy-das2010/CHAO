import com.sap.gateway.ip.core.customdev.util.Message

// SCR_RetryDecision: NEVER throws. Prepares failure mail (always sent) and decides whether JMS should retry afterwards.
def Message processData(Message message) {
    message.getHeaders().findAll { k, v -> k.startsWith('X_') }.each { k, v -> if (message.getProperty(k.substring(2)) == null) message.setProperty(k.substring(2), v) }
    Throwable err = message.getProperty('CamelExceptionCaught') as Throwable
    String text = err?.getMessage() ?: (message.getProperty('MyMoMessage') ?: 'Unknown error').toString()
    if (err?.metaClass?.respondsTo(err, 'getResponseBody') && err.getResponseBody()) {
        message.setProperty('MyMo_Response', err.getResponseBody().toString())
        if (err.metaClass.respondsTo(err, 'getStatusCode')) message.setProperty('MyMoHttpStatus', err.getStatusCode().toString())
    }
    int retries = 0, max = 5
    try { retries = (message.getHeaders().get('SAPJMSRetries') ?: '0').toString().toInteger() } catch (Exception ignored) {}
    try { max = (message.getProperty('MaxJmsRetries') ?: '5').toString().toInteger() } catch (Exception ignored) {}
    String outcome = (message.getProperty('MyMoOutcome') ?: '').toString()
    boolean permanent = outcome == 'REJECTED' || ['[REJECTED]', '[DATA]', '[SECURITY]'].any { text.contains(it) }
    boolean retry = !permanent && retries < max

    message.setProperty('JmsRetry', retry.toString())
    message.setProperty('JmsRetryCount', retries.toString())
    message.setProperty('MailType', outcome == 'REJECTED' ? 'OUTCOME' : 'ALERT')
    message.setProperty('FinalError', text + (retry ? ' | Automatic retry ' + (retries + 1) + ' of ' + max + ' scheduled.' : ' | No further retry - manual action required.'))
    messageLogFactory.getMessageLog(message)?.addCustomHeaderProperty('JmsRetry', retries + '/' + max + (retry ? ' retry' : ' final'))
    return message
}