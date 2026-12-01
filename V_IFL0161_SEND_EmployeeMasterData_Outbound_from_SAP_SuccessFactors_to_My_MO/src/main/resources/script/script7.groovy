import com.sap.gateway.ip.core.customdev.util.Message

def Message processData(Message message) {

    String reason = (
        message.getProperty('ValidationMessage') ?:
        'Validation did not return an approved result.'
    ).toString()

    throw new IllegalStateException(
        '[DATA] Complete employee CSV was not sent. ' + reason
    )
}