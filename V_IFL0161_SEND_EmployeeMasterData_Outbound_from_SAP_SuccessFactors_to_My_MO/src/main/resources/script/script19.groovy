import com.sap.gateway.ip.core.customdev.util.Message

// SCR_EvaluateOutcome: SUCCESS continues; RETRY/REJECTED raise error -> Exception Subprocess decides retry or final mail
def Message processData(Message message) {
    String outcome = (message.getProperty('MyMoOutcome') ?: 'RETRY').toString()
    String status = (message.getProperty('MyMoHttpStatus') ?: '0').toString()
    if (outcome == 'SUCCESS') { message.setProperty('MailType', 'OUTCOME'); return message }
    if (outcome == 'REJECTED') throw new IllegalStateException('[REJECTED] my-mo returned HTTP ' + status + ' - ' + (message.getProperty('MyMoMessage') ?: 'request rejected'))
    throw new IllegalStateException('[CONNECTIVITY] my-mo returned HTTP ' + status + ' - message kept in JMS queue for retry.')
}
