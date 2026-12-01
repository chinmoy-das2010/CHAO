import com.sap.gateway.ip.core.customdev.util.Message
import com.sap.it.api.ITApiFactory
import com.sap.it.api.mapping.ValueMappingApi
import groovy.util.XmlSlurper
import java.time.LocalDate
import java.math.RoundingMode

def Message processData(Message message) {

    def prop = { String name, String fallback ->
        def value = message.getProperty(name)
        value == null ? fallback : value.toString().trim()
    }

    LocalDate cutoff
    BigDecimal maxMissingPercent
    BigDecimal minRowRatio
    int lastCount

    try {
        cutoff = LocalDate.parse(prop('LeaverCutoff', ''))

        maxMissingPercent = new BigDecimal(
            prop('MaxMissingPercent', '5')
        )

        minRowRatio = new BigDecimal(
            prop('MinRowRatio', '0.80')
        )

        lastCount = prop('LastEmpCount', '0').toInteger()
    } catch (Exception ignored) {
        throw new IllegalStateException(
            '[TECHNICAL] Invalid mapping date or numeric parameters.'
        )
    }

    if (maxMissingPercent < 0 || maxMissingPercent > 100 ||
        minRowRatio <= 0 || minRowRatio > 1 || lastCount < 0) {

        throw new IllegalStateException(
            '[TECHNICAL] Mapping thresholds are outside allowed ranges.'
        )
    }

    boolean sendAddress = prop(
        'SendOptionalAddressFields', 'true'
    ).equalsIgnoreCase('true')

    boolean sendException = prop(
        'SendExceptionCode', 'true'
    ).equalsIgnoreCase('true')

    Set<String> terminated = prop(
        'TerminatedStatusCodes', 'T'
    ).split(',').collect { it.trim() }.findAll { it } as Set

    def vm = ITApiFactory.getService(
        ValueMappingApi.class, null
    )

    if (vm == null) {
        throw new IllegalStateException(
            '[TECHNICAL] Value Mapping service is unavailable.'
        )
    }

    def root

    try {
        root = new XmlSlurper(false, false).parse(
            message.getBody(java.io.Reader)
        )
    } catch (Exception ignored) {
        throw new IllegalStateException(
            '[TECHNICAL] Cannot parse SuccessFactors adapter XML.'
        )
    }

    // Expected structure:
    // <EmpJob>
    //   <EmpJob>employee/job record</EmpJob>
    //   <EmpJob>employee/job record</EmpJob>
    // </EmpJob>
    def jobs = root.children().findAll {
        it.name().toString() == 'EmpJob'
    }

    if (root.name().toString() != 'EmpJob') {
        throw new IllegalStateException(
            '[TECHNICAL] Unexpected SF XML root. Expected EmpJob.'
        )
    }

    List<String> columns = [
        'personal_number',
        'first_name',
        'last_name',
        'street_number',
        'postal_code',
        'city',
        'country',
        'site_id',
        'exception_code',
        'resignation_date'
    ]

    // Java's ISO country list supplies ISO-3 -> ISO-2 conversion.
    Map<String, String> countryMap = [:]

    Locale.getISOCountries().each { String iso2 ->
        try {
            String iso3 = new Locale('', iso2).getISO3Country()
            countryMap[iso3] = iso2
        } catch (Exception ignored) {
            // Ignore unavailable ISO entries.
        }
    }

    List<String> issues = []
    List<String> failures = []

    Map<String, List<Map>> grouped = new LinkedHashMap<>()

    int skipped = 0
    int missing = 0
    int unmappedSites = 0
    int duplicateEmploymentRows = 0
    int truncated = 0

    // Iterate through ALL returned employee/job records.
    jobs.each { job ->

        def employments = job.employmentNav.children().findAll {
            it.name().toString() == 'EmpEmployment'
        }

        if (employments.size() != 1) {
            failures << 'An SF job has missing or ambiguous employment data.'
            return
        }

        def emp = employments[0]

        String pn = emp.personIdExternal.text().trim()
        String userId = job.userId.text().trim()
        String contingent = emp.isContingentWorker.text().trim()

        if (contingent == 'true') {
            skipped++
            return
        }

        if (contingent != 'false') {
            failures << 'Contractor identification is missing or invalid.'
            issues << "Contractor flag unresolved for SF userId=${userId}"
            return
        }

        String status = job.emplStatusNav.children()
            .collect { it.externalCode.text().trim() }
            .findAll { it }
            .join('')

        String rawEnd = emp.endDate.text().trim()
        String endDate = ''

        if (rawEnd && !rawEnd.startsWith('9999')) {
            try {
                endDate = LocalDate.parse(
                    rawEnd.take(10)
                ).toString()
            } catch (Exception ignored) {
                failures << 'An employment resignation date is invalid.'
                issues << "Invalid endDate for SF userId=${userId}"
                return
            }
        }

        if (terminated.contains(status)) {

            if (!endDate) {
                failures << 'A terminated employee has no usable end date.'
                issues << "Missing leaver endDate for SF userId=${userId}"
                return
            }

            if (LocalDate.parse(endDate).isBefore(cutoff)) {
                skipped++
                return
            }
        }

        if (!pn || pn.length() > 100 ||
            pn.contains('\r') || pn.contains('\n')) {

            missing++
            issues << "Missing/invalid personal_number for SF userId=${userId}"
            return
        }

        if (!grouped.containsKey(pn)) {
            grouped[pn] = []
        }

        grouped[pn] << [
            job: job,
            emp: emp,
            endDate: endDate,
            primary: emp.isPrimary.text().trim() == 'true'
        ]
    }

    List<Map<String, String>> rows = []

    grouped.each { String pn, List<Map> candidates ->

        duplicateEmploymentRows += candidates.size() - 1

        Map selected

        if (candidates.size() == 1) {
            selected = candidates[0]
        } else {
            List<Map> primaries = candidates.findAll {
                it.primary
            }

            if (primaries.size() != 1) {
                failures << 'Concurrent employment selection is ambiguous.'
                issues << "Primary employment unresolved for personal_number=${pn}"
                return
            }

            selected = primaries[0]
        }

        def job = selected.job
        def emp = selected.emp

        def persons = emp.personNav.children().findAll {
            it.name().toString() == 'PerPerson'
        }

        if (persons.size() != 1) {
            failures << 'Person navigation is missing or ambiguous.'
            issues << "Person navigation unresolved for personal_number=${pn}"
            return
        }

        def person = persons[0]

        def personalRecords = person.personalInfoNav.children()
            .findAll {
                it.name().toString() == 'PerPersonal'
            }

        if (personalRecords.size() > 1) {
            failures << 'Multiple personal records require effective-date selection.'
            issues << "Personal record unresolved for personal_number=${pn}"
            return
        }

        def info = personalRecords.size() == 1 ?
            personalRecords[0] : null

        def homeAddresses = person.homeAddressNavDEFLT.children()
            .findAll {
                it.name().toString() == 'PerAddressDEFLT' &&
                it.addressType.text().trim() == 'home'
            }

        if (homeAddresses.size() > 1) {
            failures << 'Multiple home addresses require effective-date selection.'
            issues << "Home address unresolved for personal_number=${pn}"
            return
        }

        def addr = homeAddresses.size() == 1 ?
            homeAddresses[0] : null

        String zip = addr == null ? '' :
            addr.zipCode.text().replaceAll('\\s+', '')

        if (!(zip ==~ /[0-9]+/) || zip.length() > 100) {
            missing++
            issues << "Missing/invalid postal_code for personal_number=${pn}"
            return
        }

        String location = job.location.text().trim()
        String employeeClass = job.employeeClass.text().trim()

        String siteId = ''
        String exceptionCode = ''

        if (location) {
            siteId = vm.getMappedValue(
                'SFSF', 'Location', location,
                'MYMO', 'SiteId'
            ) ?: ''

            siteId = siteId.trim()

            if (!siteId) {
                unmappedSites++
                issues << "Unmapped location for personal_number=${pn}; main site default"
            }
        }

        if (sendException && employeeClass) {
            exceptionCode = vm.getMappedValue(
                'SFSF', 'EmployeeClass', employeeClass,
                'MYMO', 'ExceptionCode'
            ) ?: ''

            exceptionCode = exceptionCode.trim()
        }

        if (siteId && !(siteId ==~ /[0-9]+/)) {
            failures << 'A mapped site ID is not numeric.'
            issues << "Invalid site mapping for personal_number=${pn}"
            return
        }

        if (exceptionCode && !(exceptionCode ==~ /[0-9]+/)) {
            failures << 'A mapped exception code is not numeric.'
            issues << "Invalid exception mapping for personal_number=${pn}"
            return
        }

        String rawCountry = addr == null ? '' :
            addr.country.text().trim().toUpperCase(Locale.ROOT)

        String country = ''

        if (rawCountry.length() == 2 &&
            Locale.getISOCountries().contains(rawCountry)) {
            country = rawCountry
        } else if (countryMap.containsKey(rawCountry)) {
            country = countryMap[rawCountry]
        } else if (rawCountry) {
            issues << "Unknown country code for personal_number=${pn}; country blank"
        }

        String street = ''

        if (sendAddress && addr != null) {
            street = [
                addr.address1.text(),
                addr.address2.text()
            ].findAll { it?.trim() }.join(' ')
        }

        rows << [
            personal_number: pn,
            first_name: info == null ? '' : info.firstName.text(),
            last_name: info == null ? '' : info.lastName.text(),
            street_number: street,
            postal_code: zip,
            city: sendAddress && addr != null ? addr.city.text() : '',
            country: country,
            site_id: siteId,
            exception_code: sendException ? exceptionCode : '',
            resignation_date: selected.endDate.toString()
        ]
    }

    int totalForMissingCheck = rows.size() + missing

    BigDecimal missingPercent = totalForMissingCheck > 0 ?
        new BigDecimal(missing * 100).divide(
            new BigDecimal(totalForMissingCheck),
            2,
            RoundingMode.HALF_UP
        ) : BigDecimal.ZERO

    if (rows.isEmpty()) {
        failures << 'No valid employee rows remain.'
    }

    if (missingPercent > maxMissingPercent) {
        failures << (
            "Required-field rejection rate ${missingPercent}% " +
            "exceeds ${maxMissingPercent}%."
        ).toString()
    }

    if (lastCount > 0 &&
        new BigDecimal(rows.size()) <
        new BigDecimal(lastCount).multiply(minRowRatio)) {

        failures << (
            "Output count ${rows.size()} is below the configured " +
            "ratio of previous accepted count ${lastCount}."
        ).toString()
    }

    // Only non-identifier text fields are truncated.
    Set<String> descriptiveFields = [
        'first_name', 'last_name', 'street_number', 'city'
    ] as Set

    def escapeCsv = { String column, Object input ->

        String value = input == null ? '' : input.toString()

        if (column != 'personal_number') {
            value = value.replaceAll('[\\r\\n]+', ' ').trim()
        }

        if (value.length() > 100) {
            if (descriptiveFields.contains(column)) {
                value = value.substring(0, 100)
                truncated++
            } else {
                failures << "Field ${column} exceeds 100 characters."
            }
        }

        if (value.contains(',') || value.contains('"')) {
            return '"' + value.replace('"', '""') + '"'
        }

        return value
    }

    StringBuilder csv = new StringBuilder()
    csv.append(columns.join(',')).append('\r\n')

    rows.each { Map row ->
        csv.append(
            columns.collect { String column ->
                escapeCsv(column, row[column])
            }.join(',')
        ).append('\r\n')
    }

    String payload = csv.toString()
    int leaverCount = rows.count { it.resignation_date } as int

    String report = issues.take(500).join('\n')
    String validationMessage = failures.unique().join(' ')

    Map<String, String> outputs = [
        CsvPayload: payload,
        RecordCount: rows.size().toString(),
        LeaverCount: leaverCount.toString(),
        SourceJobRecordCount: jobs.size().toString(),
        SkippedRows: skipped.toString(),
        MissingRequired: missing.toString(),
        DuplicateEmploymentRows: duplicateEmploymentRows.toString(),
        UnmappedSites: unmappedSites.toString(),
        TruncatedValues: truncated.toString(),
        ValidationStatus: failures ? 'FAILED' : 'OK',
        ValidationMessage: validationMessage,
        ValidationReport: report
    ]

    outputs.each { String key, String value ->
        message.setProperty(key, value)
    }

    message.setBody(payload)

    def log = messageLogFactory.getMessageLog(message)

    if (log) {
        [
            'RecordCount',
            'LeaverCount',
            'SourceJobRecordCount',
            'SkippedRows',
            'MissingRequired',
            'DuplicateEmploymentRows',
            'UnmappedSites',
            'TruncatedValues',
            'ValidationStatus'
        ].each { String key ->
            log.addCustomHeaderProperty(key, outputs[key])
        }

        if (report) {
            log.addAttachmentAsString(
                'ValidationReport',
                report,
                'text/plain'
            )
        }

        boolean debugPayload = prop(
            'DebugPayload', 'false'
        ).equalsIgnoreCase('true')

        boolean production = prop(
            'Env', 'DEV'
        ).equalsIgnoreCase('PROD')

        if (debugPayload && !production) {
            log.addAttachmentAsString(
                'MyMoEmployeeCsv',
                payload,
                'text/csv'
            )
        }
    }

    return message
}