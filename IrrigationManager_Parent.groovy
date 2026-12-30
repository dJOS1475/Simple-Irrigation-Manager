/**
 * Simple Irrigation Manager - Parent App
 * Platform: Hubitat
 *
 * Version: 1.8.0
 * Author:  Derek Osborn
 * Date:    2026-12-30
 *
 * Licensed under the Apache License, Version 2.0. See
 * https://github.com/dJOS1475/Simple-Irrigation-Manager/blob/main/LICENSE
 *
 * Holds the settings every zone shares (weather sources, limits, notifications) and
 * decides whose turn it is to water. Each valve has its own zone child app
 * (IrrigationManager_Zone_Child.groovy).
 *
 * Any weather driver can be used: choose the device, then the attribute to read.
 *
 * Install this file and the child file under Apps Code, then add
 * "Simple Irrigation Manager" from Apps > Add User App.
 *
 * Changelog:
 *   v1.8.0 (2026-12-30) - Added an optional winter shutdown and freeze protection, a hemisphere setting,
 *                         and imperial units on hubs set to Fahrenheit
 *   v1.7.0 (2026-12-30) - First public release, renamed Simple Irrigation Manager. Both apps now share
 *                         a version, and hubs set to Fahrenheit get rain limits suggested in inches
 *   v1.2.0 (2026-12-22) - Added the reason for the last watering to the dashboard (needs zone app v1.6.0)
 *   v1.1.1 (2026-12-22) - The dashboard shows the actual error when a zone can't be read
 *   v1.1.0 (2026-12-22) - Added a dashboard of the forecast and all zones (needs zone app v1.4.0)
 *   v1.0.0 (2026-12-22) - Initial release
 */

import groovy.transform.Field

@Field static final String APP_VERSION = "1.8.0"

@Field static final Map MONTHS = ["1": "January", "2": "February", "3": "March", "4": "April", "5": "May", "6": "June", "7": "July",
                                  "8": "August", "9": "September", "10": "October", "11": "November", "12": "December"]
@Field static final List DAYS_IN_MONTH = [31, 29, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31]

// Suggested shutdowns, as [stop month, stop day, restart month, restart day]
@Field static final Map WINTER_DATES = [north: [10, 15, 5, 1], south: [6, 1, 9, 1]]

@Field static final long OUTDOOR_MAX_AGE = 6 * 3600000L
@Field static final long FREEZE_REMINDER_GAP = 60 * 86400000L

definition(
    name:           "Simple Irrigation Manager",
    namespace:      "dJOS",
    author:         "Derek Osborn",
    description:    "Waters each zone when the soil is dry, skips when rain is forecast, and tops up before very hot days.",
    category:       "Convenience",
    iconUrl:        "",
    iconX2Url:      "",
    importUrl:      "https://raw.githubusercontent.com/dJOS1475/Simple-Irrigation-Manager/refs/heads/main/IrrigationManager_Parent.groovy",
    singleInstance: true,
    singleThreaded: true
)

preferences {
    page(name: "mainPage")
    page(name: "winterPage")
}

// ── Settings page ────────────────────────────────────────────────────────────

