/**
 * Simple Irrigation Manager - Zone Child App
 * Platform: Hubitat
 *
 * Version: 1.8.0
 * Author:  Derek Osborn
 * Date:    2026-12-30
 *
 * Licensed under the Apache License, Version 2.0. See
 * https://github.com/dJOS1475/Simple-Irrigation-Manager/blob/main/LICENSE
 *
 * Controls one irrigation valve. Once a day it checks the soil and the forecast, then
 * waters or skips.
 *
 * How it decides:
 *   0. Winter shutdown, or too cold (set in the parent)    -> skip
 *   1. No recent soil reading                             -> skip and send an alert
 *   2. Soil is not dry, and it is not a hot day top-up    -> skip
 *   3. Forecast rain is at or above the limit             -> skip
 *   4. Otherwise water. If the soil is dry on a hot day, the longer duration is used.
 *   A missing or old forecast is ignored, leaving the decision to the soil alone.
 *
 * Phases:  idle -> queued -> watering -> closing -> idle
 *          closing -> fault if the valve does not report closed. It keeps trying to close.
 *
 * Changelog:
 *   v1.8.0 (2026-12-30) - Follows the parent's winter shutdown and freeze protection, and uses imperial
 *                         units on hubs set to Fahrenheit
 *   v1.7.0 (2026-12-30) - First public release, renamed Simple Irrigation Manager - Zone
 *   v1.6.0 (2026-12-22) - Supplies the reason for the parent's dashboard, and capitalises status values
 *   v1.5.3 (2026-12-22) - Status panel uses the new wording for past waterings, with wider labels
 *   v1.5.2 (2026-12-22) - Reworded "started by hand" to "started manually"
 *   v1.5.1 (2026-12-22) - Clearer status just after pressing Water now or Stop
 *   v1.5.0 (2026-12-22) - Checks every 5 minutes for an overdue valve, and shows when watering started
 *   v1.4.2 (2026-12-22) - Status panel uses two columns on wide screens
 *   v1.4.1 (2026-12-22) - Shows the app version at the bottom of the page
 *   v1.4.0 (2026-12-22) - Supplies the new dashboard in the parent app (needs parent v1.1.0)
 *   v1.3.0 (2026-12-22) - Added a projected next watering, learned from how fast the soil dries
 *   v1.2.0 (2026-12-22) - Added watering types with recommended times
 *   v1.1.0 (2026-12-22) - Added a status panel with the readings, limits and last watering
 *   v1.0.0 (2026-12-22) - Initial release
 */

import groovy.transform.Field

@Field static final String APP_VERSION = "1.8.0"

@Field static final String IDLE     = "idle"
@Field static final String QUEUED   = "queued"
@Field static final String WATERING = "watering"
@Field static final String CLOSING  = "closing"
@Field static final String FAULT    = "fault"

@Field static final int OPEN_ATTEMPTS  = 3
@Field static final int CLOSE_ATTEMPTS = 5
@Field static final int HISTORY_SIZE   = 14

@Field static final long HOUR = 3600000L
@Field static final long DAY  = 86400000L

@Field static final Map WATERING_TYPES = [
    dripline: "Dripline (drippers built into the pipe)",
    drippers: "Individual drippers at each plant",
    rotors:   "Rotating sprinklers",
    sprays:   "Fixed spray heads",
    other:    "Other or not sure"
]

// Typical delivery rates. Metric: mm per hour, or litres per hour per plant for individual drippers.
// Imperial: inches per hour, or gallons per hour per plant.
@Field static final Map METRIC_RATES   = [drippers: 4.0, rotors: 12.0, sprays: 40.0]
@Field static final Map IMPERIAL_RATES = [drippers: 1.0, rotors: 0.5, sprays: 1.5]

// Typical dripline: dripper flow, distance between drippers, distance between rows.
@Field static final List METRIC_DRIPLINE   = [2.0, 30.0, 50.0]
@Field static final List IMPERIAL_DRIPLINE = [0.5, 12.0, 18.0]

definition(
    name:           "Simple Irrigation Manager - Zone",
    namespace:      "dJOS",
    author:         "Derek Osborn",
    description:    "Waters one zone when it needs it.",
    category:       "Convenience",
    parent:         "dJOS:Simple Irrigation Manager",
    iconUrl:        "",
    iconX2Url:      "",
    importUrl:      "https://raw.githubusercontent.com/dJOS1475/Simple-Irrigation-Manager/refs/heads/main/IrrigationManager_Zone_Child.groovy",
    singleThreaded: true
)

preferences {
    page(name: "mainPage")
}

// ── Settings page ────────────────────────────────────────────────────────────

