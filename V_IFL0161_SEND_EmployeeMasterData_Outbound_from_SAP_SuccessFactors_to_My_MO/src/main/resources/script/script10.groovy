import com.sap.gateway.ip.core.customdev.util.Message

def Message processData(Message message) {

    String accepted = (
        message.getProperty('MyMoAccepted') ?: 'false'
    ).toString()

    if (accepted != 'true') {
        throw new IllegalStateException(
            '[TECHNICAL] Posting loop ended without API acceptance.'
        )
    }

    return message
}