// Off-hub tests: runs the real app files against fake devices and a fake clock.
// Usage: java -cp <groovy 4 jar> groovy.ui.GroovyMain tests/simulate.groovy
import org.codehaus.groovy.control.CompilerConfiguration

class Clock {
    static TimeZone tz = TimeZone.getTimeZone("Australia/Sydney")
    static long now
    static List hosts = []
    static long at(int d, int h, int m) {
        def c = Calendar.getInstance(tz); c.clear(); c.set(2026, 11, d, h, m, 0); c.timeInMillis
    }
    static void runTo(long end) {
        while (true) {
            def next = null
            hosts.each { h -> h.jobs.each { n, t -> if (t <= end && (next == null || t < next[2])) next = [h, n, t] } }
            if (!next) break
            now = Math.max(now, next[2] as long)
            next[0].jobs.remove(next[1]); if (next[0].every[next[1]]) next[0].jobs[next[1]] = now + next[0].every[next[1]]; next[0]."${next[1]}"()
        }
        now = end
    }
    static void mins(n) { runTo(now + (n * 60000L) as long) }
}
class Dev {
    String displayName; def id; Map st = [:]; List cmds = []; List msgs = []; List subs = []
    boolean deadOpen, deadClose, throwsOpen; Date lastActivity = new Date(Clock.now)
    void set(String a, v, String unit = null) {
        def changed = st[a]?.value != v?.toString()
        if (changed) st[a] = [value: v?.toString(), unit: unit, date: new Date(Clock.now)]
        lastActivity = new Date(Clock.now)
        if (changed) subs.findAll { it[1] == a }.each { it[0]."${it[2]}"([name: a, value: v.toString(), displayName: displayName]) }
    }
    def currentValue(String a, boolean skip = false) { st[a]?.value }
    def currentState(String a, boolean skip = false) { st[a] }
    def getSupportedAttributes() { st.collect { k, v -> [name: k, dataType: v.value?.isNumber() ? "NUMBER" : "STRING"] } }
    void open()  { cmds << "open";  if (throwsOpen) throw new Exception("offline"); if (!deadOpen) set("valve", "open") }
    void close() { cmds << "close"; if (!deadClose) set("valve", "closed") }
    void deviceNotification(String m) { msgs << m }
}
class Vars extends Binding {
    Map settings = [:]
    boolean hasVariable(String n) { true }
    Object getVariable(String n) { variables.containsKey(n) ? variables[n] : settings[n] }
}
class Lg { static List warns = []; void info(m) {}; void debug(m) {}; void warn(m) { warns << m.toString() } }
class AppInfo { String label; String getInstallationState() { "COMPLETE" }; Map cfg; void updateLabel(String l) { label = l }; void updateSetting(String n, Map m) { cfg[n] = m.value } }
abstract class Host extends Script {
    Map jobs = [:]; Map every = [:]; List cron = []; List kids = []; List page = []
    Object getProperty(String n) { n in ["jobs", "every", "cron", "kids", "page"] || (Sim.constants[getClass()] ?: []).contains(n) ? this.getMetaClass().getProperty(this, n) : super.getProperty(n) }
    long now() { Clock.now }
    void definition(Map m) {}
    void preferences(Closure c) {}
    void runIn(s, String h) { jobs[h] = Clock.now + (s as long) * 1000L }
    void schedule(String c, String h) {
        cron << c; def p = c.split(" "); def d = Calendar.getInstance(Clock.tz); d.timeInMillis = Clock.now
        d.set(Calendar.HOUR_OF_DAY, p[2] as int); d.set(Calendar.MINUTE, p[1] as int); d.set(Calendar.SECOND, 0)
        if (d.timeInMillis <= Clock.now) d.add(Calendar.DATE, 1)
        jobs[h] = d.timeInMillis
    }
    void runEvery3Hours(String h) { every[h] = 10800000L; jobs[h] = Clock.now + every[h] }
    void runEvery5Minutes(String h) { every[h] = 300000L; jobs[h] = Clock.now + every[h] }
    void unschedule() { jobs.clear() }
    void unschedule(String h) { jobs.remove(h) }
    void unsubscribe() { Sim.devs.each { d -> d.subs.removeAll { it[0].is(this) } } }
    void subscribe(d, String a, String h) { if (d instanceof Dev) d.subs << [this, a, h] }
    Date timeToday(String t, tz) {
        def hm = (t.contains("T") ? t.split("T")[1] : t).split(":"); def c = Calendar.getInstance(Clock.tz)
        c.timeInMillis = Clock.now; c.set(Calendar.HOUR_OF_DAY, hm[0] as int); c.set(Calendar.MINUTE, hm[1] as int)
        c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0); c.time
    }
    List getChildApps() { kids }
    def dynamicPage(Map m, Closure c) { page = []; c() }
    void section(String t = "", Closure c) { page << t; c() }
    void input(Map m = [:], String n, String t) { page << "${n}|${m.title}|${m.options ?: ''}".toString() }
    void paragraph(t) { page << t.toString() }
    void href(Map m) { page << "href|${m.title}|${m.description}".toString() }
    void app(Map m) { page << "app".toString() }
}
class Sim {
    static List devs = []; static List zones = []; static def parent, weather, phone
    static Class pc, cc; static Map constants = [:]
    static String scale = "C"; static def latitude = -33.9
    static def make(Class k, Map s) {
        def b = new Vars(settings: s)
        b.setVariable("settings", s); b.setVariable("log", new Lg()); b.setVariable("app", new AppInfo(cfg: s))
        b.setVariable("state", [:]); b.setVariable("atomicState", [:])
        b.setVariable("location", [timeZone: Clock.tz, temperatureScale: scale, latitude: latitude])
        def a = k.getDeclaredConstructor().newInstance(); a.setBinding(b); a.run(); Clock.hosts << a; a
    }
    static Dev dev(String n) { def d = new Dev(displayName: n, id: devs.size() + 1); devs << d; d }
    static void reset(Map ps = [:]) {
        Clock.hosts = []; devs = []; zones = []; Lg.warns = []; Clock.now = Clock.at(22, 20, 0)
        weather = dev("Weather"); phone = dev("Phone")
        parent = make(pc, [tempDevice: weather, tempAttribute: "forecastHigh", tempUpdatedAttribute: "poll", hotTemperature: 30.0,
            rainDevice: weather, rainAttribute: "rainToday", rainUpdatedAttribute: "poll", rainLimit: 5.0, hotRainLimit: 10.0,
            notifyDevices: [phone], notifySkipped: true] + ps)
        parent.initialize()
    }
    static def zone(String n, soil, Map s = [:]) {
        def v = dev(n), h = dev(n + " Soil"); v.set("valve", "closed"); h.set("humidity", soil)
        def z = make(cc, [valve: v, soilSensor: h, startTime: "2026-12-22T03:30:00.000+1100", dryLimit: 35.0, normalMinutes: 120L,
            hotEnabled: true, hotSoilLimit: 60.0, hotMinutes: 60L, soilMaxAgeHours: 24L] + s)
        z.getBinding().setVariable("parent", parent); parent.kids << z; z.initialize(); zones << z; z
    }
    static void forecast(max, rain) {
        Clock.runTo(Clock.at(23, 0, 30))
        weather.set("forecastHigh", max, "°C"); weather.set("rainToday", rain, "mm"); weather.set("poll", "23 Dec 00:30")
    }
    static void to(int h, int m) { Clock.runTo(Clock.at(23, h, m)) }
}
Date.metaClass.format = { String f, TimeZone z -> def s = new java.text.SimpleDateFormat(f, Locale.UK); s.timeZone = z; s.format(delegate) }
def cfg = new CompilerConfiguration(scriptBaseClass: Host.name)
def gcl = new GroovyClassLoader(this.class.classLoader, cfg)
def root = new File(args ? args[0] : ".")
Sim.pc = gcl.parseClass(new File(root, "IrrigationManager_Parent.groovy"))
Sim.cc = gcl.parseClass(new File(root, "IrrigationManager_Zone_Child.groovy"))

