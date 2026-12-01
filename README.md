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

- 🚄 **`/maglev build`** builds everything for you:
  - a start station with a canopy, a safety line and a station block that's already bound to the track
  - a **121-block, 4-car train** styled after Japan's L0 Series: a long tapered nose at both ends, a blue stripe, panoramic windows and a sky-light roof
  - an **elevated U-shaped guideway** with alternating blue/red magnet coils in the walls, glowing guide strips and concrete piers. It goes through mountains and over oceans.
  - the line **builds itself 8 km east**, one 32-block piece every half second. It loads the terrain first so no piece is ever skipped, keeps going after a restart, and puts a terminal station at the far end
  - clears a margin around the line (2 blocks beside the walls, 7 blocks of headroom) so trees and hills never clip the train
- 🤖 **Autodrive**: a ready-made **Maglev Autopilot** schedule and a villager conductor already in the cab. The train shuttles between the two stations by itself while you sit back and watch the scenery.
- ⚡ **Fast**: raises Create's train limits to **100 blocks/s (360 km/h)**. You can change it with `/maglev speed`.
- 🧲 **Floats**: the guideway walls hide the wheels, and magnetic sparks crackle under every train.
- 🔧 **Alex's Caves fix**: magnetic levitation rails no longer freeze your minecart or fling you off it on 1.21.1.

## 🎮 Commands

Needs operator / cheats (permission level 2).

| Command | What it does |
|---|---|
| `/maglev` | Shows help |
| `/maglev build` | Builds the station + train where you stand (heading **east**, on your **south** side), then lays 8 km of guideway |
| `/maglev more` | Extends the line another 4 km |
| `/maglev stop` | Pauses the guideway builder (`/maglev more` resumes) |
| `/maglev check` | Stand next to the track: walks the whole line and repairs any missing pieces |
| `/maglev speed <blocks/s>` | Sets train top speed (e.g. `150`) |

## 🚀 Quick start

1. Stand on open ground. For the best view, stand somewhere a bit high, like a hill or a pillar.
2. Run `/maglev build`. You get a **Maglev Autopilot** schedule item.
3. Right-click the **station block** in the platform floor, type the name **`Maglev West`**, then press **Assemble Train**.
4. Wait for the line to finish (the chat shows progress). At the far end, rename that station to **`Maglev East`**.
5. Right-click the **Conductor** villager (in the front cab) with the **Maglev Autopilot**. The train now drives back and forth by itself.
6. **Sit in a seat** (right-click it) and enjoy the ride. 🎢 If you stand at full autopilot speed, the train leaves you behind.

To drive it yourself instead, right-click the **controls** in either cab and use **W/S**.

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