def mainPage() {
    dynamicPage(name: "mainPage", title: "Simple Irrigation Manager", install: true, uninstall: true) {
        if (app.getInstallationState() != "COMPLETE") {
            section {
                paragraph "Press <b>Done</b> to finish installing, then open this app again to add your zones."
            }
            return
        }

        if (getChildApps()) {
            section("<b>Dashboard</b>") {
                paragraph dashboard()
                input "refreshDashboard", "button", title: "Refresh"
            }
        }

        section("<b>Zones</b>") {
            app(name:      "zoneApps",
                appName:   "Simple Irrigation Manager - Zone",
                namespace: "dJOS",
                title:     "Add a zone",
                multiple:  true)
            input "oneAtATime", "bool",
                title: "Water one zone at a time (others wait their turn)", defaultValue: true
        }

        section("<b>Forecast Temperature</b>") {
            input "tempDevice", "capability.*",
                title: "Weather device", required: false, multiple: false, submitOnChange: true
            if (tempDevice) {
                input "tempAttribute", "enum",
                    title: "Attribute with today's forecast maximum",
                    options: numericAttributes(tempDevice), required: false, submitOnChange: true
                input "tempUpdatedAttribute", "enum",
                    title: "Attribute that changes on every weather update (optional)",
                    description: "For example last_poll_Forecast",
                    options: allAttributes(tempDevice), required: false, submitOnChange: true
            }
            input "hotTemperature", "decimal",
                title: "Very hot day: forecast is at or above (°${location.temperatureScale})",
                required: true, defaultValue: defaultHotTemperature()
            if (tempDevice && tempAttribute) paragraph sourceStatus(temperatureForecast()) + scaleWarning(temperatureForecast())
        }

        section("<b>Forecast Rain</b>") {
            input "rainDevice", "capability.*",
                title: "Weather device", required: false, multiple: false, submitOnChange: true
            if (rainDevice) {
                input "rainAttribute", "enum",
                    title: "Attribute with today's forecast rain",
                    options: numericAttributes(rainDevice), required: false, submitOnChange: true
                input "rainUpdatedAttribute", "enum",
                    title: "Attribute that changes on every weather update (optional)",
                    description: "For example last_poll_Forecast",
                    options: allAttributes(rainDevice), required: false, submitOnChange: true
            }
            String unit = rainUnitText()
            input "rainLimit", "decimal",
                title: "Skip watering when forecast rain is at or above${unit}",
                required: true, defaultValue: defaultRainLimit()
            input "hotRainLimit", "decimal",
                title: "On very hot days, skip when forecast rain is at or above${unit}",
                required: true, defaultValue: defaultHotRainLimit()
            if (rainDevice && rainAttribute) {
                paragraph sourceStatus(rainForecast())
                String warning = rainUnitWarning()
                if (warning) paragraph warning
            }
        }

        section("<b>Location and Winter</b>") {
            input "hemisphere", "enum",
                title: "Hemisphere", options: [north: "Northern", south: "Southern"],
                required: false, defaultValue: hubHemisphere(), submitOnChange: true
            href name: "winterLink", page: "winterPage",
                title: "Winter shutdown and freeze protection (optional)", description: winterSummary()
        }

        section("<b>Notifications</b>") {
            input "notifyDevices", "capability.notification",
                title: "Phones / notification devices", required: false, multiple: true
            input "notifyWatered", "bool",
                title: "Notify when a zone finishes watering", defaultValue: true
            input "notifySkipped", "bool",
                title: "Notify when dry soil is not watered because of forecast rain or cold", defaultValue: false
            paragraph "<small>Problems, such as a valve that does not close, are always sent.</small>"
            input "testNotification", "button", title: "Send a test notification"
        }

        section("<b>Other</b>") {
            input "enableDebug", "bool", title: "Enable debug logging", defaultValue: false
            paragraph "<small>Simple Irrigation Manager version ${APP_VERSION}</small>"
        }
    }
}

