import com.sap.gateway.ip.core.customdev.util.Message

// SCR_RethrowForRetry: runs AFTER the failure mail. Throwing keeps the message in the JMS queue for retry.
def Message processData(Message message) {
    if ((message.getProperty('JmsRetry') ?: 'false').toString() == 'true')
        throw new IllegalStateException('[RETRY] ' + (message.getProperty('FinalError') ?: 'my-mo call failed'))
    return message
}