def mainPage() {
    dynamicPage(name: "mainPage", title: "Irrigation Zone", install: true, uninstall: true) {

        if (app.getInstallationState() == "COMPLETE" && valve && soilSensor) {
            section("<b>Status</b>") {
                paragraph statusPanel()
                input "refreshStatus", "button", title: "Refresh"
                Map hold = parent.wateringHold()
                if (hold?.held && phase() == IDLE) {
                    paragraph "❄️ <b>Not watering automatically: ${hold.text}.</b> Water now still works, for draining or testing. " +
                              "Don't use it if pipes could be frozen."
                }
                if (phase() == IDLE) {
                    input "waterNow", "button", title: "Water now (${normalDuration()} min)"
                } else {
                    input "stopNow", "button", title: "Stop"
                }
            }
        }

        section("<b>Zone</b>") {
            if (valve && phase() in [QUEUED, WATERING, CLOSING]) {
                paragraph "Valve: <b>${valve.displayName}</b> (can't be changed while in use)"
            } else {
                input "valve", "capability.valve",
                    title: "Valve", required: true, multiple: false, submitOnChange: true
            }
            input "zoneName", "text",
                title: "Zone name (blank = use the valve name)",
                description: valve?.displayName ?: "", required: false
            input "soilSensor", "capability.relativeHumidityMeasurement",
                title: "Soil moisture sensor", required: true, multiple: false, submitOnChange: true
            input "startTime", "time", title: "Check and water at", required: true, defaultValue: "03:30"
        }

        section("<b>Watering Type</b>") {
            input "wateringType", "enum",
                title: "How does this zone water?", options: WATERING_TYPES, required: false, submitOnChange: true
            if (wateringType == "dripline") {
                input "dripperFlow", "decimal",
                    title: "Flow of each dripper (${imperial() ? 'gallons' : 'litres'} per hour)", required: false, defaultValue: typicalDripline()[0], submitOnChange: true
                input "dripperSpacing", "decimal",
                    title: "Distance between drippers along the pipe (${imperial() ? 'inches' : 'cm'})", required: false, defaultValue: typicalDripline()[1], submitOnChange: true
                input "rowSpacing", "decimal",
                    title: "Distance between rows of pipe (${imperial() ? 'inches' : 'cm'})", required: false, defaultValue: typicalDripline()[2], submitOnChange: true
            } else if (wateringType == "drippers") {
                input "plantFlow", "decimal",
                    title: "Total flow at each plant (${imperial() ? 'gallons' : 'litres'} per hour)", required: false,
                    description: "Typical: ${typicalRate()}", submitOnChange: true
            } else if (wateringType) {
                input "measuredRate", "decimal",
                    title: "Measured rate, if you know it (${imperial() ? 'inches' : 'mm'} per hour)", required: false,
                    description: typicalRate() ? "Typical: ${typicalRate()}" : "", submitOnChange: true
            }
            if (wateringType) {
                paragraph recommendationText()
                if (recommendation()) input "useRecommended", "button", title: "Use the recommended times"
            }
        }

        section("<b>Normal Watering</b>") {
            input "dryLimit", "decimal",
                title: "Water when soil moisture is at or below (%)", required: true, defaultValue: 35
            input "normalMinutes", "number",
                title: "Minutes to water", required: true, defaultValue: 120, range: "1..480", submitOnChange: true
        }

        section("<b>Hot Day Watering</b>") {
            input "hotEnabled", "bool",
                title: "Top up on the morning of a very hot day", defaultValue: true, submitOnChange: true
            if (hotEnabled != false) {
                input "hotSoilLimit", "decimal",
                    title: "Only when soil moisture is below (%)", required: true, defaultValue: 60
                input "hotMinutes", "number",
                    title: "Minutes to water", required: true, defaultValue: 60, range: "1..480", submitOnChange: true
            }
        }

        section("<b>Limits for This Zone</b>") {
            input "ignoreRain", "bool",
                title: "Ignore forecast rain (for example pots under cover)", defaultValue: false, submitOnChange: true
            paragraph "<small>Leave these blank to use the shared limits.</small>"
            if (!ignoreRain) {
                input "zoneRainLimit", "decimal",
                    title: "Skip when forecast rain is at or above", required: false,
                    description: "Shared limit: ${parent.rainLimitSetting()}"
            }
            if (hotEnabled != false) {
                if (!ignoreRain) {
                    input "zoneHotRainLimit", "decimal",
                        title: "On very hot days, skip when forecast rain is at or above", required: false,
                        description: "Shared limit: ${parent.hotRainLimitSetting()}"
                }
                input "zoneHotTemperature", "decimal",
                    title: "Very hot day: forecast is at or above (°${location.temperatureScale})", required: false,
                    description: "Shared limit: ${parent.hotTemperatureSetting()}"
            }
            input "soilMaxAgeHours", "number",
                title: "Don't trust the soil sensor if it has been silent for this many hours (0 = never check)",
                required: true, defaultValue: 24, range: "0..168"
        }

        section("<b>Other</b>") {
            input "paused", "bool", title: "Pause this zone", defaultValue: false
            input "enableDebug", "bool", title: "Enable debug logging", defaultValue: false
            paragraph "<small>Press <b>Done</b> to apply changes. Pausing stops future watering, " +
                      "but a cycle already running will finish. Use Stop to end it now.</small>"
            paragraph "<small>Zone app version ${APP_VERSION}</small>"
        }

        if (atomicState.history) {
            section("<b>Recent Checks</b>") {
                paragraph atomicState.history.collect { "${it.time}: ${it.text}" }.join("<br>")
            }
        }
    }
}

