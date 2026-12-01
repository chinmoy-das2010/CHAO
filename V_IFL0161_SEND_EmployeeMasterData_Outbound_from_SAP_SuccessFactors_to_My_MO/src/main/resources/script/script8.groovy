import com.sap.gateway.ip.core.customdev.util.Message
import com.sap.it.api.ITApiFactory
import com.sap.it.api.securestore.SecureStoreService
import java.util.zip.GZIPInputStream

// SCR_SetMyMoAuth: builds multipart/form-data (field "file") + Bearer token
def Message processData(Message message) {
    message.getHeaders().findAll { k, v -> k.startsWith('X_') }.each { k, v -> if (message.getProperty(k.substring(2)) == null) message.setProperty(k.substring(2), v) }
    String alias = (message.getProperty('MyMoApiKeyAlias') ?: 'MYMO_API_KEY_STG').toString().trim()
    def store = ITApiFactory.getService(SecureStoreService.class, null)
    if (store == null) throw new IllegalStateException('[SECURITY] Secure Store service is unavailable.')
    def credential
    try { credential = store.getUserCredential(alias) } catch (Exception e) {
        throw new IllegalStateException('[SECURITY] Cannot read Security Material ' + alias + '.')
    }
    if (credential == null) throw new IllegalStateException('[SECURITY] Security Material ' + alias + ' not found.')
    String key = new String(credential.getPassword()).trim()
    if (!key || key.contains('\r') || key.contains('\n')) throw new IllegalStateException('[SECURITY] my-mo API key is empty or invalid.')

    // After JMS the CSV arrives as body; keep it as property for mails/attachments
    String csv = (message.getProperty('CsvPayload') ?: '').toString()
    if (!csv) {
        byte[] raw = message.getBody(byte[].class) ?: new byte[0]
        if (raw.length > 2 && (raw[0] & 0xff) == 0x1f && (raw[1] & 0xff) == 0x8b) {
            csv = new GZIPInputStream(new ByteArrayInputStream(raw)).getText('UTF-8')
        } else { csv = new String(raw, 'UTF-8') }
        message.setProperty('CsvPayload', csv)
    }
    if (!csv.trim()) throw new IllegalStateException('[DATA] CSV payload is missing.')

    String fileName = (message.getProperty('FileName') ?: 'mymo_stammdaten.csv').toString()
    long maxBytes = ((message.getProperty('MaxChunkBytes') ?: '1000000').toString().trim() ?: '1000000') as long
    String host = (message.getProperty('MyMo_Host') ?: 'https://api-staging.my-mo.com').toString().trim()

    // Split CSV into chunks (header repeated) below my-mo upload limit
    def lines = csv.readLines()
    String header = lines[0]
    List<String> chunks = []
    def sb = new StringBuilder(header).append('\r\n')
    for (int i = 1; i < lines.size(); i++) {
        String l = lines[i]
        if (!l.trim()) continue
        if (sb.length() > header.length() + 2 && sb.length() + l.length() + 2 > maxBytes) { chunks << sb.toString(); sb = new StringBuilder(header).append('\r\n') }
        sb.append(l).append('\r\n')
    }
    if (sb.length() > header.length() + 2) chunks << sb.toString()
    if (!chunks) chunks << csv
    message.setProperty('ChunkCount', chunks.size().toString())

    // Chunks 1..n-1 are posted here; the last chunk goes through the HTTP adapter (normal outcome handling)
    List<String> taskIds = []
    for (int c = 0; c < chunks.size() - 1; c++) {
        def mp = multipart(chunks[c], fileName.replace('.csv', '_part' + (c + 1) + '.csv'))
        def con = (HttpURLConnection) new URL(host + '/companies/employees/csv').openConnection()
        con.setRequestMethod('POST'); con.setDoOutput(true); con.setConnectTimeout(30000); con.setReadTimeout(120000)
        con.setRequestProperty('Authorization', 'Bearer ' + key)
        con.setRequestProperty('Content-Type', 'multipart/form-data; boundary=' + mp[0])
        con.setRequestProperty('Accept', '*/*')
        con.outputStream.withCloseable { it.write((byte[]) mp[1]) }
        int rc = con.responseCode
        String resp = (rc < 400 ? con.inputStream : con.errorStream)?.getText('UTF-8') ?: ''
        if (rc < 200 || rc >= 300) throw new IllegalStateException((rc >= 400 && rc < 500 ? '[REJECTED]' : '[CONNECTIVITY]') + ' my-mo returned HTTP ' + rc + ' for chunk ' + (c + 1) + '/' + chunks.size() + ' (' + chunks[c].length() + ' bytes). Reduce MaxChunkBytes. ' + resp.take(300))
        def m = (resp =~ /"task_id"\s*:\s*"([^"]+)"/); if (m.find()) taskIds << m.group(1)
    }
    message.setProperty('MyMoChunkTaskIds', taskIds.join(', '))
    messageLogFactory.getMessageLog(message)?.addCustomHeaderProperty('Chunks', chunks.size() + ' (max ' + maxBytes + ' bytes)')

    def last = multipart(chunks[-1], chunks.size() > 1 ? fileName.replace('.csv', '_part' + chunks.size() + '.csv') : fileName)
    String boundary = last[0]
    def out = new ByteArrayOutputStream(); out.write((byte[]) last[1])
    message.getHeaders().remove('CamelHttpResponseCode')
    message.setBody(out.toByteArray())
    message.setHeader('Authorization', 'Bearer ' + key)
    message.setHeader('Content-Type', 'multipart/form-data; boundary=' + boundary)
    message.setHeader('Accept', '*/*')
    messageLogFactory.getMessageLog(message)?.addCustomHeaderProperty('FileName', fileName)
    return message
}

def multipart(String data, String name) {
    String boundary = '----CPIBoundary' + UUID.randomUUID().toString().replace('-', '')
    def out = new ByteArrayOutputStream()
    out.write(('--' + boundary + '\r\nContent-Disposition: form-data; name="file"; filename="' + name + '"\r\nContent-Type: text/csv\r\n\r\n').getBytes('UTF-8'))
    out.write(data.getBytes('UTF-8'))
    out.write(('\r\n--' + boundary + '--\r\n').getBytes('UTF-8'))
    return [boundary, out.toByteArray()]
}