def winterPage() {
    dynamicPage(name: "winterPage", title: "Winter Shutdown and Freeze Protection", nextPage: "mainPage", install: false, uninstall: false) {
        section {
            paragraph "Only needed where it freezes. These settings stop the app from watering. They <b>do not protect pipes that " +
                      "have water in them</b>, so still shut off and drain your system before winter if your area needs it."
        }

        section("<b>Winter Shutdown</b>") {
            input "winterMode", "enum",
                title: "Stop automatic watering in every zone",
                options: [off: "Off", on: "On now, until I turn it off", dates: "By date, every year"],
                required: false, defaultValue: "off", submitOnChange: true
            if (winterMode == "dates") {
                List suggested = WINTER_DATES[hemisphere]
                input "winterStartMonth", "enum", title: "Stop watering: month", options: MONTHS,
                    required: true, defaultValue: suggested?.getAt(0)?.toString(), submitOnChange: true, width: 6
                input "winterStartDay", "number", title: "Day", range: "1..31",
                    required: true, defaultValue: suggested?.getAt(1), submitOnChange: true, width: 6
                input "winterEndMonth", "enum", title: "Start watering again: month", options: MONTHS,
                    required: true, defaultValue: suggested?.getAt(2)?.toString(), submitOnChange: true, width: 6
                input "winterEndDay", "number", title: "Day", range: "1..31",
                    required: true, defaultValue: suggested?.getAt(3), submitOnChange: true, width: 6
                if (!suggested) paragraph "Choose your hemisphere on the main page first to get suggested dates."
                String problem = winterDateProblem()
                paragraph problem ? "⚠️ ${problem}" : "Not watering from <b>${dayText(winterStartMonth, winterStartDay)}</b> until " +
                    "<b>${dayText(winterEndMonth, winterEndDay)}</b>. Set these to suit the frosts in your area."
            }
            paragraph "<small>Water now still works during a shutdown, so you can open valves to drain the pipes.</small>"
        }

        section("<b>Freeze Protection</b>") {
            input "freezeEnabled", "bool",
                title: "Don't water on freezing days, at any time of year", defaultValue: false, submitOnChange: true
            if (freezeEnabled) {
                input "freezeLimit", "decimal",
                    title: "Don't water at or below (°${location.temperatureScale})",
                    description: "Suggested: ${defaultFreezeLimit()}", required: true, defaultValue: defaultFreezeLimit()
                input "lowDevice", "capability.*",
                    title: "Weather device", required: false, multiple: false, submitOnChange: true
                if (lowDevice) {
                    input "lowAttribute", "enum",
                        title: "Attribute with today's forecast minimum",
                        options: numericAttributes(lowDevice), required: false, submitOnChange: true
                    input "lowUpdatedAttribute", "enum",
                        title: "Attribute that changes on every weather update (optional)",
                        options: allAttributes(lowDevice), required: false, submitOnChange: true
                    if (lowAttribute) paragraph sourceStatus(minimumForecast()) + scaleWarning(minimumForecast())
                }
                input "outdoorSensor", "capability.temperatureMeasurement",
                    title: "Outdoor temperature sensor (optional, also stops watering if it gets too cold partway through)",
                    required: false, multiple: false, submitOnChange: true
                if (!lowAttribute && !outdoorSensor) {
                    paragraph "⚠️ Choose a forecast minimum or an outdoor sensor. Without a temperature, zones will skip watering and alert you."
                }
            }
        }
    }
}

private String winterSummary() {
    List parts = []
    if (winterMode == "on") parts << "Winter shutdown is on"
    else if (winterMode == "dates") {
        parts << (winterDateProblem() ? "Winter shutdown dates need attention" :
            "Shutdown from ${dayText(winterStartMonth, winterStartDay)} until ${dayText(winterEndMonth, winterEndDay)}")
    }
    if (freezeEnabled) parts << "Freeze protection at ${formatNumber(freezeLimitSetting())} °${location.temperatureScale}"
    return parts ? parts.join(". ") : "Not in use"
}

private String scaleWarning(Map source) {
    String other = location.temperatureScale == "F" ? "C" : "F"
    if (!source.unit.trim().endsWith(other)) return ""
    return "<br>⚠️ This attribute is in °${other}, but your hub uses °${location.temperatureScale}. Change the weather driver to match."
}

// ── Winter and freezing ──────────────────────────────────────────────────────

/** Only a starting point for the hemisphere setting. Null if the hub has no location. */
private String hubHemisphere() {
    BigDecimal latitude = toNumber(location.latitude)
    return latitude ? (latitude < 0 ? "south" : "north") : null
}

private String dayText(month, day) { "${day} ${MONTHS[month?.toString()]}" }