private String statusPanel() {
    Map temperature = parent.temperatureForecast()
    Map rain        = parent.rainForecast()
    boolean hotDay  = isHotDay(temperature)
    Date heard      = soilSensor.getLastActivity()

    boolean winter = parent.wateringHold()?.winter && phase() == IDLE

    Map rows = [:]
    rows["Status"]       = "<b>${winter ? 'Winter shutdown' : phaseText()}</b>"
    rows["Valve"]        = "${valve.currentValue('valve', true) ?: 'unknown'} (${valve.displayName})"
    rows["Last watered"] = "<b>${atomicState.lastWatered ?: 'never'}</b>"
    if (lastReason()) rows["Reason"] = lastReason()
    rows["Next check"]   = nextCheckText()
    rows["Projected watering"] = winter ? "none during winter shutdown" : projectionText()
    rows["If checked now"] = decide().text

    rows["Soil moisture"] = "<b>${withUnit(soilMoisture(), '%')}</b>, waters at or below ${formatNumber(dryLimitSetting())}%"
    rows["Soil last heard"] = (heard ? formatTime(heard.time) : "never") + (soilIsStale() ? " ⚠️ too old to trust" : "")

    rows["Forecast maximum"] = forecastText(temperature)
    if (hotEnabled != false) {
        rows["Very hot day"] = "<b>${hotDay ? 'Yes' : 'No'}</b>, from ${formatNumber(hotTemperatureLimit())}${temperature.unit}. " +
                               "Tops up if soil is below ${formatNumber(hotSoilSetting())}%"
    } else {
        rows["Very hot day"] = "Top up is turned off"
    }
    rows["Forecast rain"] = forecastText(rain) + (ignoreRain ? ", ignored by this zone" :
                            ", skips at or above ${formatNumber(rainLimitFor(hotDay))}${rain.unit}")
    if (temperature.updated) rows["Forecast updated"] = formatTime(temperature.updated.time)
    if (rain.updated && rain.updated != temperature.updated) rows["Rain updated"] = formatTime(rain.updated.time)

    rows["Watering time"] = "${normalDuration()} min normally" + (hotEnabled != false ? ", ${hotDuration()} min hot day top up" : "")
    if (wateringType) rows["Watering type"] = WATERING_TYPES[wateringType]
    if (deliveredText(normalDuration())) rows["Water delivered"] = "about ${deliveredText(normalDuration())} normally"

    // Up to two columns, each at least 380px wide, so a phone shows one.
    return "<div style='columns:2 380px;column-gap:40px'>" + rows.collect { name, value ->
        "<div style='display:flex;break-inside:avoid;border-bottom:1px solid #ccc;padding:5px 0'>" +
        "<div style='flex:0 0 165px;padding-right:12px'>${name}</div>" +
        "<div style='flex:1;min-width:0'>${capitalised(value)}</div></div>"
    }.join("") + "</div>"
}

/** Why it last watered. Waterings saved before v1.5.2 used the old wording. */
private String lastReason() { atomicState.lastReason?.replace("started by hand", "started manually") }

/** Capitalises the first letter, including inside a leading bold tag. */
private String capitalised(value) {
    String text = value?.toString()
    if (!text) return text
    int start = text.startsWith("<b>") ? 3 : 0
    return text.take(start) + text.drop(start).capitalize()
}

private String forecastText(Map source) {
    if (!source.configured) return "not set up in the parent app"
    if (source.value == null) return "⚠️ No reading"
    return "<b>${formatNumber(source.value)}${source.unit}</b>" + (source.usable ? "" : " ⚠️ out of date, ignored")
}

// ── Projection ───────────────────────────────────────────────────────────────

/**
 * Learns how fast the soil dries, in % per day. Readings are kept for up to 3 days and start
 * again whenever the soil gets wetter. The last rate is kept, so there is still a projection
 * straight after watering.
 */
