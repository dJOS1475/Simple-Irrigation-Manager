# Irrigation Manager for Hubitat

Waters each zone when the soil is dry, skips when enough rain is forecast, and tops up on the morning of a very hot day.

## Install

1. In **Apps Code**, add `IrrigationManager_Parent.groovy`, then `IrrigationManager_Zone_Child.groovy`.
2. In **Apps > Add User App**, choose **Irrigation Manager** and press **Done**.
3. Open it again, choose the weather attributes and notification devices, and add a zone for each valve.

With the Open Weather Alerts driver:

| Setting | Attribute |
|---|---|
| Forecast maximum | `forecastHigh` |
| Forecast rain | `rainToday` |
| Changes on every weather update | `last_poll_Forecast` |

Turn these on in the driver's preferences if they are missing from Current States. Set its night-time polling to 3 hours or less, so the forecast is updated between midnight and 3:30 AM.

## Move over from the old rule

1. Create a virtual valve and a zone that uses it with the real soil sensor.
2. Leave the old rule running for a few days and compare it with **Recent Checks** in the zone.
3. Pause the old rule, then change the zone to the real valve.
4. Press **Water now**, check the water comes on, then press **Stop** and check it goes off.

Don't let the rule and the app control the same valve at the same time.

## Tests

`tests/simulate.groovy` runs both apps against fake devices and a fake clock. It needs a Groovy 4 jar:

    java -cp groovy-4.x.jar groovy.ui.GroovyMain tests/simulate.groovy

## Author

Derek Osborn (Hubitat namespace `dJOS`)