private String winterDateProblem() {
    if (!winterStartMonth || !winterStartDay || !winterEndMonth || !winterEndDay) return "Choose both dates. Until then there is no shutdown."
    if ((winterStartDay as int) > DAYS_IN_MONTH[(winterStartMonth as int) - 1] || (winterEndDay as int) > DAYS_IN_MONTH[(winterEndMonth as int) - 1]) {
        return "One of these dates doesn't exist. Until it is fixed there is no shutdown."
    }
    if (winterStartMonth == winterEndMonth && (winterStartDay as int) == (winterEndDay as int)) return "Both dates are the same, so there is no shutdown."
    return null
}

private boolean winterShutdown() {
    if (winterMode == "on") return true
    if (winterMode != "dates" || winterDateProblem()) return false
    int start = (winterStartMonth as int) * 100 + (winterStartDay as int)
    int end   = (winterEndMonth as int) * 100 + (winterEndDay as int)
    int today = new Date(now()).format("MMdd", location.timeZone) as int
    // A northern winter runs over New Year, so its start is later in the year than its end.
    return start < end ? (today >= start && today < end) : (today >= start || today < end)
}

/** Whether every zone must hold off watering, and why. Zones ask this before anything else. */
Map wateringHold() {
    if (winterShutdown()) {
        String until = winterMode == "on" ? "is on" : "until ${dayText(winterEndMonth, winterEndDay)}"
        return [held: true, winter: true, alert: false, text: "winter shutdown ${until}".toString()]
    }
    if (!freezeEnabled) return [held: false]

    Map low = minimumForecast()
    Map outdoor = outdoorTemperature()
    BigDecimal limit = freezeLimitSetting()
    if (outdoor.usable && outdoor.value <= limit) return [held: true, winter: false, alert: false, text: "too cold, it is ${temperatureText(outdoor)} outside".toString()]
    if (low.usable && low.value <= limit)         return [held: true, winter: false, alert: false, text: "too cold, the forecast minimum is ${temperatureText(low)}".toString()]
    if (!outdoor.usable && !low.usable) {
        return [held: true, winter: false, alert: true, text: "freeze protection is on but has no up to date temperature"]
    }
    return [held: false]
}

Map minimumForecast() { readForecast(lowDevice, lowAttribute, lowUpdatedAttribute) }

private Map outdoorTemperature() {
    def current      = outdoorSensor?.currentState("temperature", true)
    BigDecimal value = toNumber(current?.value)
    Date heard       = outdoorSensor?.getLastActivity()
    return [value: value, unit: " °${location.temperatureScale}".toString(),
            usable: value != null && heard != null && now() - heard.time <= OUTDOOR_MAX_AGE]
}

private String temperatureText(Map source) { "${formatNumber(source.value)}${source.unit}" }

private BigDecimal freezeLimitSetting() { freezeLimit != null ? freezeLimit as BigDecimal : defaultFreezeLimit() }

// Slightly above freezing, because the ground can freeze before the air does.
private BigDecimal defaultFreezeLimit() { location.temperatureScale == "F" ? 37.0 : 3.0 }

/** Stops watering partway through if it gets too cold. Cycles started manually carry on. */
def outdoorHandler(evt) {
    Map hold = wateringHold()
    if (!hold.held || hold.winter || hold.alert) return
    getChildApps().findAll { it.isWatering() }.each { it.stopForCold() }
}

/** Runs each morning to send seasonal reminders. */
def winterCheck() {
    boolean active = winterShutdown()
    if (active && !state.winterActive) {
        sendMessage("Irrigation winter shutdown has started, until ${dayText(winterEndMonth, winterEndDay)}. If your area freezes, shut off the water and drain the system.".toString())
    } else if (!active && state.winterActive) {
        sendMessage("Irrigation winter shutdown has ended. Turn the water back on and check each zone for leaks before its next watering.")
    }
    state.winterActive = active

    Map low = minimumForecast()
    BigDecimal freezing = location.temperatureScale == "F" ? 32.0 : 0.0
    if (!active && freezeEnabled && low.usable && low.value <= freezing && now() - ((state.freezeReminder ?: 0L) as long) > FREEZE_REMINDER_GAP) {
        state.freezeReminder = now()
        sendMessage("A freezing minimum of ${temperatureText(low)} is forecast today. If your irrigation could freeze, shut off the water and drain it.".toString())
    }
}

