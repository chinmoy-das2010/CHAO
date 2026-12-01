import com.sap.gateway.ip.core.customdev.util.Message
import java.time.ZonedDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

// SCR_BuildMail: SAP-style HTML mail for SUCCESS, REJECTED (e.g. HTTP 413) and technical FAILURE
String esc(Object v) { (v ?: '').toString().replace('&', '&amp;').replace('<', '&lt;').replace('>', '&gt;').replace('"', '&quot;') }
String p(Message m, String n, String d = '') { def v = m.getProperty(n); v == null ? d : v.toString() }
String row(String k, String v) { "<tr><td style='padding:6px 12px;background:#f5f6f7;color:#32363a;font-weight:bold;width:220px;border-bottom:1px solid #e5e5e5'>${esc(k)}</td><td style='padding:6px 12px;color:#32363a;border-bottom:1px solid #e5e5e5'>${v}</td></tr>" }

def Message processData(Message message) {
    message.getHeaders().findAll { k, v -> k.startsWith('X_') }.each { k, v -> if (message.getProperty(k.substring(2)) == null) message.setProperty(k.substring(2), v) }
    String env = p(message, 'Env', 'TEST')
    String mailType = p(message, 'MailType', 'ALERT')
    String outcome = p(message, 'MyMoOutcome')
    Throwable err = message.getProperty('CamelExceptionCaught') as Throwable
    String errText = p(message, 'FinalError', err?.getMessage() ?: '')

    String state, color, title, recipients
    if (mailType == 'OUTCOME' && outcome == 'SUCCESS') {
        state = 'SUCCESS'; color = '#107e3e'; title = 'Employee master data delivered to my-mo'
        recipients = p(message, 'MailToSuccess', p(message, 'MailToBusiness'))
    } else if (mailType == 'OUTCOME') {
        state = 'REJECTED'; color = '#e9730c'; title = 'my-mo rejected the employee file (HTTP ' + p(message, 'MyMoHttpStatus') + ')'
        recipients = [p(message, 'MailToSupport'), p(message, 'MailToBusiness')].findAll { it }.join(',')
    } else {
        state = 'FAILED'; color = '#bb0000'; title = 'INT-01 interface run failed'
        recipients = p(message, 'MailToSupport')
    }
    String category = (errText =~ /\[([A-Z]+)/) ? (errText =~ /\[([A-Z]+)/)[0][1] : (state == 'SUCCESS' ? 'NONE' : 'TECHNICAL')
    String now = ZonedDateTime.now(ZoneId.of('Europe/Zurich')).format(DateTimeFormatter.ofPattern('dd.MM.yyyy HH:mm:ss z'))
    String mplId = (message.getHeaders().get('SAP_MessageProcessingLogID') ?: '').toString()

    def rows = new StringBuilder()
    rows << row('Status', "<span style='background:${color};color:#fff;padding:2px 10px;border-radius:10px;font-weight:bold'>${state}</span>")
    rows << row('Interface', 'INT-01 SAP SuccessFactors &rarr; my-mo Employee Master Data')
    rows << row('Environment', esc(env))
    rows << row('Timestamp', esc(now))
    rows << row('File name', esc(p(message, 'FileName')))
    rows << row('Records sent', esc(p(message, 'RecordCount')))
    rows << row('my-mo HTTP status', esc(p(message, 'MyMoHttpStatus', '-')))
    if (p(message, 'MyMoTaskId')) rows << row('my-mo Task ID', "<b>${esc(p(message, 'MyMoTaskId'))}</b>")
    if (p(message, 'MyMoMessage')) rows << row('my-mo message', esc(p(message, 'MyMoMessage')))
    if (p(message, 'JmsRetryCount')) rows << row('JMS retries', esc(p(message, 'JmsRetryCount')))
    if (state != 'SUCCESS') { rows << row('Error category', esc(category)); rows << row('Error details', "<pre style='white-space:pre-wrap;margin:0;font-family:Consolas,monospace;font-size:12px'>${esc(errText ?: p(message, 'MyMo_Response'))}</pre>") }
    rows << row('Message Processing Log ID', esc(mplId))

    String action = state == 'SUCCESS' ? 'No action required. my-mo started the import; track it with the Task ID above.' :
        state == 'REJECTED' ? 'my-mo refused the file. Check the attached response and payload (HTTP 413 = file too large: ask my-mo to raise the limit or split the file). The message was removed from the queue.' :
        'Check the attached payload and the CPI Message Monitor using the MPL ID above. Connectivity errors are retried automatically from the JMS queue.'

    String body = """<html><body style='margin:0;background:#f7f7f7;font-family:Arial,Helvetica,sans-serif'>
<table width='100%' cellpadding='0' cellspacing='0'><tr><td align='center' style='padding:20px'>
<table width='760' cellpadding='0' cellspacing='0' style='background:#fff;border:1px solid #d9d9d9'>
<tr><td style='background:#354a5f;color:#fff;padding:14px 20px;font-size:18px'>SAP Integration Suite &middot; Cloud Integration</td></tr>
<tr><td style='background:${color};color:#fff;padding:12px 20px;font-size:16px;font-weight:bold'>${esc(title)}</td></tr>
<tr><td style='padding:16px 20px'><table width='100%' cellpadding='0' cellspacing='0' style='font-size:13px;border:1px solid #e5e5e5'>${rows}</table>
<p style='font-size:13px;color:#32363a;margin-top:16px'><b>Next step:</b> ${esc(action)}</p>
<p style='font-size:12px;color:#6a6d70'>Attachments: sent CSV payload, my-mo response, run report.</p></td></tr>
<tr><td style='background:#f5f6f7;color:#6a6d70;padding:10px 20px;font-size:11px'>Automatic message from SAP Cloud Integration (V_IFL0161). Please do not reply.</td></tr>
</table></td></tr></table></body></html>"""

    message.setProperty('MailState', state)
    message.setProperty('Recipients', recipients ?: p(message, 'MailToSupport'))
    message.setProperty('MailSubject', "[CPI][${env}] ${state} - INT-01 Employee Master Data to my-mo" + (p(message, 'MyMoTaskId') ? ' - Task ' + p(message, 'MyMoTaskId') : ''))
    message.setHeader('Content-Type', 'text/html; charset=UTF-8')
    message.setBody(body)
    return message
}