def recordSoil() {
    BigDecimal soil = soilMoisture()
    if (soil == null || soilIsStale()) return

    if (atomicState.soilSensorId != soilSensor.id.toString()) {
        atomicState.soilSensorId = soilSensor.id.toString()
        atomicState.soilReadings = []
        atomicState.dryingRate   = null
    }

    List readings = (atomicState.soilReadings ?: []).findAll { now() - (it.time as long) <= 3 * DAY }
    if (readings && soil > (readings[-1].soil as BigDecimal) + 1) readings = []
    readings = readings + [[time: now(), soil: soil]]
    atomicState.soilReadings = readings

    long span = now() - (readings[0].time as long)
    if (span >= 23 * HOUR) {
        atomicState.dryingRate = ((readings[0].soil as BigDecimal) - soil) * DAY / span
        logDebug "Soil is drying ${oneDecimal(atomicState.dryingRate as BigDecimal)}% a day"
    }
}

private String projectionText() { projection().text }

/** brief is for the parent's dashboard, text is for this zone's status panel. */
private Map projection() {
    if (settings.paused) return [brief: "Paused", text: "none, this zone is paused"]
    if (phase() != IDLE) return [brief: "After this watering", text: "worked out after this watering"]

    BigDecimal soil = soilMoisture()
    if (soil == null || soilIsStale()) return [brief: "Unknown", text: "unknown without a recent soil reading"]

    String sooner = hotEnabled != false && soil < hotSoilSetting() ? ". Sooner if a very hot day is forecast" : ""
    if (soil <= dryLimitSetting()) return [brief: nextCheckText(), text: "<b>${nextCheckText()}</b>, unless enough rain is forecast"]
    if (atomicState.dryingRate == null) return [brief: "Learning", text: "learning how fast the soil dries, which takes about a day${sooner}"]

    BigDecimal rate = atomicState.dryingRate as BigDecimal
    if (rate < 0.1) return [brief: "Soil not drying", text: "none yet, the soil is not drying${sooner}"]

    BigDecimal days = (soil - dryLimitSetting()) / rate
    String basis = "soil drying about ${oneDecimal(rate)}% a day"
    if (days > 30) return [brief: "Over 30 days", text: "more than 30 days away (${basis})${sooner}"]

    // The first daily check once the soil should be dry enough.
    long dryAt = now() + (days * DAY).toLong()
    Date start = timeToday(startTime, location.timeZone)
    long check = start.time
    while (check <= now() || check < dryAt) check += DAY
    String date = new Date(check).format("EEE d MMM", location.timeZone)
    return [brief: "About ${date}", text: "<b>About ${date}, ${start.format('h:mm a', location.timeZone)}</b> (${basis})${sooner}"]
}

// ── Recommendations ──────────────────────────────────────────────────────────
// Advice only. The times never change unless "Use the recommended times" is pressed.

/** How fast this zone delivers water, or null if it isn't known. */
private BigDecimal deliveryRate() {
    switch (wateringType) {
        case "dripline":
            // Flow over the area each dripper covers. 1 litre per square metre is 1 mm, and 1 gallon is 231 cubic inches.
            List typical = typicalDripline()
            return positive(dripperFlow, typical[0]) * (imperial() ? 231 : 10000) /
                   (positive(dripperSpacing, typical[1]) * positive(rowSpacing, typical[2]))
        case "drippers":
            return positive(plantFlow, typicalRate())
        default:
            return positive(measuredRate, typicalRate())
    }
}

private boolean imperial() { location.temperatureScale == "F" }

private BigDecimal typicalRate() { (imperial() ? IMPERIAL_RATES : METRIC_RATES)[wateringType] }

private List typicalDripline() { imperial() ? IMPERIAL_DRIPLINE : METRIC_DRIPLINE }

/** Recommended amounts and minutes. A hot day top up is half a normal watering. */
private Map recommendation() {
    BigDecimal rate = deliveryRate()
    if (!rate) return null
    boolean perPlant = wateringType == "drippers"
    BigDecimal low   = imperial() ? (perPlant ? 2.0 : 0.8) : (perPlant ? 8.0 : 20.0)
    BigDecimal high  = imperial() ? (perPlant ? 2.5 : 1.0) : (perPlant ? 10.0 : 25.0)
    return [
        rate: rate, low: low, high: high,
        unit: imperial() ? (perPlant ? "gal per plant" : "in") : (perPlant ? "L per plant" : "mm"),
        rateUnit: imperial() ? (perPlant ? "gal/h per plant" : "in/h") : (perPlant ? "L/h per plant" : "mm/h"),
        normal: minutesFor((low + high) / 2, rate),
        hot: minutesFor((low + high) / 4, rate)
    ]
}