// ── Dashboard ────────────────────────────────────────────────────────────────

private String dashboard() {
    Map hold       = wateringHold()
    boolean winter = hold.winter
    List rows = getChildApps().collect { zone ->
        String problem = "the zone app returned nothing. Its code may be out of date"
        Map row = null
        try {
            row = zone.dashboardRow()
        } catch (Exception e) {
            problem = e.toString()
        }
        if (row == null) {
            log.warn "Simple Irrigation Manager: could not read zone ${zone.label}: ${problem}"
            row = [name: zone.label ?: "New zone", phase: "unknown",
                   status: "⚠️ Could not read this zone: ${problem.take(200).replace('<', '&lt;')}"]
        }
        if (winter && row.phase == "idle") row += [status: "Winter shutdown", next: "After winter shutdown"]
        row + [id: zone.id]
    }.sort(false) { it.name.toString().toLowerCase() }

    String cell = "padding:6px 14px 6px 0;text-align:left;vertical-align:top"
    String table = "<div style='overflow-x:auto;overflow-y:hidden'><table style='width:100%;min-width:850px;border-collapse:separate;border-spacing:0'><tr>" +
        ["Zone", "Status", "Soil", "Waters at", "Last watered", "Reason", "Next watering"].collect {
            "<th style='${cell};border-bottom:2px solid #999'>${it}</th>"
        }.join("") + "</tr>" +
        rows.collect { row ->
            String link = "<a href='/installedapp/configure/${row.id}'>${row.name}</a>"
            "<tr style='${rowColour(row.phase)}'>" +
            [link, row.status, row.soil, row.dryLimit, row.lastWatered, row.reason, row.next].collect {
                "<td style='${cell};border-bottom:1px solid #ccc'>${it ?: '-'}</td>"
            }.join("") + "</tr>"
        }.join("") + "</table></div>"

    String notice = hold.held ? "❄️ <b>Not watering automatically: ${hold.text}</b><br>" : ""
    return "${notice}${activitySummary(rows)}<br>${forecastSummary()}<br><br>${table}"
}

private String rowColour(phase) {
    if (phase in ["watering", "closing"]) return "background:rgba(33,150,243,0.15)"
    if (phase in ["fault", "unknown"])    return "background:rgba(244,67,54,0.15)"
    return ""
}

private String activitySummary(List rows) {
    List parts = []
    List watering = rows.findAll { it.phase in ["watering", "closing"] }
    int  waiting  = rows.count { it.phase == "queued" }
    int  problems = rows.count { it.phase in ["fault", "unknown"] }
    parts << (watering ? "<b>Now watering:</b> ${watering*.name.join(', ')}" : "<b>Nothing is watering</b>")
    if (waiting)  parts << "${waiting} waiting"
    if (problems) parts << "⚠️ ${problems} need${problems == 1 ? 's' : ''} attention"
    return parts.join(", ")
}

private String forecastSummary() {
    Map temperature = temperatureForecast()
    Map rain        = rainForecast()
    boolean hotDay  = temperature.usable && temperature.value >= hotTemperatureSetting()

    String text = "<b>Today:</b> maximum ${forecastText(temperature)}${hotDay ? ' (very hot day)' : ''}, rain ${forecastText(rain)}"
    if (rain.usable) {
        BigDecimal limit = hotDay ? hotRainLimitSetting() : rainLimitSetting()
        text += rain.value >= limit ? " (enough to skip watering)" : " (not enough to skip, limit ${formatNumber(limit)}${rain.unit})"
    }
    if (freezeEnabled && minimumForecast().configured) text += ", minimum ${forecastText(minimumForecast())}"
    Date updated = [temperature.updated, rain.updated].findAll { it }.min()
    if (updated) text += "<br><small>Forecast updated ${updated.format('EEE d MMM yyyy, h:mm a', location.timeZone)}</small>"
    return text
}

