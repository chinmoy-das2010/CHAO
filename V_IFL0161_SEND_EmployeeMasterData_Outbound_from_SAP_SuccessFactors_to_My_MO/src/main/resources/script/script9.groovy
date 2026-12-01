import com.sap.gateway.ip.core.customdev.util.Message
import groovy.json.JsonSlurper

// SCR_CheckMyMoResponse: never throws; classifies SUCCESS / RETRY / REJECTED
def Message processData(Message message) {
    def h = message.getHeaders()
    int status = 0
    try { status = (h.get('CamelHttpResponseCode') ?: '0').toString().toInteger() } catch (Exception ignored) {}
    String resp = ''
    try { resp = message.getBody(String) ?: '' } catch (Exception ignored) {}
    String taskId = '', msg = ''
    try { def j = new JsonSlurper().parseText(resp); taskId = (j?.task_id ?: '').toString(); msg = (j?.message ?: j?.detail ?: '').toString() } catch (Exception ignored) {}

    String outcome
    if (status >= 200 && status < 300) outcome = 'SUCCESS'
    else if (status == 0 || status >= 500) outcome = 'RETRY'
    else outcome = 'REJECTED'

    message.setProperty('MyMoHttpStatus', status.toString())
    message.setProperty('MyMo_Response', resp ?: '(empty response)')
    String prev = (message.getProperty('MyMoChunkTaskIds') ?: '').toString(); if (prev) taskId = prev + (taskId ? ', ' + taskId : '')
    message.setProperty('MyMoTaskId', taskId)
    message.setProperty('MyMoMessage', msg ?: (status == 413 ? 'Payload Too Large - file exceeds my-mo upload limit' : ''))
    message.setProperty('MyMoOutcome', outcome)
    message.setProperty('MyMoAccepted', outcome == 'SUCCESS' ? 'true' : 'false')
    def log = messageLogFactory.getMessageLog(message)
    log?.addCustomHeaderProperty('MyMoHttpStatus', status.toString())
    log?.addCustomHeaderProperty('MyMoOutcome', outcome)
    if (taskId) log?.addCustomHeaderProperty('MyMoTaskId', taskId)
    log?.addAttachmentAsString('MyMo_Response_' + status, resp ?: '(empty)', 'text/plain')
    return message
}