/** Minutes to deliver an amount, to the nearest 5 and within what the app allows. */
private int minutesFor(BigDecimal amount, BigDecimal rate) {
    int minutes = Math.round((amount * 60 / rate / 5).toDouble()) * 5
    return Math.max(5, Math.min(480, minutes))
}

private String recommendationText() {
    Map advice = recommendation()
    if (!advice) {
        return "To get recommended times, put a few straight-sided containers around the zone and run it for 15 minutes. " +
               "Multiply the average depth in ${imperial() ? 'inches' : 'mm'} by 4 and enter it above."
    }

    String text = "<b>Recommended: ${advice.normal} min normally, ${advice.hot} min hot day top up</b><br>" +
                  "Aims for ${formatNumber(advice.low)} to ${formatNumber(advice.high)} ${advice.unit}, at ${amount(advice.rate)} ${advice.rateUnit}.<br>" +
                  "Your ${normalDuration()} min setting gives about ${deliveredText(normalDuration())}."
    BigDecimal delivered = advice.rate * normalDuration() / 60
    if (delivered > advice.high * 1.5)      text += " ⚠️ That is much more than recommended."
    else if (delivered < advice.low * 0.75) text += " ⚠️ That is much less than recommended."

    String tip = [
        dripline: "Sandy soil does better with shorter, more frequent watering.",
        drippers: "This suits established shrubs. Pots need less: stop when water starts to drain from the bottom.",
        rotors:   "Rates vary a lot between nozzles, so measuring yours is worthwhile.",
        sprays:   "Sprays deliver water quickly. If it puddles or runs off, use a shorter time."
    ][wateringType]
    return text + (tip ? "<br><small>${tip}</small>" : "")
}

/** "27 mm" for a number of minutes, or null if the rate isn't known. */
private String deliveredText(int minutes) {
    Map advice = recommendation()
    return advice ? "${amount(advice.rate * minutes / 60)} ${advice.unit}" : null
}

private void useRecommendedTimes() {
    Map advice = recommendation()
    if (!advice) return
    app.updateSetting("normalMinutes", [type: "number", value: advice.normal])
    app.updateSetting("hotMinutes", [type: "number", value: advice.hot])
    log.info "${app.label}: times set to ${advice.normal} min normally and ${advice.hot} min for hot days"
}

private BigDecimal positive(value, BigDecimal fallback) {
    BigDecimal number = value != null ? value as BigDecimal : null
    return number > 0 ? number : fallback
}

/** Inches need a second decimal place. */
private String amount(BigDecimal number) { formatNumber(number.setScale(imperial() ? 2 : 1, BigDecimal.ROUND_HALF_UP)) }

private String oneDecimal(BigDecimal number) { formatNumber(number.setScale(1, BigDecimal.ROUND_HALF_UP)) }

private String nextCheckText() {
    if (settings.paused) return "none, this zone is paused"
    Date start = timeToday(startTime, location.timeZone)
    return "${start.time > now() ? 'Today' : 'Tomorrow'} at ${start.format('h:mm a', location.timeZone)}"
}

private String withUnit(BigDecimal number, String unit) { number != null ? "${formatNumber(number)}${unit}" : "unknown" }

private String phaseText() {
    switch (phase()) {
        case QUEUED:
            // The parent starts the next zone about a second after it joins the queue.
            return now() - queuedAt() < 10000L ? "Starting soon, unless another zone is watering. Press Refresh to update"
                                               : "Waiting for another zone to finish"
        case WATERING: return "Watering since ${clockTime(atomicState.startedAt as long)}, until ${clockTime(atomicState.endsAt as long)}"
        case CLOSING:  return "Closing the valve. Press Refresh to update"
        case FAULT:    return "⚠️ The valve has not confirmed it is closed"
        default:       return settings.paused ? "Paused" : "Idle"
    }
}

/** This zone's row in the parent app's dashboard. */
Map dashboardRow() {
    return [
        name:        app.label,
        phase:       phase(),
        status:      phaseText(),
        soil:        capitalised(withUnit(soilMoisture(), "%")) + (soilIsStale() ? " ⚠️ old" : ""),
        dryLimit:    "${formatNumber(dryLimitSetting())}%".toString(),
        lastWatered: atomicState.lastWatered ?: "Never",
        reason:      capitalised(lastReason()),
        next:        projection().brief
    ]
}

// ── Lifecycle ────────────────────────────────────────────────────────────────

def installed() {
    initialize()
    logDebug "Installed"
}

