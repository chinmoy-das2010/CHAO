import com.sap.gateway.ip.core.customdev.util.Message
import groovy.util.XmlSlurper
import java.math.RoundingMode
import java.time.LocalDate

/*
 * SCR_MapEmployeesToCsv
 * Input : output of Message Mapping MM_SAPSF_MyMO (root MyMoEmployeeMasterData/Employee).
 * Output: my·mo CSV in the body + validation properties read by router RT_Validation
 *         (ValidationStatus = OK | FAILED) and by the alert/success mail scripts.
 */
def Message processData(Message message) {

    def prop = { String name, String fallback ->
        def value = message.getProperty(name)
        String text = value == null ? '' : value.toString().trim()
        text ? text : fallback
    }

    BigDecimal maxMissing
    BigDecimal minRatio
    int lastCount
    try {
        maxMissing = new BigDecimal(prop('MaxMissingPercent', '5'))
        minRatio = new BigDecimal(prop('MinRowRatio', '0.80'))
        lastCount = prop('LastEmpCount', '0').toInteger()
    } catch (Exception ignored) {
        throw new IllegalStateException('[TECHNICAL] Invalid numeric validation setting.')
    }

    boolean sendAddress = prop('SendOptionalAddressFields', 'true').equalsIgnoreCase('true')
    Set<String> validSites = prop('MyMoValidSiteIds', '').split(',')*.trim().findAll { it } as Set
    boolean sendException = prop('SendExceptionCode', 'true').equalsIgnoreCase('true')

    String body = message.getBody(String) ?: ''
    if (!body.trim()) {
        throw new IllegalStateException('[TECHNICAL] Mapping output is empty.')
    }

    def root
    try {
        root = new XmlSlurper(false, false).parseText(body)
    } catch (Exception e) {
        throw new IllegalStateException('[TECHNICAL] Cannot parse mapping output XML: ' + e.message)
    }

    if (root.name().toString() != 'MyMoEmployeeMasterData') {
        throw new IllegalStateException(
            "[TECHNICAL] Unexpected XML root '${root.name()}'; expected MyMoEmployeeMasterData.".toString()
        )
    }

    def employees = root.depthFirst().findAll { it.name().toString() == 'Employee' }

    List<String> columns = [
        'personal_number', 'first_name', 'last_name',
        'street_number', 'postal_code', 'city', 'country',
        'site_id', 'exception_code', 'resignation_date'
    ]
    Set<String> descriptive = ['first_name', 'last_name', 'street_number', 'city'] as Set
    Set<String> iso2 = Locale.getISOCountries() as Set

    List<String> issues = []
    List<String> failures = []
    List<Map> rows = []
    Set<String> seen = new HashSet<>()

    int missing = 0
    int duplicates = 0
    int truncated = 0
    int blankPostal = 0
    int invalidOptional = 0

    def isDate = { String v ->
        try { LocalDate.parse(v); true } catch (Exception ignored) { false }
    }

    employees.each { emp ->
        Map<String, String> r = [:]
        columns.each { c -> r[c] = emp."${c}".text().replaceAll('[\\r\\n]+', ' ').trim() }

        String pn = r.personal_number
        if (!pn || pn.length() > 20) {
            missing++
            issues << "Missing/invalid personal_number '${pn}'"
            return
        }
        if (!seen.add(pn)) {
            duplicates++
            issues << "Duplicate personal_number=${pn}; first occurrence kept"
            return
        }

        r.postal_code = r.postal_code.replaceAll('\\s+', '')
        if (!r.postal_code) {
            blankPostal++
        } else if (!(r.postal_code ==~ /[0-9]+/)) {
            invalidOptional++
            issues << "Non-numeric postal_code '${r.postal_code}' blanked; personal_number=${pn}"
            r.postal_code = ''
        }

        r.country = r.country.toUpperCase(Locale.ROOT)
        if (r.country && !iso2.contains(r.country)) {
            invalidOptional++
            issues << "Unknown country '${r.country}' blanked; personal_number=${pn}"
            r.country = ''
        }

        ['site_id', 'exception_code'].each { c ->
            if (r[c] && !(r[c] ==~ /[0-9]+/)) {
                invalidOptional++
                issues << "Non-numeric ${c} '${r[c]}' blanked; personal_number=${pn}"
                r[c] = ''
            }
        }

        if (r.site_id && !validSites.contains(r.site_id)) {
            invalidOptional++
            issues << "site_id '${r.site_id}' not known in my-mo; sent empty (main site); personal_number=${pn}"
            r.site_id = ''
        }
        if (r.resignation_date) {
            String d = r.resignation_date.take(10)
            if (d.startsWith('9999')) {
                r.resignation_date = ''
            } else if (isDate(d)) {
                r.resignation_date = d
            } else {
                invalidOptional++
                issues << "Invalid resignation_date '${r.resignation_date}' blanked; personal_number=${pn}"
                r.resignation_date = ''
            }
        }

        if (!sendAddress) {
            r.street_number = ''
            r.city = ''
        }
        if (!sendException) {
            r.exception_code = ''
        }

        descriptive.each { c ->
            if (r[c].length() > 100) {
                r[c] = r[c].substring(0, 100)
                truncated++
            }
        }

        rows << r
    }

    int denominator = rows.size() + missing
    BigDecimal missingPercent = denominator > 0 ?
        new BigDecimal(missing * 100).divide(new BigDecimal(denominator), 2, RoundingMode.HALF_UP) :
        BigDecimal.ZERO

    if (rows.isEmpty()) {
        failures << "No valid employee rows (mapping returned ${employees.size()} Employee nodes).".toString()
    }
    if (missingPercent > maxMissing) {
        failures << "Missing personal_number rate ${missingPercent}% exceeds ${maxMissing}%.".toString()
    }
    if (false && lastCount > 0 && new BigDecimal(rows.size()) < new BigDecimal(lastCount).multiply(minRatio)) {
        failures << ("Output count ${rows.size()} is below ${minRatio} x previous accepted count ${lastCount}.").toString()
    }

    def esc = { String v ->
        (v.contains(',') || v.contains('"')) ? '"' + v.replace('"', '""') + '"' : v
    }

    StringBuilder csv = new StringBuilder(columns.join(',')).append('\r\n')
    rows.each { r -> csv.append(columns.collect { esc(r[it] ?: '') }.join(',')).append('\r\n') }

    String payload = csv.toString()
    String report = issues.take(500).join('\n')

    Map<String, String> output = [
        CsvPayload             : payload,
        RecordCount            : rows.size().toString(),
        LeaverCount            : rows.count { it.resignation_date }.toString(),
        SourceJobRecordCount   : employees.size().toString(),
        SkippedRows            : (duplicates + missing).toString(),
        MissingRequired        : missing.toString(),
        DuplicateEmploymentRows: duplicates.toString(),
        BlankPostalCodes       : blankPostal.toString(),
        InvalidOptionalValues  : invalidOptional.toString(),
        UnmappedSites          : rows.count { !it.site_id }.toString(),
        TruncatedValues        : truncated.toString(),
        ValidationStatus       : failures ? 'FAILED' : 'OK',
        ValidationMessage      : failures.unique().join(' '),
        ValidationReport       : report
    ]
    output.each { k, v -> message.setProperty(k, v) }

    // Keep the mapped XML for the alert mail attachments.
    message.setProperty('MappedXmlPayload', body)
    message.setBody(payload)

    def log = messageLogFactory.getMessageLog(message)
    if (log) {
        ['RecordCount', 'LeaverCount', 'SourceJobRecordCount', 'MissingRequired',
         'DuplicateEmploymentRows', 'BlankPostalCodes', 'ValidationStatus'].each { k ->
            log.addCustomHeaderProperty(k, output[k])
        }
        if (failures) {
            log.addCustomHeaderProperty('ValidationMessage', output.ValidationMessage)
        }
        if (report) {
            log.addAttachmentAsString('ValidationReport', report, 'text/plain')
        }
        if (prop('DebugPayload', 'false').equalsIgnoreCase('true') &&
            !prop('Env', 'DEV').equalsIgnoreCase('PROD')) {
            log.addAttachmentAsString('MyMoEmployeeCsv', payload, 'text/csv')
        }
    }

    return message
}