# Simple Irrigation Manager for Hubitat

Waters each zone of your garden when its soil is dry, skips when enough rain is forecast, and tops up on the morning of a very hot day. It works with any valve, soil moisture sensor and weather driver on your Hubitat hub.

[![License: Apache 2.0](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)

> **Version 1.8.0**: the parent and zone apps share a version. Keep both up to date together.

## Features

- **One zone per valve**, each with its own soil sensor, start time, dryness limit and watering time.
- **Rain skip** using today's forecast rain, as an amount or a percentage chance.
- **Hot day top-up** before very hot days, with its own soil limit, watering time and rain limit.
- **Any weather driver**: choose the device, then the attribute to read.
- **Winter shutdown and freeze protection** for places that freeze. Both are optional and off by default.
- **Metric or imperial**, following your hub's temperature scale.
- **Dashboard** of the forecast and every zone, plus a detailed status panel in each zone.
- **Projected next watering**, learned from how fast each zone's soil dries.
- **Recommended watering times** for dripline, individual drippers, rotating sprinklers and spray heads.
- **One zone at a time**, to protect water pressure. You can turn this off.
- **Notifications** when a zone finishes, when rain causes a skip, and whenever something goes wrong.

## Requirements

- A valve with Hubitat's **Valve** capability.
- A soil moisture sensor that reports through the **Relative Humidity Measurement** capability, as most do.
- Optional: a weather driver with today's forecast maximum and forecast rain. Without one, zones water on soil moisture alone.

## Install

### Hubitat Package Manager

Choose **Install > From a URL** and enter:

```
https://raw.githubusercontent.com/dJOS1475/Simple-Irrigation-Manager/refs/heads/main/packageManifest.json
```

### By hand

In **Apps Code**, choose **New App > Import** for each file, then **Save**. Install both:

| App | Import URL |
|---|---|
| Simple Irrigation Manager | `https://raw.githubusercontent.com/dJOS1475/Simple-Irrigation-Manager/refs/heads/main/IrrigationManager_Parent.groovy` |
| Simple Irrigation Manager - Zone | `https://raw.githubusercontent.com/dJOS1475/Simple-Irrigation-Manager/refs/heads/main/IrrigationManager_Zone_Child.groovy` |

## Set up

1. In **Apps > Add User App**, choose **Simple Irrigation Manager** and press **Done**.
2. Open it again and choose your weather attributes, limits and notification devices.
3. Add a zone for each valve.
4. In each zone, press **Water now** and check the water comes on. Then press **Stop** and check it goes off.

If a Rule Machine rule or another app already controls the valve, pause it first so they don't both control it.

### Weather attributes

| Setting | OpenWeatherMap-Alerts Weather Driver | Enhanced Weather Underground driver |
|---|---|---|
| Today's forecast maximum | `forecastHigh` | `temperatureMaxToday` |
| Today's forecast rain | `rainToday` | `fCstRainToday` (amount) or `precipChanceToday` (%) |
| Today's forecast minimum (freeze protection only) | `forecastLow` | `temperatureMinToday` |
| Changes on every weather update | `last_poll_Forecast` | `lastPollTime` |

- If an attribute is missing, turn it on in the weather driver's preferences.
- **Set the rain limits in the attribute's own unit.** The suggested limits are 5 and 10 mm, or 0.2 and 0.4 inches on hubs set to Fahrenheit. For a percentage chance, use limits that suit a percentage.
- The "changes on every weather update" attribute is optional, but without it the app can't tell when a forecast is out of date.
- Make sure the weather driver updates between midnight and your start time. A forecast from before midnight is ignored.
- Before dawn, the Weather Underground driver may report overnight rain instead of the day ahead. Check its values around your start time.

## Cold climates

Open **Winter shutdown and freeze protection** on the main page. If it never freezes where you live, you can ignore it.

> **These settings stop the app from watering. They don't protect pipes that have water in them.** If your area needs it, still shut off the water and drain or blow out your system before winter.

**Winter shutdown** stops automatic watering in every zone, either until you turn it off or between two dates each year. Choose your hemisphere on the main page to get suggested dates, then change them to suit your local frosts:

| Hemisphere | Stop watering | Start again |
|---|---|---|
| Northern | 15 October | 1 May |
| Southern | 1 June | 1 September |

You get a reminder when a dated shutdown starts and ends. **Water now** still works during a shutdown, so you can open valves to drain the pipes.

**Freeze protection** skips watering when the forecast minimum or an outdoor sensor is at or below 3°C (37°F). This matters because soil sensors can read falsely dry when the ground freezes.

- With an outdoor sensor, it also stops automatic watering if it gets too cold partway through.
- If it has no up to date temperature, zones skip watering and alert you.

## Units

Hubs set to Celsius use mm, litres and cm. Hubs set to Fahrenheit use inches, US gallons and °F. Set your weather driver to the same units. If you change your hub's temperature scale later, check every limit again, because existing numbers aren't converted.

## How it decides

Each zone checks once a day at its start time:

1. **Winter shutdown, or too cold:** skip, if you use those settings.
2. **No soil reading, or the sensor has been silent too long:** skip and send an alert.
3. **Soil is moist enough:** skip.
4. **Forecast rain is at or above the limit:** skip. Very hot days use their own, higher limit.
5. **Otherwise:** water.

| Soil | Normal day | Very hot day |
|---|---|---|
| At or below the dry limit (35%) | Normal watering | The longer of the two watering times |
| Between the dry limit and the hot day limit (60%) | Skip | Hot day top-up |
| At or above the hot day limit | Skip | Skip |

The percentages are the defaults, and you can change them in each zone. If the forecast is missing or out of date, the soil decides alone. **Recent Checks** in each zone lists the last 14 decisions and their readings.

## Valve safety

- A cycle only counts as finished once the valve reports closed. If it doesn't, the app retries, alerts you, and keeps trying every 5 minutes.
- If the valve doesn't open after three tries, the cycle is cancelled and you get an alert.
- If the hub restarts during a cycle, the app keeps to the original finish time, or closes the valve if that has passed.
- A separate check every 5 minutes closes a valve that has run past its finish time.

**Nothing on the hub can close a valve while the hub is off.** If your valve has its own maximum run time, set it a little above your longest watering time.

## Good to know

- If the hub is off at the start time, that day's check is missed, not run late.
- **Water now** ignores soil, rain, winter shutdown and freeze protection, and uses the normal watering time.
- Pages don't update by themselves. Press **Refresh** to see the latest.
- The projection needs about a day of readings, assumes the soil keeps drying at the same rate, and never affects watering.
- Recommended times are general guidance. Measuring your own system gives better results.

## Tests

`tests/simulate.groovy` runs both apps against simulated devices and a simulated clock. It needs Java and a Groovy 4 jar:

```
java -cp groovy-4.x.jar groovy.ui.GroovyMain tests/simulate.groovy
```

## Author and license

Derek Osborn (Hubitat namespace `dJOS`). Released under the [Apache License 2.0](LICENSE).