def updated() {
    logDebug "Updated"
    unsubscribe()
    unschedule()
    // First, so that an error in initialize() can't leave an open valve with no timer.
    if (phase() != IDLE) runEvery5Minutes("backupCheck")
    initialize()
}

def uninstalled() {
    // Never leave the water running with nothing in charge of it.
    if (phase() in [WATERING, CLOSING, FAULT]) valve?.close()
}

def initialize() {
    String name = zoneName?.trim() ?: valve.displayName
    app.updateLabel(name + (settings.paused ? " (Paused)" : ""))

    if (phase() in [WATERING, CLOSING, FAULT] && atomicState.valveId != valve.id.toString()) {
        parent.sendAlert("${name}: the valve was changed while the old one was in use. Check the old valve is closed.")
        atomicState.phase = IDLE
        parent.zoneQueueChanged()
    }

    subscribe(valve, "valve", "valveHandler")
    subscribe(location, "systemStart", "systemStartHandler")

    if (settings.paused) {
        if (phase() == QUEUED) atomicState.phase = IDLE
    } else {
        Date start = timeToday(startTime, location.timeZone)
        schedule("0 ${start.format('m', location.timeZone)} ${start.format('H', location.timeZone)} * * ?", "dailyCheck")
    }

    runEvery3Hours("recordSoil")
    recordSoil()

    // unschedule() above also removed the timer that ends a running cycle, so put it back.
    recover()
}

def systemStartHandler(evt) {
    // Give the valve's radio time to come back before relying on it.
    runIn(30, "recover")
}

/** Picks up an interrupted cycle after a hub restart or a settings change. */
def recover() {
    if (phase() != IDLE) runEvery5Minutes("backupCheck")
    switch (phase()) {
        case QUEUED:
            parent.zoneQueueChanged()
            break
        case WATERING:
            long secondsLeft = ((atomicState.endsAt as long) - now()).intdiv(1000L)
            if (secondsLeft <= 0) {
                endCycle("finished")
            } else {
                runIn(secondsLeft, "cycleTimer")
                runIn(Math.min(30L, secondsLeft), "verifyOpen")
            }
            break
        case CLOSING:
        case FAULT:
            verifyClosed()
            break
    }
}

// ── Decision ─────────────────────────────────────────────────────────────────

def dailyCheck() {
    recordSoil()
    if (settings.paused) return

    if (phase() != IDLE) {
        // Normally just a long queue, but recover() also ends a cycle that has overrun.
        log.warn "${app.label}: daily check skipped, zone is ${phase()}"
        addHistory("Not checked, the zone was ${phase()}")
        recover()
        return
    }

    Map decision = decide()
    log.info "${app.label}: ${decision.text}"
    addHistory(decision.text)

    if (decision.water) {
        requestCycle(decision.minutes as int, decision.reason)
    } else if (decision.alert) {
        parent.sendAlert("${app.label}: ${decision.text}")
    } else if (decision.rain || decision.cold) {
        parent.sendSkipped("${app.label}: ${decision.text}")
    }
}

/** Works out what to do now, without doing it. */
private Map decide() {
    BigDecimal soil = soilMoisture()

    // Before the soil, because sensors can read falsely dry, or go silent, when it freezes.
    Map hold = parent.wateringHold()
    if (hold?.held) {
        boolean missed = !hold.winter && !hold.alert && soil != null && soil <= dryLimitSetting()
        return [water: false, alert: hold.alert, cold: missed, text: "Skipped, ${hold.text}".toString()]
    }

    if (soil == null)   return [water: false, alert: true, text: "Skipped, no reading from ${soilSensor.displayName}".toString()]
    if (soilIsStale())  return [water: false, alert: true, text: "Skipped, nothing heard from ${soilSensor.displayName} for over ${soilMaxAge()} hours".toString()]

    Map temperature = parent.temperatureForecast()
    Map rain        = parent.rainForecast()

    boolean hotDay = isHotDay(temperature)
    boolean dry    = soil <= dryLimitSetting()
    boolean topUp  = hotDay && soil < hotSoilSetting()

    String readings = "soil ${formatNumber(soil)}%"
    if (temperature.usable) readings += ", max ${formatNumber(temperature.value)}${temperature.unit}"
    if (rain.usable)        readings += ", rain ${formatNumber(rain.value)}${rain.unit}"
    if ((temperature.configured && !temperature.usable) || (rain.configured && !rain.usable)) {
        readings += ", forecast missing or out of date"
    }

    if (!dry && !topUp) {
        return [water: false, text: "Skipped, soil is moist enough (${readings})".toString()]
    }
    if (!ignoreRain && rain.usable && rain.value >= rainLimitFor(hotDay)) {
        return [water: false, rain: true, text: "Skipped, rain is forecast (${readings})".toString()]
    }

    int minutes = dry && topUp ? Math.max(normalDuration(), hotDuration()) : (dry ? normalDuration() : hotDuration())
    String why  = dry && topUp ? "dry soil and a very hot day" : (dry ? "dry soil" : "very hot day")
    String reason = "${why}: ${readings}"
    return [water: true, minutes: minutes, reason: reason, text: "Water for ${minutes} min (${reason})".toString()]
}

