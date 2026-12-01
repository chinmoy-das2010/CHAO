import com.sap.gateway.ip.core.customdev.util.Message
import java.util.zip.GZIPOutputStream

// SCR_PrepareQueue: body = GZIP(CSV); only small values travel, as headers "X_*" (exchange properties are NOT transferred)
def Message processData(Message message) {
    String csv = (message.getProperty('CsvPayload') ?: message.getBody(String) ?: '').toString()
    // Drop rows my-mo would reject (empty personal_number / postal_code)
    def ls = csv.readLines().findAll { it.trim() }
    if (ls.size() > 1) {
        String hdr = ls[0]
        String sep = hdr.count(';') > hdr.count(',') ? ';' : ','
        def splitRe = sep + '(?=(?:[^"]*"[^"]*")*[^"]*$)'
        def cols = hdr.split(splitRe, -1).collect { it.replace('"', '').trim().toLowerCase() }
        int iPn = cols.indexOf('personal_number'), iPc = cols.indexOf('postal_code')
        List<String> good = [], skipped = []
        ls.drop(1).eachWithIndex { l, i ->
            def v = l.split(splitRe, -1).collect { it.replace('"', '').trim() }
            boolean ok = (iPn < 0 || (iPn < v.size() && v[iPn])) && (iPc < 0 || (iPc < v.size() && v[iPc]))
            if (ok) good << l else skipped << ('row ' + (i + 1) + (iPn >= 0 && iPn < v.size() && v[iPn] ? ' (' + v[iPn] + ')' : ''))
        }
        if (!good) throw new IllegalStateException('[DATA] No valid rows left after removing rows without personal_number/postal_code.')
        csv = ([hdr] + good).join('\r\n') + '\r\n'
        message.setProperty('CsvPayload', csv)
        message.setProperty('RecordCount', good.size().toString())
        message.setProperty('SkippedRows', skipped.size() + (skipped ? ': ' + skipped.take(30).join(', ') + (skipped.size() > 30 ? ' ...' : '') : ''))
        messageLogFactory.getMessageLog(message)?.addCustomHeaderProperty('RowsSent/Skipped', good.size() + ' / ' + skipped.size())
    }
    def bos = new ByteArrayOutputStream()
    new GZIPOutputStream(bos).withCloseable { it.write(csv.getBytes('UTF-8')) }
    byte[] gz = bos.toByteArray()

    Map<String,String> keep = [:]
    message.getProperties().each { k, v ->
        if (!k.startsWith('Camel') && !k.startsWith('SAP') && (v instanceof String || v instanceof Number || v instanceof Boolean) && v.toString().length() <= 500)
            keep['X_' + k] = v.toString()
    }
    keep['X_PayloadEncoding'] = 'gzip'
    keep['X_PayloadSizeRaw'] = csv.length().toString()

    def hdrs = message.getHeaders()
    hdrs.keySet().toList().each { k -> if (!k.startsWith('SAP_')) hdrs.remove(k) }
    hdrs.keySet().toList().each { k -> def v = hdrs.get(k); if (v != null && v.toString().length() > 500) hdrs.remove(k) }
    keep.each { k, v -> message.setHeader(k, v) }
    message.getProperties().keySet().toList().findAll { !it.startsWith('Camel') }.each { message.getProperties().remove(it) }

    messageLogFactory.getMessageLog(message)?.addCustomHeaderProperty('JmsPayload', csv.length() + ' -> ' + gz.length + ' bytes (gzip)')
    if (gz.length > 18 * 1024 * 1024) throw new IllegalStateException('[DATA] Compressed payload ' + gz.length + ' bytes still exceeds JMS limit.')
    message.setBody(gz)
    return message
}