[Sim.pc, Sim.cc].each { k -> Sim.constants[k] = k.declaredFields*.name.findAll { it ==~ /[A-Z_]+/ } }
int pass = 0, fail = 0
def ok = { String n, a, b -> if (a == b) pass++ else { fail++; println "FAIL ${n}: got ${a}, expected ${b}" } }
def t = { String n, Closure c -> try { c() } catch (Throwable e) { fail++; println "FAIL ${n}: ${e}"; e.stackTrace.findAll { it.fileName?.contains("Irrig") || it.fileName?.contains("simulate") }.take(4).each { println "   ${it}" } } }
def phase = { it.getBinding().getVariable("atomicState").phase ?: "idle" }
def V = { it.getBinding().settings.valve }
def dash = { Sim.parent.mainPage(); Sim.parent.page.find { it.contains("<table") } }

// soil, max, rain, zone settings -> minutes watered (0 = skipped)
[[35, 25, 0, [:], 120], [35.1, 25, 0, [:], 0], [30, 25, 4.9, [:], 120], [30, 25, 5, [:], 0],
 [50, 30, 0, [:], 60], [50, 29.9, 0, [:], 0], [60, 39, 0, [:], 0], [59.9, 39, 9.9, [:], 60], [50, 39, 10, [:], 0],
 [30, 39, 7, [:], 120], [30, 39, 0, [normalMinutes: 30L], 60], [30, 39, 7, [hotEnabled: false], 0], [50, 39, 0, [hotEnabled: false], 0],
 [30, 25, 50, [ignoreRain: true], 120], [30, 25, 7, [zoneRainLimit: 8.0], 120], [30, 25, 0, [zoneRainLimit: 0.0], 0],
 [50, 39, 0, [zoneHotTemperature: 40.0], 0], [50, 39, 12, [zoneHotRainLimit: 15.0], 60]].each { r ->
    t("decision ${r}") {
        Sim.reset(); def z = Sim.zone("Z", r[0], r[3]); Sim.forecast(r[1], r[2]); Sim.to(3, 29)
        ok("${r} not early", V(z).cmds, []); Sim.to(3, 31)
        ok("${r} open", V(z).cmds, r[4] ? ["open"] : [])
        if (r[4]) { Clock.runTo(Clock.at(23, 3, 30) + (r[4] * 60000L) - 5000); ok("${r} still open", V(z).currentValue("valve"), "open")
            Clock.mins(1); ok("${r} closed", V(z).currentValue("valve"), "closed"); ok("${r} idle", phase(z), "idle")
            ok("${r} msg", Sim.phone.msgs.size(), 1); ok("${r} msg text", Sim.phone.msgs[0].contains("watered for ${r[4]} min"), true) }
    }
}
t("stale forecast") { Sim.reset(); def z = Sim.zone("Z", 30); Sim.weather.set("rainToday", 50, "mm"); Sim.weather.set("forecastHigh", 40, "°C"); Sim.weather.set("poll", "old")
    Sim.to(3, 31); ok("stale rain ignored", V(z).cmds, ["open"]); Sim.to(6, 0); ok("stale noted", Sim.phone.msgs[0].contains("out of date"), true) }