private boolean isHotDay(Map temperature) {
    return hotEnabled != false && temperature.usable && temperature.value >= hotTemperatureLimit()
}

private BigDecimal rainLimitFor(boolean hotDay) {
    if (hotDay) return zoneHotRainLimit != null ? zoneHotRainLimit as BigDecimal : parent.hotRainLimitSetting()
    return zoneRainLimit != null ? zoneRainLimit as BigDecimal : parent.rainLimitSetting()
}

private BigDecimal hotTemperatureLimit() {
    zoneHotTemperature != null ? zoneHotTemperature as BigDecimal : parent.hotTemperatureSetting()
}

// ── Watering cycle ───────────────────────────────────────────────────────────

/** Joins the queue. The parent calls beginCycle() when it is this zone's turn. */
private void requestCycle(int minutes, String reason, boolean manual = false) {
    atomicState.manual   = manual
    atomicState.minutes  = minutes
    atomicState.reason   = reason
    atomicState.queuedAt = now()
    atomicState.phase    = QUEUED
    parent.zoneQueueChanged()
}

boolean isQueued() { phase() == QUEUED }

/** Started with Water now, which ignores the soil, rain, winter shutdown and freeze protection. */
boolean isManual() { atomicState.manual as boolean }

/** Called by the parent if it became too cold while this zone was waiting its turn. */
void cancelQueued(String why) {
    if (phase() != QUEUED) return
    atomicState.phase = IDLE
    log.info "${app.label}: not watering, ${why}"
    addHistory("Not watered, ${why}")
}

/** Called by the parent if it gets too cold partway through. */
void stopForCold() {
    if (phase() == WATERING && !isManual()) endCycle("too cold")
}

boolean isWatering() { phase() in [WATERING, CLOSING] }

long queuedAt() { (atomicState.queuedAt ?: 0L) as long }

/** Called by the parent. Returns true if the zone started. */
boolean beginCycle() {
    if (phase() != QUEUED) return false

    int minutes = atomicState.minutes as int
    atomicState.valveId       = valve.id.toString()
    atomicState.startedAt     = now()
    atomicState.endsAt        = now() + minutes * 60000L
    atomicState.openConfirmed = false
    atomicState.openAttempts  = 1
    atomicState.phase         = WATERING

    // Set the timers that end the cycle before opening, so an error can't leave the water on.
    runEvery5Minutes("backupCheck")
    runIn(minutes * 60, "cycleTimer")
    runIn(30, "verifyOpen")

    log.info "${app.label}: watering for ${minutes} min (${atomicState.reason})"
    sendToValve("open")
    return true
}

def verifyOpen() {
    if (phase() != WATERING) return
    if (valve.currentValue("valve", true) == "open") {
        atomicState.openConfirmed = true
        return
    }
    int attempts = (atomicState.openAttempts ?: 1) as int
    if (atomicState.openConfirmed) {
        // It was open earlier and has closed since, for example while the hub was restarting.
        endCycle("closed early")
    } else if (attempts < OPEN_ATTEMPTS) {
        atomicState.openAttempts = attempts + 1
        runIn(30, "verifyOpen")
        sendToValve("open")
    } else {
        parent.sendAlert("${app.label}: ${valve.displayName} did not open, so watering was cancelled")
        endCycle("failed")
    }
}

def cycleTimer() {
    if (phase() == WATERING) endCycle("finished")
}

/** Runs every 5 minutes while the valve is in use, in case one of the other timers is lost. */
def backupCheck() {
    switch (phase()) {
        case IDLE:
            unschedule("backupCheck")
            break
        case WATERING:
            if (now() > (atomicState.endsAt as long) + 60000L) {
                log.warn "${app.label}: watering is overdue to finish, closing the valve now"
                endCycle("finished")
            }
            break
        case CLOSING:
            // Normally resolved well within 3 minutes by verifyClosed().
            if (now() - (atomicState.endedAt as long) > 180000L) verifyClosed()
            break
        case FAULT:
            verifyClosed()
            break
    }
}

/** Closes the valve. The cycle is only over once the valve reports that it is closed. */
private void endCycle(String outcome) {
    unschedule("cycleTimer")
    unschedule("verifyOpen")
    atomicState.outcome       = outcome
    atomicState.endedAt       = now()
    atomicState.closeAttempts = 1
    atomicState.phase         = CLOSING
    runIn(30, "verifyClosed")
    sendToValve("close")
}

