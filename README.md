<p align="center">
  <img src="logo.png" width="160" alt="Maglev Rail logo">
</p>

<h1 align="center">Maglev Rail</h1>

<p align="center">
  Fast, floating maglev trains for <b>Create</b> + <b>Alex's Caves</b> on <b>NeoForge 1.21.1</b>.<br>
  One command builds a station, a 4-car bullet train and kilometres of elevated guideway. Hop in and let it drive.
</p>

<p align="center">
  <img alt="Minecraft" src="https://img.shields.io/badge/Minecraft-1.21.1-62b47a">
  <img alt="Loader" src="https://img.shields.io/badge/NeoForge-21.1.x-e8792b">
  <img alt="Create" src="https://img.shields.io/badge/Create-6.0-f0c040">
  <img alt="License" src="https://img.shields.io/badge/license-MIT-lightgrey">
</p>

<p align="center">
  <img src="docs/train.png" alt="The 4-car maglev: side view and top view">
</p>

---

## ✨ Features

- 🖥️ **Maglev window**: press **N** (or type `/maglev`) for a Magma-style window that grows with your screen, with scrolling pages:
  - **Line**: build, extend, pause and repair, with a progress bar
  - **Train**: start the autopilot, and see live status for every train
  - **Stations**: rename and teleport to stations
  - **Settings**: top speed, manual driving speed, acceleration, stop time and the speed boost
  - **Guide**: step-by-step help
  - **Updates**: version check and one-click updates from GitHub
- 🚄 **One-click line**:
  - a start station with a canopy and a station block that's already bound to the track
  - a **5-wide bullet train of 2 to 8 cars** (4 cars = 121 blocks) styled after Japan's L0 Series: a long tapered nose, floor-to-ceiling windows, a glass roof strip and two seat rows
  - an **elevated U-shaped guideway** with alternating blue/red magnet coils, glowing guide strips and piers
  - **8 km built automatically**, with terrain loaded first so no piece is ever skipped. It keeps going after a restart.
