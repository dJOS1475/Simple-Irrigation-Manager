/**
 * Simple Irrigation Manager - Parent App
 * Platform: Hubitat
 *
 * Version: 1.7.0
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
 *   v1.7.0 (2026-12-30) - First public release, renamed Simple Irrigation Manager. Both apps now share
 *                         a version, and hubs set to Fahrenheit get rain limits suggested in inches
 *   v1.2.0 (2026-12-22) - Added the reason for the last watering to the dashboard (needs zone app v1.6.0)
 *   v1.1.1 (2026-12-22) - The dashboard shows the actual error when a zone can't be read
 *   v1.1.0 (2026-12-22) - Added a dashboard of the forecast and all zones (needs zone app v1.4.0)
 *   v1.0.0 (2026-12-22) - Initial release
 */

import groovy.transform.Field

@Field static final String APP_VERSION = "1.7.0"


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
            if (tempDevice && tempAttribute) paragraph sourceStatus(temperatureForecast())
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

        section("<b>Notifications</b>") {
            input "notifyDevices", "capability.notification",
                title: "Phones / notification devices", required: false, multiple: true
            input "notifyWatered", "bool",
                title: "Notify when a zone finishes watering", defaultValue: true
            input "notifySkipped", "bool",
                title: "Notify when dry soil is not watered because of forecast rain", defaultValue: false
            paragraph "<small>Problems, such as a valve that does not close, are always sent.</small>"
            input "testNotification", "button", title: "Send a test notification"
        }

        section("<b>Other</b>") {
            input "enableDebug", "bool", title: "Enable debug logging", defaultValue: false
            paragraph "<small>Simple Irrigation Manager version ${APP_VERSION}</small>"
        }
    }
}

// ── Dashboard ────────────────────────────────────────────────────────────────

private String dashboard() {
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

    return "${activitySummary(rows)}<br>${forecastSummary()}<br><br>${table}"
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

private BigDecimal defaultHotTemperature() { location.temperatureScale == "F" ? 86.0 : 30.0 }

private String formatNumber(BigDecimal number) { number?.stripTrailingZeros()?.toPlainString() }

private BigDecimal toNumber(value) {
    String text = value?.toString()?.trim()
    return text?.isNumber() ? text.toBigDecimal() : null
}

private void logDebug(String msg) {
    if (enableDebug) log.debug "Simple Irrigation Manager: ${msg}"
}
