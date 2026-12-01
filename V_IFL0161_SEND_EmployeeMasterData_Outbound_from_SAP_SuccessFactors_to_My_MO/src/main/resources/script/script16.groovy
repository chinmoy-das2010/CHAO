import com.sap.gateway.ip.core.customdev.util.Message
import javax.activation.DataHandler
import org.apache.camel.impl.DefaultAttachment
import javax.mail.util.ByteArrayDataSource
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import java.util.zip.GZIPInputStream

// SCR_AddMailAttachments: CSV payload (zipped if > 3 MB), my-mo response, run report
def Message processData(Message message) {
    String csv = (message.getProperty('CsvPayload') ?: message.getProperty('Payload') ?: '').toString()
    if (!csv) {
        // Fallback: payload still in body (gzip from JMS, or plain text)
        try {
            byte[] raw = message.getBody(byte[].class) ?: new byte[0]
            csv = (raw.length > 2 && (raw[0] & 0xff) == 0x1f && (raw[1] & 0xff) == 0x8b) ? new GZIPInputStream(new ByteArrayInputStream(raw)).getText('UTF-8') : new String(raw, 'UTF-8')
        } catch (Exception ignored) {}
    }
    String fileName = (message.getProperty('FileName') ?: 'mymo_payload.csv').toString()
    if (csv) {
        byte[] data = csv.getBytes('UTF-8')
        if (data.length > 3 * 1024 * 1024) {
            def bos = new ByteArrayOutputStream()
            new ZipOutputStream(bos).withCloseable { z -> z.putNextEntry(new ZipEntry(fileName)); z.write(data); z.closeEntry() }
            message.addAttachmentObject(fileName + '.zip', new DefaultAttachment(new DataHandler(new ByteArrayDataSource(bos.toByteArray(), 'application/zip'))))
        } else {
            message.addAttachmentObject(fileName, new DefaultAttachment(new DataHandler(new ByteArrayDataSource(data, 'text/csv'))))
        }
    }
    String resp = (message.getProperty('MyMo_Response') ?: '').toString()
    if (resp) message.addAttachmentObject('MyMo_Response.json', new DefaultAttachment(new DataHandler(new ByteArrayDataSource(resp.getBytes('UTF-8'), 'application/json'))))
    def rep = new StringBuilder()
    ['MailState','MyMoOutcome','MyMoHttpStatus','MyMoTaskId','MyMoMessage','RecordCount','FileName','JmsRetryCount','ValidationStatus','BlankPostalCodes','SkippedRows','InvalidOptionalValues','FinalError'].each { k ->
        def v = message.getProperty(k); if (v != null) rep << k << ': ' << v.toString() << '\n' }
    Throwable err = message.getProperty('CamelExceptionCaught') as Throwable
    if (err) { def sw = new StringWriter(); err.printStackTrace(new PrintWriter(sw)); rep << '\n--- Error ---\n' << sw.toString().take(20000) }
    message.addAttachmentObject('RunReport.txt', new DefaultAttachment(new DataHandler(new ByteArrayDataSource(rep.toString().getBytes('UTF-8'), 'text/plain'))))
    return message
}
