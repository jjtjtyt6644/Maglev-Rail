<p align="center">
  <img src="logo.png" width="160" alt="Maglev Rail logo">
</p>

<h1 align="center">Maglev Rail</h1>

<p align="center">
  A <b>Create</b> addon that builds whole <b>maglev railway networks</b> for you - stations, floating bullet trains,<br>
  elevated guideway, autopilot, departure boards and a phone journey planner. NeoForge 1.21.1.
</p>

<p align="center">
  <img alt="Minecraft" src="https://img.shields.io/badge/Minecraft-1.21.1-62b47a">
  <img alt="Loader" src="https://img.shields.io/badge/NeoForge-21.1.x-e8792b">
  <img alt="Create" src="https://img.shields.io/badge/Create-6.0-f0c040">
  <img alt="License" src="https://img.shields.io/badge/license-MIT-lightgrey">
</p>

<p align="center">
  <img src="docs/train.png" alt="The maglev train: side view and top view">
</p>

---

## What it does

Stand somewhere, press **N**, click **Build here**. A few minutes later you have a working maglev network:

- **Maglev Interchange** - the first station has 3 main-line tracks straight ahead plus branches curving **left and right**, each with its own stations and terminus. Up to **16 trains**, and **you choose the service**: local or express on each main-line platform, how many branches go left and how many right, where they split off the main line and how many stations each branch gets (10+ trains need a strong PC/server).
- **Floating bullet trains** of **2-8 cars**, styled after Japan's L0 Series: long nose, big windows, walk-through gangways, seats and doors that open at every stop.
- **Fast building**: all trains appear at the interchange right away, several lines are laid at once, and the builder slows itself down whenever the server gets busy. The **Build** tab shows a checklist of what's being built now (main line, each branch, km and stations) with time left.
- An **elevated guideway** with magnet coils, glowing guide strips and piers, laid piece by piece across any terrain (it survives restarts).
- **Autopilot**: press **Start** and every train runs back and forth on its own, with a fixed stop time at each station. Up to 360 km/h.
- **Night service like a real metro**: warnings 20, 15, 10 and 5 minutes before closing; at 23:00 every train finishes its trip and parks at Maglev Interchange; boards and platform screens show *Service closed*; warnings before opening and the trains run again at 06:00 (can be switched off in Settings).
- **Driver's cab** behind its own door (stays shut at stations) with a cushioned driver's seat; roomier cars with ceiling lights, luggage racks and overhead screens.

## Edit your line after building

The **Build** tab opens on **Edit your line** once a line exists:

| | |
|---|---|
| **Train cars** `-` / `+` | Change train length **live** - platforms grow to fit and the trains set off again by themselves |
| **+ Add station** | One more station at the end of the line |
| **+4 km** | Extend the line (new stations get fresh names) |
| **Stop all / Resume** | Stops every train and **keeps them stopped** until you resume |
| **To start** | Sends every train back to the interchange and parks it |
| **Repair** | Finds and rebuilds any broken bits of track |
| **Rebuild** | Deletes all tracks and trains and builds the line again in the same place (with your current plan) |
| **Remove line** | Deletes it all |

Rename any station in the **Stations** tab; speed and stop time are in **Settings**. Running trains pick up every change.

## Choose your services

The **Build** tab has a **Services** card with a live diagram of your plan:

| | |
|---|---|
| **Main line** P1 / P2 / P3 | Click to switch each platform between **Local** (stops everywhere) and **Express** (skips every other station) |
| **Branches left / right** | 0-13 branches on each side (16 trains in all) |
| **Branches split after** | How far from the interchange the branches run beside the main line before they bend away |
| **Stations per branch** | 2-24 stations on every branch (the branch grows to fit them) |
| **Branch length** | Automatic (about 3/4 of the main line) or any length in km |

**Preview route** shows the branches too (sparks), and in the **Trains** tab you can click any station to make a train - branch trains included - stop there or pass through.

More choices (3.9):

| | |
|---|---|
| **Running** P1 / P2 / P3 | Switch a main-line train on or off (off = it parks at the interchange) |
| **Left from / Right from** | The main-line station each side's branches leave from: they run beside the main line, stop there (change trains) and bend away |
| **Branch stations** | Name every branch's stops and terminus before you build |
| **Settings → Service hours** | When the last and first trains run, and rush hour: extra expresses in the morning and evening |
| **Stations tab** | Distances along the line, ◐ station themes (classic, glass, brick, japanese, dark) and a **Timetable** book per station |
| **Network tab** | Rides, busiest stations and punctuality per platform |

## Plan a line

Before building (or before a Rebuild) set: **length** (any), **stations** (any number - the line grows to fit), **train cars**, **direction** (east/south/west/north or the way you face), **curves** (left/right bends between stations) and the **services** above. Name every station, then **Preview route** draws the whole line as glowing particles and checks the terrain.

## For passengers