t("stale heat") { Sim.reset(); def z = Sim.zone("Z", 50); Sim.weather.set("forecastHigh", 40, "°C"); Sim.weather.set("poll", "old"); Sim.to(3, 31); ok("stale heat ignored", V(z).cmds, []) }
t("no weather set") { Sim.reset(tempDevice: null, rainDevice: null); def z = Sim.zone("Z", 30); Sim.to(3, 31); ok("soil only", V(z).cmds, ["open"]) }
t("soil silent") { Sim.reset(); def z = Sim.zone("Z", 30); z.getBinding().settings.soilSensor.lastActivity = new Date(Clock.now - 86400000L); Sim.forecast(25, 0); Sim.to(3, 31)
    ok("soil silent skips", V(z).cmds, []); ok("soil silent alerts", Sim.phone.msgs.size(), 1) }
t("soil null") { Sim.reset(); def z = Sim.zone("Z", 30); z.getBinding().settings.soilSensor.st.clear(); Sim.forecast(25, 0); Sim.to(3, 31); ok("soil null", V(z).cmds + [Sim.phone.msgs.size()], [1]) }
t("queue") { Sim.reset(); def z = (1..3).collect { Sim.zone("Z$it", 30, [normalMinutes: 30L]) }; Sim.forecast(25, 0); int maxOpen = 0
    Sim.to(3, 30); 110.times { Clock.mins(1); maxOpen = Math.max(maxOpen, z.count { V(it).currentValue("valve") == "open" }) }
    ok("one at a time", maxOpen, 1); ok("all ran", z.collect { V(it).cmds }, [["open", "close"]] * 3) }
t("together") { Sim.reset(oneAtATime: false); def z = (1..3).collect { Sim.zone("Z$it", 30) }; Sim.forecast(25, 0); Sim.to(3, 31); ok("together", z.count { V(it).currentValue("valve") == "open" }, 3) }
t("won't close") { Sim.reset(); def z = Sim.zone("A", 30, [normalMinutes: 10L]), y = Sim.zone("B", 30, [normalMinutes: 10L]); V(z).deadClose = true; Sim.forecast(25, 0); Sim.to(3, 50)
    ok("fault", phase(z), "fault"); ok("one alert", Sim.phone.msgs.count { it.contains("may still be on") }, 1); ok("next zone runs", V(y).cmds[0], "open")
    Sim.to(5, 0); ok("still one alert", Sim.phone.msgs.count { it.contains("may still be on") }, 1); V(z).deadClose = false; Clock.mins(6)
    ok("recovers", phase(z), "idle"); ok("recovery sent", Sim.phone.msgs.any { it.contains("is now closed") }, true) }
["deadOpen", "throwsOpen"].each { k -> t(k) { Sim.reset(); def z = Sim.zone("Z", 30); V(z)."$k" = true; Sim.forecast(25, 0); Sim.to(3, 40)
    ok("$k", [V(z).cmds, phase(z), Sim.phone.msgs.size()], [["open"] * 3 + ["close"], "idle", 1]) } }
t("reboot mid") { Sim.reset(); def z = Sim.zone("Z", 30); Sim.forecast(25, 0); Sim.to(4, 0); Clock.hosts.each { it.jobs.remove("cycleTimer") }
    Clock.now = Clock.at(23, 4, 30); z.systemStartHandler(null); Sim.parent.systemStartHandler(null); Sim.to(5, 29); ok("resumes", V(z).currentValue("valve"), "open"); Sim.to(5, 31); ok("resumed ends on time", V(z).currentValue("valve"), "closed") }
t("reboot after") { Sim.reset(); def z = Sim.zone("Z", 30); Sim.forecast(25, 0); Sim.to(4, 0); z.jobs.clear(); Clock.now = Clock.at(23, 7, 0); z.systemStartHandler(null); Clock.mins(1); ok("overrun closed", [V(z).currentValue("valve"), phase(z)], ["closed", "idle"]) }
t("done mid-cycle") { Sim.reset(); def z = Sim.zone("Z", 30); Sim.forecast(25, 0); Sim.to(4, 0); z.updated(); Sim.parent.updated(); Sim.to(5, 29); ok("Done keeps going", V(z).currentValue("valve"), "open"); Sim.to(5, 31); ok("Done still ends", V(z).currentValue("valve"), "closed") }
t("lost close timer") { Sim.reset(); def z = Sim.zone("Z", 30, [normalMinutes: 32L]); Sim.forecast(25, 0); Sim.to(3, 40); z.jobs.remove("cycleTimer")
    Sim.to(4, 1); ok("not closed early", V(z).currentValue("valve"), "open"); Sim.to(4, 8); ok("backup closes", [V(z).currentValue("valve"), phase(z)], ["closed", "idle"])
    ok("backup logged", Lg.warns.any { it.contains("overdue to finish") }, true); Clock.mins(6); ok("backup stops when idle", z.jobs.containsKey("backupCheck"), false) }
