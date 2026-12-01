import com.sap.gateway.ip.core.customdev.util.Message
import java.text.SimpleDateFormat

def Message processData(Message message) {

    def prop = { String name, String fallback ->
        def value = message.getProperty(name)
        value == null || value.toString().trim().isEmpty() ? fallback : value.toString()
    }

    def esc = { Object input ->
        String text = input == null ? '' : input.toString()
        text.replace('&', '&amp;').replace('<', '&lt;').replace('>', '&gt;')
            .replace('"', '&quot;').replace("'", '&#39;')
    }

    def row = { String label, String value ->
        '<tr><td style="padding:6px 10px;border:1px solid #d9d9d9;background:#f5f6f7;' +
        'width:30%;font-weight:bold;">' + esc(label) + '</td>' +
        '<td style="padding:6px 10px;border:1px solid #d9d9d9;">' + esc(value) + '</td></tr>'
    }

    Throwable error = message.getProperty('CamelExceptionCaught') as Throwable
    List<String> errorTexts = []
    int depth = 0
    while (error != null && depth < 10) {
        errorTexts << (error.getMessage() ?: error.getClass().getName())
        error = error.getCause()
        depth++
    }
    String combined = errorTexts.join(' | ')
    String category = 'TECHNICAL'
    if (combined.contains('[DATA]')) {
        category = 'DATA'
    } else if (combined.contains('[SECURITY]')) {
        category = 'SECURITY'
    } else if (combined.contains('[CONNECTIVITY]')) {
        category = 'CONNECTIVITY'
    }

    String env = prop('Env', 'UNKNOWN').trim()
    List<String> recipients = []
    recipients.addAll(prop('MailToSupport', '').split('[,;]').collect { it.trim() }.findAll { it })
    if (category == 'DATA') {
        recipients.addAll(prop('MailToBusiness', '').split('[,;]').collect { it.trim() }.findAll { it })
    }
    recipients = recipients.unique()
    if (recipients.isEmpty()) {
        throw new IllegalStateException('[TECHNICAL] Alert recipients are missing.')
    }

    String action
    switch (category) {
        case 'DATA':
            action = 'HR/support: correct the SuccessFactors data listed below, confirm no run is active, then rerun the integration.'
            break
        case 'SECURITY':
            action = 'Support: verify the my-mo API key or OAuth credential and certificate validity in the CPI Security Material.'
            break
        case 'CONNECTIVITY':
            action = 'Support: check my-mo / SuccessFactors availability. For a timeout, confirm whether my-mo already accepted the file before resending.'
            break
        default:
            action = 'Integration support: open the failed message in CPI Message Processing Monitor using the Message ID below.'
    }

    String timestamp = new SimpleDateFormat('yyyy-MM-dd HH:mm:ss z').format(new Date())
    String messageId = (message.getHeaders().get('SAP_MessageProcessingLogID') ?:
        'See CPI Message Processing Monitor').toString()
    String iflowName = 'V_IFL0161_SEND_EmployeeMasterData_Outbound_from_SAP_SuccessFactors_to_My_MO'
    String validation = prop('ValidationReport', '').take(20000)
    String payload = prop('Payload', '') ?: (message.getBody(String) ?: '')
    payload = payload.take(50000)

    String body =
        '<html><body style="font-family:Arial,Helvetica,sans-serif;font-size:13px;color:#32363a;">' +
        '<div style="background:#b00020;color:#ffffff;padding:12px 16px;font-size:16px;font-weight:bold;">' +
        'SAP Cloud Integration - Integration Flow FAILED</div>' +
        '<p>Dear Support Team,</p>' +
        '<p>The integration flow <b>INT-01 Employee Master Data (SuccessFactors to my-mo)</b> ' +
        'failed. Details, error information and the payload are listed below.</p>' +
        '<h3 style="color:#0a6ed1;">1. Run details</h3><table style="border-collapse:collapse;width:100%;">' +
        row('Status', 'FAILED') +
        row('Error category', category) +
        row('Environment', env) +
        row('Integration flow', iflowName) +
        row('Message ID', messageId) +
        row('Timestamp', timestamp) +
        '</table>' +
        '<h3 style="color:#0a6ed1;">2. Error information</h3><table style="border-collapse:collapse;width:100%;">' +
        row('Error message', errorTexts.join(' | ') ?: 'No error text available') +
        row('Recommended action', action) +
        '</table>' +
        (validation ? '<h3 style="color:#0a6ed1;">3. Validation report</h3>' +
            '<pre style="background:#f5f6f7;padding:10px;white-space:pre-wrap;">' + esc(validation) + '</pre>' : '') +
        '<h3 style="color:#0a6ed1;">' + (validation ? '4' : '3') + '. Payload</h3>' +
        '<p style="color:#6a6d70;">Message payload at the time of failure (truncated to 50,000 characters). ' +
        'Full payload is available in CPI Message Processing Monitor.</p>' +
        '<pre style="background:#f5f6f7;padding:10px;white-space:pre-wrap;font-size:12px;">' +
        esc(payload) + '</pre>' +
        '<hr style="border:none;border-top:1px solid #d9d9d9;margin-top:24px;">' +
        '<p style="color:#6a6d70;font-size:11px;">This is an automated notification generated by SAP Cloud Integration. ' +
        'Please do not reply to this message.</p>' +
        '</body></html>'

    message.setProperty('ErrorCategory', category)
    message.setProperty('Recipients', recipients.join(','))
    message.setProperty('MailSubject', '[CPI][' + env + '] FAILED - INT-01 Employee Master Data - ' + category)
    message.setHeader('Content-Type', 'text/html; charset=UTF-8')
    message.getHeaders().remove('Authorization')
    message.setBody(body)

    def log = messageLogFactory.getMessageLog(message)
    log?.addCustomHeaderProperty('ErrorCategory', category)

    return message
}