- 📱 **Maglev Phone** - every player gets one. Lock screen, home screen and apps: **Service Status** (every line, service hours, night break countdown), **Journeys** (live departures + plan a trip: which platform, when it leaves, ride time), **Live Map**, **Trains**, **Find** (compass to any station), **Alerts** (wakes you one stop before and at your stop), **Stats**, **Weather**, **Settings**. Notifications when your train is about to leave.
- 📋 **Departure boards** - a giant board on every footbridge and a small one on each platform.
- 📺 **Train screen** - while riding: your train, next stop, arrival time and speed. **Platform screens** show when the next train arrives and a doors-closing countdown.
- 🔊 Maglev hum, arrival chimes and door pings. 🏆 Ride stats and achievements.
- 🎯 Trains stop **centred** on the platform in both directions - no long walks.

## Built to last

- 🛠️ **Network guardian**: keeps Create's track network whole - stuck trains are spotted within seconds, broken track is rebuilt and relinked by itself, and chunks ahead of every train are loaded - without lagging the server
- 🏗️ **Pillars always reach the ground** - the line never floats over valleys or water
- 🌱 **Remove line puts the ground back** exactly as it was before the line was built

- 💥 **Explosion-proof** guideway and stations (creepers, TNT, ghasts, withers) - can be switched off
- 🛡️ **Autopilot watchdog** fixes trains that lose their schedule or driver
- 🧹 Nothing falls onto the track; loose items are swept off
- 🪶 **Lite mode** for slower PCs and big servers
- 🔄 Built-in **update checker** with one-click updates

## Commands

Operators only (permission level 2), except `/maglev`, `/maglev phone` and `/maglev alert`. Every button in the window runs one of these.

| Command | What it does |
|---|---|
| `/maglev` | Opens the Maglev window (press **N**) |
| `/maglev build [stations]` | Builds the planned line where you stand |
| `/maglev start` | Starts every train on autopilot |
| `/maglev halt` / `resume` / `return` | Stop all (stays stopped) / resume / send all trains back to the start |
| `/maglev cars <2-8>` | Change the train length of the running line |
| `/maglev addstation` / `more` | Add a station at the end / extend 4 km |
| `/maglev rebuild confirm` | Delete everything and build the line again |
| `/maglev remove confirm` | Delete the line |
| `/maglev check` | Repair the line (stand next to the track) |
| `/maglev rename <n> <name>` | Rename station number *n* |
| `/maglev plan km\|stations\|cars\|dir\|curves\|branches\|trains\|name\|preview` | Plan the next line |
| `/maglev plan express <1-3> true\|false` | Make a main-line platform express or local |
| `/maglev plan left\|right <n>` | Branches on each side |
| `/maglev plan split <metres>` / `branchstops <n>` / `branchkm <km, 0 = auto>` | Where branches split off, their stations and length |
| `/maglev plan from left\|right <station>` / `branchname <platform> <n> <name>` | Where a side's branches leave the main line; branch station names |
| `/maglev hours <close> <open>` | The night break (whole hours, Minecraft time) |
| `/maglev rush on\|off` / `rush express <1-3> true\|false` / `rush morning\|evening <hour>` / `rush length <hours>` | Rush hour |
| `/maglev service <1-3> on\|off` | Switch a main-line train on or off |
| `/maglev theme <classic\|glass\|brick\|japanese\|dark> <station>` | Station look |
| `/maglev timetable [station]` | Timetable book + copy link (everyone) |
| `/maglev network reset` | Reset the dashboard counters |
| `/maglev schedule <platform> <station> stop\|skip` | Make a train stop at / skip a station |
| `/maglev speed\|manualspeed\|accel\|wait` | Settings |
| `/maglev phone` / `alert <station>` | Journey planner / stop alert (everyone) |
| `/maglev status` | Debug info for every train |

## Install

1. **NeoForge 1.21.1**, **Create 6.0+**, **Alex's Caves 2.0+** (with Citadel - the guideway uses its magnet blocks).
2. Download `maglevrail-1.21.1-x.x.x.jar` from [Releases](../../releases/latest) (or Modrinth).
3. Put it in the `mods` folder on the **server and every client**.

> **Note:** riding *minecarts* on Alex's Caves' own magnetic levitation rails is a separate Alex's Caves bug. That's fixed by a different small mod, **[Maglev Rails Fix](https://github.com/jjtjtyt6644/Maglev-Rail-Fix)** - optional, and it works fine next to this one.

## Config

`serverconfig/maglevfix-server.toml` in each world (also editable in the Settings tab): top speed, manual driving speed, acceleration, stop time, train colour, sounds, auto-seat, info screens, explosion-proof line, Lite mode, longest line allowed.

## Building from source

```bash
git clone https://github.com/jjtjtyt6644/Maglev-Rail.git
cd Maglev-Rail
python tools/gen_maglev.py src/main/resources docs/train.png   # regenerate the train/guideway pieces
./gradlew build
```

Needs Java 21. Train and guideway designs live in `tools/gen_maglev.py`.

## Credits

Built for **Create** (Creators of Create) and **Alex's Caves** (AlexModGuy and team). Unofficial addon, not affiliated with either.

## License

[MIT](LICENSE)