private String forecastText(Map source) {
    if (!source.configured)   return "not set up"
    if (source.value == null) return "⚠️ no reading"
    return "${formatNumber(source.value)}${source.unit}${source.usable ? '' : ' ⚠️ out of date, ignored'}"
}

private String sourceStatus(Map source) {
    if (source.value == null) return "⚠️ No reading from <b>${source.attribute}</b>. Check it is turned on in the weather driver."
    String text = "Current value: <b>${source.value}${source.unit}</b>"
    if (source.updated == null && !source.checked) {
        return text + "<br>⚠️ Without an update attribute, an old forecast can't be detected."
    }
    return text + (source.usable ? "<br>Updated today" : "<br>⚠️ Not updated since midnight, so zones will ignore it")
}

private String rainUnit() {
    if (!rainDevice || !rainAttribute) return ""
    return (rainDevice.currentState(rainAttribute, true)?.unit ?: "").toString()
}

private String rainUnitText() { rainUnit() ? " (${rainUnit()})" : "" }

private String rainUnitWarning() {
    String unit     = rainUnit()
    String previous = state.rainUnit
    if (previous && unit && previous != unit) {
        return "⚠️ This attribute reports <b>${unit}</b>, but the limits were set for <b>${previous}</b>. " +
               "Check both limits, and any set in a zone, before pressing Done."
    }
    if (unit != defaultRainUnit()) {
        return "⚠️ The suggested limits of ${defaultRainLimit()} and ${defaultHotRainLimit()} are in ${defaultRainUnit()}, " +
               "and this attribute reports ${unit ? "<b>${unit}</b>" : 'no unit'}. Check they suit it."
    }
    return null
}

// ── Attribute lists ──────────────────────────────────────────────────────────

/** Numeric attributes, labelled with their current value: "forecastHigh (39 °C)". */
private Map numericAttributes(device) {
    return attributeOptions(device) { attribute, value ->
        toNumber(value) != null || (value == null && attribute.dataType?.toString() == "NUMBER")
    }
}

/** Attributes with a short, plain value. Leaves out HTML tiles and long text. */
private Map allAttributes(device) {
    return attributeOptions(device) { attribute, value ->
        value != null && value.toString().length() <= 60 && !value.toString().contains("<")
    }
}

private Map attributeOptions(device, Closure wanted) {
    Map options = [:]
    device.supportedAttributes.sort(false) { it.name.toLowerCase() }.each { attribute ->
        def current = device.currentState(attribute.name, true)
        def value   = current?.value
        if (wanted(attribute, value)) {
            String unit = current?.unit ? " ${current.unit}" : ""
            options[attribute.name] = "${attribute.name} (${value != null ? "${value}${unit}" : 'no value'})".toString()
        }
    }
    return options
}

// ── Lifecycle ────────────────────────────────────────────────────────────────

def installed() {
    log.info "Simple Irrigation Manager installed"
    initialize()
}

def updated() {
    log.info "Simple Irrigation Manager updated"
    unsubscribe()
    unschedule()
    initialize()
}

def initialize() {
    if (rainUnit()) state.rainUnit = rainUnit()
    subscribe(location, "systemStart", "systemStartHandler")
    if (freezeEnabled && outdoorSensor) subscribe(outdoorSensor, "temperature", "outdoorHandler")
    // Reminders are for changes that happen by date, not for changes just made here.
    state.winterActive = winterShutdown()
    if (winterMode == "dates" || freezeEnabled) schedule("0 0 9 * * ?", "winterCheck")
    zoneQueueChanged()
}

def systemStartHandler(evt) {
    // Zones recover first (30 seconds after a restart), then anything waiting can start.
    runIn(60, "runQueue")
}

// ── Services for the zones ───────────────────────────────────────────────────

Map temperatureForecast() { readForecast(tempDevice, tempAttribute, tempUpdatedAttribute) }