- 🚉 **Maglev Interchange - 5 trains**: `/maglev build` makes the first station an interchange with **5 platforms**: 3 main-line tracks straight ahead (local, express, local) plus a **branch curving left** (platform 4) and a **branch curving right** (platform 5), each with its own train and terminus. Switch branches off in the Build tab for a 3-track line
- ↪️ **Curves**: optional left/right bends on the main line between stations (real Create curved track + a curved guideway)
- 🔢 **Any number of stations**: `/maglev build <stations>` (default 5) - the line gets longer to fit them
- 🎯 **Trains stop centred** on shorter platforms in both directions (no more long walks to find the train)
- 🚦 **Start waits** until the whole line is built; change the train length of a running line from the Build tab
- 🪶 **Lite mode** (Settings): screens, boards and the phone update less often on slow PCs / big servers
- 🚃 **Train length 2–8 cars**: pick it in the Build tab; platforms grow to fit, and the mod raises Create's 128-block assembly limit so long trains work
- 💥 **Explosion-proof line**: creepers, TNT, ghasts and withers can't damage the guideway, piers or stations (switch in Settings)
- 🧭 **Build in any direction**: east, south, west, north, or the way you face (Build tab arrow button or `/maglev plan dir`)
- 🛡️ **Autopilot watchdog**: every 5 s it checks each train; a train that lost its schedule or reports *driver missing* is fixed on the spot
- 📱 **Maglev Phone** (item, every player gets one on first join, or craft glass pane + redstone + iron): a little phone with a lock screen, home screen and apps - **Journeys** (departures + trip planner), **Live Map** (every train and you on a line diagram), **Trains**, **Find** (compass to any station), **Alerts** (wakes you one stop before and at your stop), **Stats**, **Weather** and **Settings** (wallpapers, 24h clock). Notifications pop up when your train is about to leave. The Journeys app works like a UK rail app. It shows where you are (station, platform, or **which train you're on**, e.g. *P3 Local to Maglev West*), live **departures** from your station (platform, Local/Express, destination, time), and **Plan trip**: tap any station to see which platform and train to take, when it leaves and when you'll arrive. Works for everyone, not just operators.
- 🗓️ **Schedule editor**: in the Trains tab, click a station to make that train stop there or skip it (custom express patterns)
- 🛟 **Safety buttons**: *Stop all* (instant), *Resume*, and *To start* (returns every train to the first station and parks it; Start resumes). **Remove line** deletes the trains and clears the track piece by piece.
- 📐 **Line planner (Build tab)**: choose the length (1–64 km), the number of stations (2–12) and every station's name *before* building. **Preview route** draws the line as a glowing placeholder path with a light column at each station spot, and checks the terrain (water, deep cuts, high bridges). Impossible plans are refused.
- 🚆 **Trains tab**: every train (Train 1, 2, 3...) with its platform, Local/Express, live state, speed and position. Click one to see its full schedule with the current stop highlighted.
- 🛤️ **3 platforms per station**, like a real line: **Platform 1 Local** (every stop), **Platform 2 Express** (main stops only, its own colour), **Platform 3 Local** (runs the opposite way: it heads for the far end first, so a local comes from each direction). A footbridge with stairs connects all platforms
- 📋 **Departure boards**: a giant *Departures* board on every footbridge (train, destination, platform, due time), plus a board on each platform, live and sorted by the next train
- 🚉 **A station every 2 km**: stations are **named automatically** and work **in both directions**, and you can rename them in the window
- 🤖 **Autopilot**: press **Start** and the train shuttles **back and forth** between all stations, with a **fixed stop time** at each and **doors that open** at every stop. Running trains pick up new stations, names and stop times by themselves.
- 🚶 **Walk-through train**: covered gangways between cars, plus Create doors in every car end that you can open and close
- 📺 **Train screen**: while you ride, a display at the top of your screen shows which train you're on, the **NEXT STOP**, *arriving in 0:42*, the speed, and a ⚠ *please remain seated* warning. Every car also has glowing info screens on its end walls.
- 🚉 **Platform screen for everyone**: where the train is right now (*heading to Lodestone, 1.4 km to go*), when it reaches your platform, where it goes next, and a *doors close in 12 s* countdown while it's in
- 💺 **No slipping through walls**: Create can't hold a *standing* player inside a car at full speed, so above 30 b/s on autopilot anyone standing on the train's floor is sat down (people on the platform are never touched)
- 🧹 **Clean line**: sand and gravel above cuts become solid stone so nothing falls on the track, and loose items (seeds, loot) are swept off while building and by Repair
- 🗺️ **Live route map**: the Map tab shows the whole line, every station, and where each train is right now (direction and speed)
- 🔊 **Sounds**: a maglev hum that rises with speed, an arrival jingle, a doors-closing ping and a departure bell
- 🏆 **Ride stats and achievements**: distance, top speed, rides and stations visited, plus 7 achievements (Stats tab)
- 🎨 **Train colours**: Classic, Scarlet, Emerald, Sunset or Midnight for new trains
- 📍 **Xaero's Minimap**: one click posts every station as a waypoint you can add
- ⚙️ **Customisable**: speed, acceleration, stop time, colour, and switches for sounds, auto-seat and info screens
- 🔥 **Conductors that can't die**: Blaze Burners sit beside the cab controls, out of your way when you drive yourself
- ⚡ **Fast**: up to **100 blocks/s (360 km/h)** on autopilot, with manual driving capped (default 40) so standing players don't get left behind
- 🧲 **Floats**: hidden wheels and magnetic sparks under the train
- 🔧 **Alex's Caves fix**: magnetic levitation rails no longer freeze or fling minecarts on 1.21.1

## 🎮 Commands

Needs operator / cheats (permission level 2). Every button in the window runs one of these.

| Command | What it does |
|---|---|
| `/maglev` | Opens the window (or a clickable chat menu for players without the mod) |
| `/maglev plan km <n>` / `stations <n>` / `name <i> <name>` / `preview` | Plan the line before building |
| `/maglev phone` | Journey planner (anyone) |
| `/maglev schedule <platform> <station> stop\|skip` / `reset` | Edit a train's stops |
| `/maglev halt` / `resume` / `return` | Safety: stop all, resume, send all trains back to the start |
| `/maglev remove confirm` | Remove the line (trains + track) |
| `/maglev build` | Builds the station and train where you stand (heading **east**, on your **south** side), then lays 8 km of line |
| `/maglev start` | Assembles the train and switches the autopilot on (or updates the autopilot on running trains) |
| `/maglev status` | Shows each train: where it's going, its speed, and its conductors |
| `/maglev more` / `stop` | Extends the line by 4 km / pauses the builder |
| `/maglev check` | Stand next to the track: repairs any missing pieces of the line |
| `/maglev rename <n> <name>` | Renames station number *n* (both directions and the sign) |
| `/maglev speed` / `manualspeed` / `accel` / `wait` / `boost` | Settings |
| `/maglev autopilot` | Gives a schedule item, if you'd rather apply it by hand |

## 🚀 Quick start

1. Stand on open ground (somewhere high is best) and press **N**.
2. **Line → Build here**. Wait while the station, train and line build.
3. **Train → Start**. The train assembles and drives itself.
4. Walk in through a door and **sit in a seat**. 🎢

To drive it yourself, right-click the **middle** controls in a cab and use **W/S**.

## 📦 Install

1. Install **NeoForge 1.21.1**, **Create 6** and **Alex's Caves** (with Citadel).
2. Download `maglevrail-1.21.1-x.x.x.jar` from [Releases](../../releases/latest).
3. Put it in the `mods` folder on the **server and every client**. The builder and speed settings run on the server, and the rail fix runs on the client.

Create and Alex's Caves are optional dependencies, so the mod won't crash without them, but the builder needs both.

## ⚙️ Config

`serverconfig/maglevfix-server.toml` in each world:

| Setting | Default | |
|---|---|---|
| `boostCreateTrains` | `true` | Apply the speed values to Create when the server starts |
| `topSpeed` | `100.0` | Train top speed in blocks/s |
| `acceleration` | `10.0` | Blocks/s² |
| `stationWaitSeconds` | `20` | Autopilot stop time at each station |
| `manualSpeed` | `40.0` | Top speed when you drive yourself. Standing players get left behind above ~40 |

## 🛠 Building from source

```bash
git clone https://github.com/jjtjtyt6644/Maglev-Rail.git
cd Maglev-Rail
python tools/gen_maglev.py src/main/resources docs/train.png   # regenerate the builder functions
./gradlew build
```

Needs Java 21. Train and guideway designs live in `tools/gen_maglev.py`. Change it, regenerate, rebuild.

## Credits

Built for **Create** (Creators of Create) and **Alex's Caves** (AlexModGuy and team). This is an unofficial addon and isn't affiliated with either.

## License

[MIT](LICENSE)