t("lost verify timer") { Sim.reset(); def z = Sim.zone("Z", 30, [normalMinutes: 10L]); V(z).deadClose = true; Sim.forecast(25, 0); Sim.to(3, 40); Clock.mins(0.2); ok("closing", phase(z), "closing")
    z.jobs.remove("verifyClosed"); V(z).deadClose = false; Clock.mins(12); ok("backup finishes closing", [V(z).currentValue("valve"), phase(z)], ["closed", "idle"]) }
t("Done fails mid-cycle") { Sim.reset(); def z = Sim.zone("Z", 30, [normalMinutes: 30L]); Sim.forecast(25, 0); Sim.to(3, 40); def st = z.getBinding().settings.startTime
    z.getBinding().settings.startTime = "bad"; def threw = false; try { z.updated() } catch (Exception e) { threw = true }
    ok("Done failed", threw, true); ok("close timer gone", z.jobs.containsKey("cycleTimer"), false); Sim.to(4, 8); ok("still closes", [V(z).currentValue("valve"), phase(z)], ["closed", "idle"]) }
t("backup leaves a normal cycle alone") { Sim.reset(); def z = Sim.zone("Z", 30); Sim.forecast(25, 0); Sim.to(6, 0); ok("one open, one close", V(z).cmds, ["open", "close"]); ok("no overdue warning", Lg.warns, []) }
t("status after buttons") { Sim.reset(); def z = Sim.zone("Z", 80), y = Sim.zone("Y", 80); def text = { it.mainPage(); it.page.join("\n") }
    z.appButtonHandler("waterNow"); ok("starting", text(z).contains("Starting soon"), true); ok("no false wait", text(z).contains("Waiting for another"), false)
    Clock.mins(1); ok("then watering", text(z).contains("Watering since"), true); y.appButtonHandler("waterNow"); Clock.mins(1); ok("real wait", text(y).contains("Waiting for another zone"), true) }