def verifyClosed() {
    if (!(phase() in [CLOSING, FAULT])) return
    if (valve.currentValue("valve", true) == "closed") {
        cycleClosed()
        return
    }
    int attempts = (atomicState.closeAttempts ?: 1) as int
    if (attempts >= CLOSE_ATTEMPTS && phase() != FAULT) {
        atomicState.phase = FAULT
        parent.sendAlert("${app.label}: ${valve.displayName} has not confirmed it is closed. The water may still be on.")
        parent.zoneQueueChanged()
    }
    atomicState.closeAttempts = attempts + 1
    runIn(phase() == FAULT ? 300 : 30, "verifyClosed")
    sendToValve("close")
}

def valveHandler(evt) {
    logDebug "Valve is ${evt.value}"
    String current = phase()
    if (evt.value == "open" && current == WATERING) {
        atomicState.openConfirmed = true
    } else if (evt.value == "closed") {
        if (current in [CLOSING, FAULT]) {
            cycleClosed()
        } else if (current == WATERING && atomicState.openConfirmed) {
            endCycle("closed early")
        }
    }
}

private void cycleClosed() {
    boolean recovered = phase() == FAULT
    unschedule("verifyClosed")
    unschedule("backupCheck")
    atomicState.phase = IDLE

    long minutes = Math.round(((atomicState.endedAt as long) - (atomicState.startedAt as long)) / 60000.0d)
    String outcome = atomicState.outcome
    if (outcome != "failed") {
        atomicState.lastWatered = "${formatTime(atomicState.startedAt as long)} for ${minutes} min".toString()
        atomicState.lastReason  = atomicState.reason
        String how = [stopped: "stopped after", "too cold": "too cold, stopped after", "closed early": "valve closed early, after"][outcome] ?: "watered for"
        String msg = "${app.label}: ${how} ${minutes} min (${atomicState.reason})"
        log.info msg
        parent.sendWatered(msg)
    }
    if (recovered) parent.sendAlert("${app.label}: ${valve.displayName} is now closed")
    parent.zoneQueueChanged()
}

private void sendToValve(String command) {
    try {
        if (command == "open") valve.open()
        else valve.close()
    } catch (Exception e) {
        // The verify timers are already set, so this will be retried.
        log.warn "${app.label}: ${command} failed on ${valve.displayName}: ${e.message}"
    }
}

def appButtonHandler(String button) {
    if (button == "waterNow" && phase() == IDLE) {
        requestCycle(normalDuration(), "started manually", true)
    } else if (button == "useRecommended") {
        useRecommendedTimes()
    } else if (button == "stopNow") {
        if (phase() == QUEUED) atomicState.phase = IDLE
        else if (phase() == WATERING) endCycle("stopped")
        else if (phase() in [CLOSING, FAULT]) verifyClosed()
    }
}

// ── Helpers ──────────────────────────────────────────────────────────────────

private String phase() { atomicState.phase ?: IDLE }

// "true" skips the hub's cached value, so decisions are always made on the latest state.
private BigDecimal soilMoisture() {
    String value = soilSensor?.currentValue("humidity", true)?.toString()
    return value?.isNumber() ? value.toBigDecimal() : null
}

private boolean soilIsStale() {
    if (soilMaxAge() <= 0) return false
    Date last = soilSensor.getLastActivity()
    return last == null || now() - last.time > soilMaxAge() * 3600000L
}

private int soilMaxAge() { soilMaxAgeHours != null ? soilMaxAgeHours as int : 24 }

private BigDecimal dryLimitSetting() { dryLimit != null ? dryLimit as BigDecimal : 35.0 }

private BigDecimal hotSoilSetting() { hotSoilLimit != null ? hotSoilLimit as BigDecimal : 60.0 }

private int normalDuration() { normalMinutes ? normalMinutes as int : 120 }

private int hotDuration() { hotMinutes ? hotMinutes as int : 60 }

private void addHistory(String text) {
    List entry = [[time: formatTime(now()), text: text]]
    atomicState.history = (entry + (atomicState.history ?: [])).take(HISTORY_SIZE)
}

private String formatTime(long millis) { new Date(millis).format("EEE d MMM yyyy, h:mm a", location.timeZone) }

private String clockTime(long millis) { new Date(millis).format("h:mm a", location.timeZone) }

private String formatNumber(BigDecimal number) { number?.stripTrailingZeros()?.toPlainString() }

private void logDebug(String msg) {
    if (enableDebug) log.debug "${app.label}: ${msg}"
}