Map rainForecast() { readForecast(rainDevice, rainAttribute, rainUpdatedAttribute) }

BigDecimal hotTemperatureSetting() {
    hotTemperature != null ? hotTemperature as BigDecimal : defaultHotTemperature()
}

BigDecimal rainLimitSetting() { rainLimit != null ? rainLimit as BigDecimal : defaultRainLimit() }

BigDecimal hotRainLimitSetting() { hotRainLimit != null ? hotRainLimit as BigDecimal : defaultHotRainLimit() }

/**
 * usable is false when there is no reading, or when it is known to be from before today.
 * The time comes from the last change of the update attribute, so its format doesn't matter.
 */
private Map readForecast(device, String attribute, String updatedAttribute) {
    Map result = [attribute: attribute, value: null, unit: "", updated: null,
                  checked: updatedAttribute as boolean, configured: (device && attribute) as boolean, usable: false]
    if (!result.configured) return result

    def current   = device.currentState(attribute, true)
    result.value  = toNumber(current?.value)
    result.unit   = current?.unit ? " ${current.unit}".toString() : ""
    if (updatedAttribute) result.updated = device.currentState(updatedAttribute, true)?.date

    boolean fresh = !updatedAttribute || (result.updated && result.updated >= startOfToday())
    result.usable = result.value != null && fresh
    return result
}

private Date startOfToday() { timeToday("00:00", location.timeZone) }

void sendWatered(String msg) {
    if (notifyWatered != false) sendMessage(msg)
}

void sendSkipped(String msg) {
    if (notifySkipped) sendMessage(msg)
}

void sendAlert(String msg) {
    log.warn "Simple Irrigation Manager: ${msg}"
    sendMessage("⚠️ ${msg}".toString())
}

private void sendMessage(String msg) {
    notifyDevices?.each { dev ->
        try {
            dev.deviceNotification(msg)
        } catch (Exception e) {
            log.warn "Simple Irrigation Manager: could not notify ${dev.displayName}: ${e.message}"
        }
    }
}

// ── Queue ────────────────────────────────────────────────────────────────────
// Each zone keeps its own place in the queue, so there is no shared list to get out of step.

/** Called by a zone when it wants to water or has finished. */
void zoneQueueChanged() {
    runIn(1, "runQueue")
}

def runQueue() {
    List zones  = getChildApps()
    List queued = zones.findAll { it.isQueued() }.sort(false) { it.queuedAt() }
    if (!queued) return

    boolean single = oneAtATime != false
    if (single && zones.any { it.isWatering() }) {
        logDebug "${queued.size()} zone(s) waiting"
        return
    }
    for (zone in queued) {
        Map hold = wateringHold()
        if (hold.held && !zone.isManual()) {
            zone.cancelQueued(hold.text)
            continue
        }
        boolean started = zone.beginCycle()
        if (single && started) break
    }
}

// ── Helpers ──────────────────────────────────────────────────────────────────

def appButtonHandler(String button) {
    if (button == "testNotification") sendMessage("Test: Simple Irrigation Manager notifications are working")
}

// Hubs set to Fahrenheit are assumed to measure rain in inches.
private String defaultRainUnit() { location.temperatureScale == "F" ? "in" : "mm" }

private BigDecimal defaultRainLimit() { location.temperatureScale == "F" ? 0.2 : 5.0 }

private BigDecimal defaultHotRainLimit() { location.temperatureScale == "F" ? 0.4 : 10.0 }

private BigDecimal defaultHotTemperature() { location.temperatureScale == "F" ? 90.0 : 30.0 }

private String formatNumber(BigDecimal number) { number?.stripTrailingZeros()?.toPlainString() }

private BigDecimal toNumber(value) {
    String text = value?.toString()?.trim()
    return text?.isNumber() ? text.toBigDecimal() : null
}

private void logDebug(String msg) {
    if (enableDebug) log.debug "Simple Irrigation Manager: ${msg}"
}