t("old wording") { Sim.reset(); def z = Sim.zone("Z", 80); z.getBinding().getVariable("atomicState").lastReason = "started by hand"; z.mainPage(); def p = z.page.join("\n"); ok("reworded", [p.contains("Started manually"), p.contains("by hand")], [true, false]) }
t("capitals") { Sim.reset(); def z = Sim.zone("Z", 30); def lower = { z.mainPage(); z.page.find { it.contains("columns:2") }.findAll(/min-width:0'>(?:<b>)?([a-z][^<]*)/) }
    ok("all capitals before", lower(), []); Sim.forecast(39, 0); Sim.to(9, 0); ok("all capitals after", lower(), []) }
t("rain defaults by region") { Sim.reset(); def ps = Sim.parent.getBinding().settings; ps.rainLimit = null; ps.hotRainLimit = null
    ok("mm", [Sim.parent.rainLimitSetting(), Sim.parent.hotRainLimitSetting()], [5.0, 10.0]); Sim.parent.getBinding().setVariable("location", [timeZone: Clock.tz, temperatureScale: "F"])
    ok("inches", [Sim.parent.rainLimitSetting(), Sim.parent.hotRainLimitSetting()], [0.2, 0.4]); Sim.weather.set("rainToday", 0.1, "in"); Sim.parent.mainPage(); ok("no unit warning", Sim.parent.page.any { it.contains("Check they suit it") }, false) }
t("release details agree") { def mt = new File(root, "packageManifest.json").text, field = { txt, k -> (txt =~ /"${k}": "([^"]*)"/).collect { it[1] } }
    def m = [version: field(mt, "version")[0], apps: [field(mt, "name"), field(mt, "namespace"), field(mt, "location")].transpose().collect { [name: it[0], namespace: it[1], location: it[2]] }]; ok("two apps", m.apps.size(), 2)
    m.apps.each { a -> def src = new File(root, a.location.tokenize("/")[-1]).text
        ok("name", src.contains("name:           \"${a.name}\""), true); ok("namespace", src.contains("namespace:      \"${a.namespace}\""), true); ok("import link", src.contains(a.location), true)
        ok("version", src.contains("APP_VERSION = \"${m.version}\"") && src.contains("* Version: ${m.version}"), true) }
    def ps = new File(root, "IrrigationManager_Parent.groovy").text, cs = new File(root, "IrrigationManager_Zone_Child.groovy").text
    ok("parent adds this child", ps.contains("appName:   \"${m.apps[1].name}\""), true); ok("child names this parent", cs.contains("parent:         \"dJOS:${m.apps[0].name}\""), true) }
def on = { int mo, int d, int h -> def c = Calendar.getInstance(Clock.tz); c.clear(); c.set(2027, mo - 1, d, h, 0, 0); Clock.now = c.timeInMillis }
def north = [winterMode: "dates", winterStartMonth: "10", winterStartDay: 15L, winterEndMonth: "5", winterEndDay: 1L]
def south = [winterMode: "dates", winterStartMonth: "6", winterStartDay: 1L, winterEndMonth: "9", winterEndDay: 1L]
t("winter dates") {
    [[north, [[10, 14, false], [10, 15, true], [12, 31, true], [1, 1, true], [4, 30, true], [5, 1, false], [7, 1, false]]],
     [south, [[5, 31, false], [6, 1, true], [7, 15, true], [8, 31, true], [9, 1, false], [1, 1, false]]],
     [[winterMode: "on"], [[1, 1, true], [7, 1, true]]], [[winterMode: "off"], [[1, 1, false], [7, 1, false]]], [[:], [[1, 1, false]]],
     [[winterMode: "dates"], [[1, 1, false]]], [north + [winterEndMonth: "2", winterEndDay: 31L], [[1, 1, false]]], [north + [winterEndMonth: "10", winterEndDay: 15L], [[1, 1, false]]]
    ].each { c -> Sim.reset(c[0]); c[1].each { d -> on(d[0], d[1], 12); ok("winter ${c[0]} ${d}", Sim.parent.wateringHold().winter as boolean, d[2]) } } }
t("hemisphere suggestions") { [["south", -33.9, "June|1|September|1"], ["north", 41.9, ""], [null, null, ""], [null, 0, ""]].each { c -> Sim.latitude = c[1]; Sim.reset(); ok("hub ${c[1]}", Sim.parent.hubHemisphere(), c[0]) }
    Sim.latitude = -33.9; Sim.reset(winterMode: "dates"); Sim.parent.winterPage(); ok("asks for hemisphere", Sim.parent.page.any { it.contains("Choose your hemisphere") }, true)
    Sim.reset([hemisphere: "north"] + north); Sim.parent.winterPage(); ok("shows dates", Sim.parent.page.any { it.contains("from <b>15 October</b> until <b>1 May</b>") }, true)
    Sim.parent.mainPage(); ok("summary", Sim.parent.page.any { it.contains("Shutdown from 15 October until 1 May") }, true)
    Sim.reset(); Sim.parent.mainPage(); ok("unused", Sim.parent.page.any { it.startsWith("href|") && it.contains("Not in use") }, true); Sim.parent.winterPage() }
t("winter shutdown on") { Sim.reset(winterMode: "on"); def z = Sim.zone("Z", 10); z.getBinding().settings.soilSensor.lastActivity = new Date(0); Sim.forecast(25, 0); Sim.to(3, 40)
    ok("no watering, no sensor alerts", [V(z).cmds, Sim.phone.msgs], [[], []]); z.mainPage(); def p = z.page.join("\n"); ok("zone says so", p.contains("<b>Winter shutdown</b>") && p.contains("None during winter shutdown") && p.contains("Water now still works"), true)
    def d = dash(); ok("dash says so", d.contains("Not watering automatically: winter shutdown is on") && d.contains(">Winter shutdown<") && d.contains("After winter shutdown"), true)
    z.appButtonHandler("waterNow"); Clock.mins(5); ok("manual still opens", V(z).currentValue("valve"), "open") }
t("winter reminders") { Sim.reset(north); on(10, 14, 9); Sim.parent.winterCheck(); ok("none early", Sim.phone.msgs.size(), 1); Sim.phone.msgs.clear(); Sim.parent.winterCheck(); ok("quiet", Sim.phone.msgs, [])
    on(10, 15, 9); Sim.parent.winterCheck(); Sim.parent.winterCheck(); ok("start once", Sim.phone.msgs.size() == 1 && Sim.phone.msgs[0].contains("has started, until 1 May"), true)
    Sim.phone.msgs.clear(); on(5, 1, 9); Sim.parent.winterCheck(); Sim.parent.winterCheck(); ok("end once", Sim.phone.msgs.size() == 1 && Sim.phone.msgs[0].contains("has ended"), true) }
def frost = [freezeEnabled: true, freezeLimit: 3.0, lowAttribute: "low", lowUpdatedAttribute: "poll"]
[[3, null, false], [3.1, null, true], [-10, null, false], [8, 3.0, false], [8, 12, true], [null, 12, true], [null, 2, false], [null, null, false]].each { c -> t("frost ${c}") {
    Sim.reset(frost); def ps = Sim.parent.getBinding().settings; ps.lowDevice = Sim.weather; def o = Sim.dev("Out"); if (c[1] != null) { ps.outdoorSensor = o; o.set("temperature", c[1]) }
    def z = Sim.zone("Z", 30); if (c[0] != null) { Clock.runTo(Clock.at(23, 0, 20)); Sim.weather.set("low", c[0], "°C") }; Sim.forecast(12, 0); o.lastActivity = new Date(Clock.at(23, 3, 0)); Sim.to(3, 40)
    ok("frost ${c}", V(z).cmds, c[2] ? ["open"] : []); if (!c[2]) ok("frost told ${c}", Sim.phone.msgs.size(), 1)
    if (c[0] == null && c[1] == null) ok("no temperature is an alert", Sim.phone.msgs[0].contains("no up to date temperature"), true); dash(); z.mainPage(); Sim.parent.winterPage() } }
t("old readings don't count") { Sim.reset(frost); def ps = Sim.parent.getBinding().settings; ps.lowDevice = Sim.weather; Sim.weather.set("low", 15, "°C"); Sim.weather.set("poll", "old"); def o = Sim.dev("Out"); ps.outdoorSensor = o; o.set("temperature", 15)
    def z = Sim.zone("Z", 30); Sim.to(3, 40); ok("stale temps skip", V(z).cmds, []) }
t("cold partway") { [false, true].each { manual -> Sim.reset(frost + [lowAttribute: null]); def ps = Sim.parent.getBinding().settings, o = Sim.dev("Out"); ps.outdoorSensor = o; o.set("temperature", 8); Sim.parent.updated()
    def z = Sim.zone("Z", 30), y = Sim.zone("Y", 30); Sim.forecast(12, 0); o.set("temperature", 7)
    if (manual) { z.appButtonHandler("waterNow") } else Sim.to(3, 40); Clock.mins(1); o.set("temperature", 2); Clock.mins(2)
    ok("cold stops automatic only ${manual}", V(z).currentValue("valve"), manual ? "open" : "closed")
    if (!manual) { ok("cold message", Sim.phone.msgs[0].contains("too cold, stopped after"), true); ok("queued zone dropped", [V(y).cmds, phase(y)], [[], "idle"]) } } }
t("freeze reminder") { Sim.reset(frost); Sim.parent.getBinding().settings.lowDevice = Sim.weather; Sim.weather.set("low", 0, "°C"); Sim.forecast(5, 0); Sim.to(9, 0); Sim.parent.winterCheck(); Sim.parent.winterCheck(); ok("freeze reminder once", Sim.phone.msgs.count { it.contains("freezing minimum of 0 °C") }, 1) }
t("off by default") { Sim.reset(); Sim.weather.set("low", -20, "°C"); ok("no hold", Sim.parent.wateringHold().held, false); ok("nothing scheduled", Sim.parent.jobs.containsKey("winterCheck"), false) }
t("imperial") { Sim.scale = "F"; try {
    // 0.5 gal/h is 115.5 cubic inches over 12 x 18 inches: 0.53 in/h, so 0.9 in takes 101 minutes
    [[[wateringType: "dripline"], 100, 50, "about 1.07 in."], [[wateringType: "drippers"], 135, 70, "2 gal per plant"], [[wateringType: "rotors"], 110, 55, "1 in."], [[wateringType: "sprays"], 35, 20, "3 in. ⚠️ That is much more"],
     [[wateringType: "sprays", measuredRate: 0.9], 60, 30, "1.8 in."], [[wateringType: "other"], 120, 60, "depth in inches by 4"]].each { c -> Sim.reset(); def z = Sim.zone("Z", 30, c[0]); z.mainPage(); def p = z.page.join("\n")
        ok("imperial ${c[0]}", p.contains(c[3]), true); ok("no metric ${c[0]}", (p =~ /\bmm\b|litre|\(cm\)|L\/h/).find(), false); z.appButtonHandler("useRecommended"); ok("imperial ${c[0]} minutes", [z.getBinding().settings.normalMinutes, z.getBinding().settings.hotMinutes], [c[1], c[2]]) }
    Sim.reset(freezeEnabled: true, hotTemperature: null); ok("F defaults", [Sim.parent.hotTemperatureSetting(), Sim.parent.freezeLimitSetting()], [90.0, 37.0])
    Sim.weather.set("forecastHigh", 25, "°C"); Sim.parent.mainPage(); ok("scale warning", Sim.parent.page.any { it.contains("in °C, but your hub uses °F") }, true)
    } finally { Sim.scale = "C" } }
t("no scale warning when they match") { Sim.reset(); Sim.weather.set("forecastHigh", 25, "°C"); Sim.parent.mainPage(); ok("match", Sim.parent.page.any { it.contains("but your hub uses") }, false) }
t("closed by hand") { Sim.reset(); def z = Sim.zone("Z", 30); Sim.forecast(25, 0); Sim.to(4, 0); V(z).set("valve", "closed"); Clock.mins(2); ok("hand close", phase(z), "idle"); ok("not reopened", V(z).cmds.count("open"), 1); ok("early msg", Sim.phone.msgs[0].contains("closed early, after 30 min"), true) }
t("buttons") { Sim.reset(); def z = Sim.zone("Z", 80); z.appButtonHandler("waterNow"); Clock.mins(5); ok("water now", V(z).currentValue("valve"), "open"); z.appButtonHandler("stopNow"); Clock.mins(1); ok("stop", [V(z).currentValue("valve"), phase(z)], ["closed", "idle"]) }
t("pause") { Sim.reset(); def z = Sim.zone("Z", 30, [paused: true]); Sim.forecast(25, 0); Sim.to(4, 0); ok("paused", V(z).cmds, []); ok("label", z.getBinding().getVariable("app").label, "Z (Paused)") }
t("names") { Sim.reset(); def z = Sim.zone("Irrigation Valve", 30); def a = z.getBinding().getVariable("app"); ok("default", a.label, "Irrigation Valve")
    z.getBinding().settings.zoneName = "Back Yard"; z.updated(); ok("edited", a.label, "Back Yard"); z.getBinding().settings.zoneName = ""; z.updated(); ok("cleared", a.label, "Irrigation Valve"); ok("cron", z.cron[0], "0 30 3 * * ?") }
t("uninstall") { Sim.reset(); def z = Sim.zone("Z", 30); Sim.forecast(25, 0); Sim.to(4, 0); z.uninstalled(); ok("uninstall closes", V(z).currentValue("valve"), "closed") }
t("two days") { Sim.reset(); def z = Sim.zone("Z", 30); Sim.forecast(25, 0); Sim.to(6, 0); ok("day 1", V(z).cmds.size(), 2) }
t("pages") { Sim.reset(); def z = Sim.zone("Z", 30); Sim.forecast(39, 2.5); Sim.weather.set("tile", "<b>x</b>"); Sim.to(4, 0)
    Sim.parent.mainPage(); def p = Sim.parent.page.join("\n"); ok("attr list", p.contains("forecastHigh (39 °C)"), true); ok("no html tile", p.contains("<b>x"), false); ok("unit", p.contains("at or above (mm)"), true)
    ok("summary", p.contains("Now watering:</b> Z<br>"), true); z.mainPage(); ok("valve locked", z.page.any { it.startsWith("valve|") }, false); ok("stop button", z.page.any { it.startsWith("stopNow") }, true)
    Sim.to(6, 0); z.mainPage(); ok("water button", z.page.any { it.startsWith("waterNow") }, true); ok("valve unlocked", z.page.any { it.startsWith("valve|") }, true); ok("preview", z.page.join("\n").contains("Water for 120 min (dry soil"), true)
    Sim.parent.getBinding().settings.rainAttribute = "pop"; Sim.parent.getBinding().getVariable("state").rainUnit = "mm"; Sim.weather.set("pop", 20, "%"); Sim.parent.mainPage(); ok("unit warning", Sim.parent.page.join("\n").contains("limits were set for <b>mm"), true) }
t("panel") { Sim.reset(); def z = Sim.zone("Z", 30); z.mainPage(); def p = z.page.join("\n")
    ok("never", p.contains("<b>Never</b>"), true); ok("tomorrow", p.contains("Tomorrow at 3:30"), true); ok("no reading", p.contains("No reading"), true)
    Sim.forecast(39, 2.5); z.mainPage(); p = z.page.join("\n"); ok("today", p.contains("Today at 3:30"), true)
    Sim.to(9, 0); z.mainPage(); p = z.page.join("\n")
    ["Wed 23 Dec 2026, 3:30", "for 120 min", "dry soil and a very hot day", "<b>39 °C</b>", "<b>Yes</b>, from 30 °C", "<b>2.5 mm</b>, skips at or above 10 mm", "<b>30%</b>, waters at or below 35%", "Wed 23 Dec 2026, 12:30", "Closed (Z)"].each { ok("panel has ${it}", p.contains(it), true) }
    z.getBinding().settings.putAll([paused: true, hotEnabled: false, ignoreRain: true]); z.mainPage(); p = z.page.join("\n")
    ["None, this zone is paused", "Top up is turned off", "ignored by this zone"].each { ok("panel has ${it}", p.contains(it), true) }
    Sim.reset(tempDevice: null, rainDevice: null); z = Sim.zone("Z", 30); z.getBinding().settings.soilSensor.st.clear(); z.mainPage(); p = z.page.join("\n")
    ["Not set up in the parent app", "<b>Unknown</b>"].each { ok("panel has ${it}", p.contains(it), true) } }
// type settings, recommended normal and hot minutes, text expected for a 120 min setting
[[[wateringType: "dripline"], 100, 50, "about 26.7 mm"], [[wateringType: "dripline", rowSpacing: 30.0], 60, 30, "44.4 mm. ⚠️ That is much more"],
 [[wateringType: "dripline", rowSpacing: 0.0], 100, 50, "26.7 mm"], [[wateringType: "drippers"], 135, 70, "about 8 L per plant"],
 [[wateringType: "rotors"], 115, 55, "about 24 mm"], [[wateringType: "sprays"], 35, 15, "80 mm. ⚠️ That is much more"],
 [[wateringType: "rotors", measuredRate: 5.0], 270, 135, "10 mm. ⚠️ That is much less"], [[wateringType: "other", measuredRate: 0.5], 480, 480, "much less"],
 [[wateringType: "other"], 120, 60, "straight-sided containers"], [[:], 120, 60, null]].each { c -> t("type ${c[0]}") {
    Sim.reset(); def z = Sim.zone("Z", 30, c[0]); def cfg2 = z.getBinding().settings; z.mainPage(); def p = z.page.join("\n")
    if (c[3]) ok("${c[0]} text", p.contains(c[3]), true) else ok("no advice without a type", p.contains("Recommended"), false)
    ok("${c[0]} unchanged until pressed", [cfg2.normalMinutes, cfg2.hotMinutes], [120, 60])
    z.appButtonHandler("useRecommended"); ok("${c[0]} minutes", [cfg2.normalMinutes, cfg2.hotMinutes], [c[1], c[2]]); z.mainPage() } }
def proj = { z -> z.mainPage(); (z.page.join("\n") =~ /Projected watering<\/div><div[^>]*>(.*?)<\/div>/)[0][1] }
t("projection") { Sim.reset(); def z = Sim.zone("Z", 50, [hotEnabled: false]); def soil = z.getBinding().settings.soilSensor
    ok("learning", proj(z).startsWith("Learning"), true)
    // Starts 22 Dec 8 PM at 50% and loses 1% every 4 hours (6% a day)
    // 44% at 8 PM on the 23rd reaches 35% 1.5 days later, 8 AM on the 25th. The next check is 3:30 AM on the 26th.
    6.times { Clock.mins(239); soil.set("humidity", 50 - it - 1); Clock.mins(1) }; Clock.mins(1)
    ok("44% at 6% a day", proj(z).startsWith("<b>About Sat 26 Dec, 3:30"), true); ok("6% rate", proj(z).contains("about 6% a day"), true)
    z.updated(); ok("survives Done", proj(z).contains("Sat 26 Dec"), true)
    z.getBinding().settings.startTime = "09:00"; ok("later check same day", proj(z).startsWith("<b>About Fri 25 Dec, 9:00"), true); z.getBinding().settings.startTime = "03:30"
    soil.set("humidity", 80); Clock.mins(200); ok("rate kept after wetting", proj(z).contains("a day)"), true); ok("80% is later", proj(z).contains("Fri 1 Jan"), true)
    ok("readings restarted", z.getBinding().getVariable("atomicState").soilReadings.size() <= 2, true)
    26.times { Clock.mins(60); soil.set("humidity", 80); soil.lastActivity = new Date(Clock.now) }; ok("not drying", proj(z).contains("not drying"), true)
    soil.set("humidity", 35); ok("dry now", proj(z).contains("unless enough rain"), true)
    z.getBinding().settings.hotEnabled = true; soil.set("humidity", 55); ok("hot note", proj(z).contains("Sooner"), true)
    soil.lastActivity = new Date(Clock.now - 90000000L); ok("stale", proj(z).startsWith("Unknown"), true)
    def other = Sim.dev("New"); other.set("humidity", 50); z.getBinding().settings.soilSensor = other; z.updated(); ok("new sensor relearns", proj(z).startsWith("Learning"), true)
    z.getBinding().settings.paused = true; ok("paused", proj(z).startsWith("None, this zone is paused"), true) }
t("projection busy") { Sim.reset(); def z = Sim.zone("Z", 30); z.appButtonHandler("waterNow"); Clock.mins(2); ok("busy", proj(z), "Worked out after this watering") }
t("dashboard") { Sim.reset(); ok("hidden with no zones", dash(), null)
    def a = Sim.zone("Alpha", 30, [normalMinutes: 30L]), b = Sim.zone("beta", 30, [normalMinutes: 30L]), c = Sim.zone("Gamma", 80, [paused: true]); def d = dash()
    ["Nothing is watering", "rain ⚠️ no reading", "Never", "30%", "35%", "Tomorrow at 3:30", "Paused"].each { ok("dash ${it}", d.contains(it), true) }
    ok("sorted", d.indexOf(">Alpha<") < d.indexOf(">beta<") && d.indexOf(">beta<") < d.indexOf(">Gamma"), true)
    Sim.forecast(39, 7); Sim.to(3, 31); d = dash()
    ["Now watering:</b> Alpha, 1 waiting", "39 °C (very hot day)", "7 mm (not enough to skip, limit 10 mm)", "Watering since 3:30", ", until 4:30", "Waiting for another zone", "Forecast updated Wed 23 Dec 2026, 12:30"].each { ok("dash ${it}", d.contains(it), true) }
    Sim.to(8, 0); d = dash(); ok("dash last watered", d.contains("Wed 23 Dec 2026, 3:30"), true); ok("dash reason", d.contains(">Dry soil and a very hot day: soil 30%, max 39 °C, rain 7 mm<"), true); ok("dash both done", d.contains("Nothing is watering"), true)
    Sim.weather.set("rainToday", 10, "mm"); ok("dash rain skip", dash().contains("10 mm (enough to skip watering)"), true)
    V(a).deadClose = true; a.appButtonHandler("waterNow"); Clock.mins(2); a.appButtonHandler("stopNow"); Clock.mins(10); d = dash()
    ok("dash fault", d.contains("⚠️ 1 needs attention") && d.contains("has not confirmed it is closed"), true)
    b.getBinding().settings.valve = null; b.getBinding().settings.soilSensor = null; Sim.parent.kids << new Object() { def id = 9; def label = null }
    d = dash(); ok("dash broken zone", d.contains("New zone") && d.contains("Could not read this zone: groovy.lang.MissingMethodException"), true) }
t("silent zone") { Sim.reset(); Sim.parent.kids << new Object() { def id = 9; def label = "Quiet"; Map dashboardRow() { null } }; ok("returned nothing", dash().contains("returned nothing"), true); ok("logged", Lg.warns.any { it.contains("could not read zone Quiet") }, true) }
t("versions") { Sim.reset(); def z = Sim.zone("Z", 30); z.mainPage(); Sim.parent.mainPage(); ok("zone version", z.page.any { it.contains("version 1.8.0") }, true); ok("parent version", Sim.parent.page.any { it.contains("version 1.8.0") }, true) }
t("dashboard, no weather") { Sim.reset(tempDevice: null, rainDevice: null); Sim.zone("Z", 30); ok("dash not set up", dash().contains("maximum not set up, rain not set up"), true) }
println "${pass} passed, ${fail} failed"
System.exit(fail ? 1 : 0)
