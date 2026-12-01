"""Maglev datapack generator v2: 4-car L0-style train, auto-extending guideway, autodrive schedule.
Relative coords from the block-aligned player position. +x = east (train front), +z = south.
usage: python gen_v2.py <datapack_root> <preview.png>
"""
import os, sys, zlib, struct, json

ROOT, PREVIEW = sys.argv[1], sys.argv[2]
FN = os.path.join(ROOT, "data", "maglevtrain", "function")

# ---------------- layout (z) ----------------
ZP1, ZP2 = 1, 2              # platform
ZW1, ZW2 = 3, 9              # guideway walls (coils)
ZG1, ZG2 = 4, 8              # glowing guide strips
ZC = 6                       # track / train centre
ZL, ZR = ZC - 1, ZC + 1      # train sides (north = platform side)

WHITE = "minecraft:white_concrete"
SKIRT = "minecraft:light_gray_concrete"
STRIPE = "minecraft:blue_concrete"
GLASS = "minecraft:glass"
SHIELD = "minecraft:black_stained_glass"
Q = "minecraft:smooth_quartz"
QSLAB = "minecraft:smooth_quartz_slab[type=bottom]"
def QST(f): return f"minecraft:smooth_quartz_stairs[facing={f}]"
def LIGHT(f): return f"alexscaves:magnetic_light[facing={f}]"
AZ = "alexscaves:block_of_azure_neodymium"
SC = "alexscaves:block_of_scarlet_neodymium"
SEAT = "create:light_blue_seat"
BOGEY = "create:small_bogey[axis=x]"
# Create: a driver looking EAST uses controls with facing=west (FACING points back at the driver)
def CONTROLS(drive_dir): return f"create:controls[facing={'west' if drive_dir == 'east' else 'east'}]"

# ---------------- train ----------------
NOSE = 10
T = {}
def put(x, y, z, b): T[(x, y, z)] = b

CARS = []        # (x0, x1, body0, body1, bogeys)
x = 0
def add_car(kind):
    global x
    if kind == "rear":
        x0, b0 = x, x + NOSE + 1; b1 = b0 + 21; x1 = b1
    elif kind == "mid":
        x0, b0 = x, x; b1 = b0 + 25; x1 = b1
    else:  # front
        x0, b0 = x, x; b1 = b0 + 21; x1 = b1 + 1 + NOSE
    CARS.append((x0, x1, b0, b1, (b0 + 3, b1 - 3), kind))
    x = x1 + 2        # one-block gap between carriages
add_car("rear"); add_car("mid"); add_car("mid"); add_car("front")
LEN = CARS[-1][1] + 1

def body_col(x, end_wall):
    put(x, 1, ZL, SKIRT); put(x, 1, ZC, WHITE); put(x, 1, ZR, SKIRT)
    put(x, 2, ZL, STRIPE); put(x, 2, ZR, STRIPE)
    win = WHITE if x % 4 == 0 else GLASS                     # panoramic window band
    put(x, 3, ZL, win); put(x, 3, ZR, win)
    put(x, 4, ZL, QST("south")); put(x, 4, ZR, QST("north"))
    put(x, 4, ZC, Q if end_wall or x % 4 == 0 else GLASS)    # sky-light roof strip
    if end_wall:
        put(x, 2, ZC, WHITE); put(x, 3, ZC, WHITE)

def cab(x, drive_dir):
    put(x, 1, ZL, SKIRT); put(x, 1, ZC, WHITE); put(x, 1, ZR, SKIRT)
    put(x, 2, ZL, STRIPE); put(x, 2, ZC, CONTROLS(drive_dir)); put(x, 2, ZR, STRIPE)
    put(x, 3, ZL, SHIELD); put(x, 3, ZR, SHIELD)
    put(x, 4, ZL, QST("south")); put(x, 4, ZC, Q); put(x, 4, ZR, QST("north"))

HC = [4.5, 4.0, 3.5, 3.5, 3.0, 3.0, 2.5, 2.5, 2.0, 1.5]   # nose centre height profile
HS = [4.0, 3.5, 3.0, 3.0, 2.5, 2.5, 2.0, 2.0, 1.5, 0.0]   # nose side profile (lower = rounded)
def nose_col(x, z, top, side, k, rear):
    y = 1
    while y + 1 <= top:
        b = WHITE
        if side and y == 2: b = STRIPE
        if y == 3 and (k <= 2 if not side else k == 1): b = SHIELD
        put(x, y, z, b); y += 1
    if top > 0 and top - y >= 0.5 - 1e-9:
        put(x, y, z, QSLAB)
    if side and k == 8:
        put(x, 1, z, SC if rear else LIGHT("east"))

CONDUCTOR_SEAT = None
for (x0, x1, b0, b1, bog, kind) in CARS:
    for xx in range(b0, b1 + 1):
        body_col(xx, end_wall=(xx == b0 and kind != "front" and kind != "rear" ) or (xx == b1 and kind != "front") or (xx == b0 and kind == "front"))
    if kind == "rear":
        cabx = b0 - 1; cab(cabx, "west")
        for k in range(1, NOSE + 1):
            for z, top, side in ((ZC, HC[k-1], False), (ZL, HS[k-1], True), (ZR, HS[k-1], True)):
                nose_col(cabx - k, z, top, side, k, True)
        aisle = range(cabx + 1, b1)
        REAR_SEAT = cabx + 1                             # seat behind the rear controls
    elif kind == "front":
        cabx = b1 + 1; cab(cabx, "east")
        for k in range(1, NOSE + 1):
            for z, top, side in ((ZC, HC[k-1], False), (ZL, HS[k-1], True), (ZR, HS[k-1], True)):
                nose_col(cabx + k, z, top, side, k, False)
        aisle = range(b0 + 1, cabx)
        CONDUCTOR_SEAT = cabx - 1
    else:
        aisle = range(b0 + 1, b1)
    for xx in aisle:
        for y in (2, 3):
            if "controls" not in T.get((xx, y, ZC), ""):
                T.pop((xx, y, ZC), None)
    doors = (b0 + 2, b1 - 2)
    for d in doors:
        for y in (2, 3): T.pop((d, y, ZL), None)
    for xx in range(doors[0] + 2, doors[1] - 1, 2):
        put(xx, 2, ZC, SEAT)
    for bx in bog:
        put(bx, 1, ZC, BOGEY)
put(CONDUCTOR_SEAT, 2, ZC, SEAT)
put(REAR_SEAT, 2, ZC, SEAT)
for (xx, y, z), b in list(T.items()):        # rear lamps face backwards
    if xx < CARS[0][2] and b == LIGHT("east"): T[(xx, y, z)] = LIGHT("west")

FRONT_BOGEY = CARS[-1][4][1]
STATION_X = FRONT_BOGEY + 1                  # marker 1 block ahead of the front bogey
DOORS = [d for c in CARS for d in (c[2] + 2, c[3] - 2)]

# ---------------- guideway ----------------
def guideway(x0, x1, out, clear_z0=ZW1):
    o = out.append
    def F(a, y1, z1, bb, y2, z2, blk, mode=""):
        o(f"fill ~{a} ~{y1} ~{z1} ~{bb} ~{y2} ~{z2} {blk}{(' ' + mode) if mode else ''}")
    F(x0, 0, clear_z0, x1, 5, ZW2, "air")              # train is 4 tall: 6-high tunnel is enough
    F(x0, -1, ZW1, x1, -1, ZW2, "minecraft:light_gray_concrete")
    F(x0, -2, ZG1, x1, -2, ZG2, "minecraft:gray_concrete", "keep")
    for xx in range(x0, x1 + 1):
        if xx % 16 == 0:                                       # T-piers to the ground / sea floor
            e = min(xx + 1, x1)
            F(xx, -3, ZC, e, -30, ZC, "minecraft:light_gray_concrete", "keep")
            F(xx, -3, ZC, e, -30, ZC, "minecraft:light_gray_concrete", "replace minecraft:water")
    F(x0, 0, ZW1, x1, 1, ZW1, "minecraft:light_gray_concrete")
    F(x0, 0, ZW2, x1, 1, ZW2, "minecraft:light_gray_concrete")
    for xx in range(x0, x1 + 1):                               # coils: N (blue) / S (red) poles
        m = xx % 8
        if m in (1, 5):
            blk = AZ if m == 1 else SC
            e = min(xx + 1, x1)
            F(xx, 0, ZW1, e, 0, ZW1, blk); F(xx, 0, ZW2, e, 0, ZW2, blk)
    F(x0, 0, ZG1, x1, 0, ZG1, "alexscaves:magnetic_levitation_rail[shape=east_west]")
    F(x0, 0, ZG2, x1, 0, ZG2, "alexscaves:magnetic_levitation_rail[shape=east_west]")
    F(x0, 0, ZC, x1, 0, ZC, "create:track[shape=xo]")
    for xx in range(x0, x1 + 1):
        if xx % 16 == 8:
            o(f"setblock ~{xx} ~2 ~{ZW1} {LIGHT('up')}"); o(f"setblock ~{xx} ~2 ~{ZW2} {LIGHT('up')}")

def platform(x0, x1, out):
    o = out.append
    def F(a, y1, z1, bb, y2, z2, blk):
        o(f"fill ~{a} ~{y1} ~{z1} ~{bb} ~{y2} ~{z2} {blk}")
    F(x0, 0, ZP1, x1, 8, ZP2, "air")
    F(x0, -1, ZP1, x1, 1, ZP2, Q)
    F(x0, 1, ZW1, x1, 1, ZW1, "minecraft:yellow_concrete")
    F(x0, 1, ZG1, x1, 1, ZG1, "minecraft:smooth_quartz_slab[type=top]")
    for xx in range(x0, x1 + 1):
        if xx % 8 == 4: F(xx, 2, ZP1, xx, 6, ZP1, "minecraft:quartz_pillar")
        if xx % 8 == 0: o(f"setblock ~{xx} ~6 ~{ZP2} {LIGHT('down')}")
    F(x0, 7, ZP1, x1, 7, ZW1, QSLAB)
    F(x0, 7, ZP2, x1, 7, ZP2, "minecraft:light_blue_stained_glass")

def write(name, lines):
    os.makedirs(FN, exist_ok=True)
    open(os.path.join(FN, name + ".mcfunction"), "w", newline="\n").write("\n".join(lines) + "\n")

SECTION = 192            # start section x-2..191; the auto-builder continues from x192
SEG = 32
TOTAL = 8192             # auto-built length (blocks)
TERMINAL = 160           # last 160 blocks get a platform
def msg(text, color="white"):
    return 'tellraw @a ["",{"text":"[Maglev] ","color":"aqua","bold":true},' + json.dumps({"text": text, "color": color}) + "]"

# ---- place: station section + train ----
P = ["# ===== start station section ====="]
guideway(-2, SECTION - 1, P, clear_z0=ZP1)
P0, P1 = min(DOORS) - 5, max(DOORS) + 5
platform(P0, P1, P)
P += [f"setblock ~{P0-2} ~0 ~{ZP1} {QST('east')}", f"setblock ~{P0-2} ~0 ~{ZP2} {QST('east')}",
      f"fill ~{P0-1} ~0 ~{ZP1} ~{P0-1} ~0 ~{ZP2} {Q}",
      f"setblock ~{P0-1} ~1 ~{ZP1} {QST('east')}", f"setblock ~{P0-1} ~1 ~{ZP2} {QST('east')}",
      f"setblock ~{P0} ~2 ~{ZP2} minecraft:oak_sign[rotation=4]{{front_text:{{messages:['\"\"','\"MAGLEV WEST\"','\"\"','\"\"']}}}}"]
P.append("# ===== TRAIN =====")
P.append(f"execute positioned ~0 ~1 ~{ZL} run kill @e[type=create:super_glue,dx={LEN},dy=4,dz=3]")
for (k, b) in sorted(T.items(), key=lambda kv: ("bogey" in kv[1], kv[0])):
    P.append(f"setblock ~{k[0]} ~{k[1]} ~{k[2]} {b}")
for (x0, x1, *_r) in CARS:   # one glue box per carriage (gaps stay unglued)
    n = x1 - x0 + 1
    P.append(f"summon create:super_glue ~{x0 + n / 2:g} ~1 ~{ZC}.5 {{From:[0.0d,0.0d,0.0d],To:[{n}.0d,4.0d,3.0d]}}")
P.append("# conductor villager in the seat behind the front controls (needed for autodrive)")
P.append(f"summon create:seat ~{CONDUCTOR_SEAT}.5 ~2 ~{ZC}.5 {{Passengers:[{{id:\"minecraft:villager\",CustomName:'\"Conductor\"',"
         "Invulnerable:1b,PersistenceRequired:1b,Silent:1b,NoAI:1b,VillagerData:{profession:\"minecraft:none\",level:1,type:\"minecraft:plains\"}}]}")
P.append(f"summon create:seat ~{REAR_SEAT}.5 ~2 ~{ZC}.5 {{Passengers:[{{id:\"minecraft:villager\",CustomName:'\"Rear Conductor\"',"
         "Invulnerable:1b,PersistenceRequired:1b,Silent:1b,NoAI:1b,VillagerData:{profession:\"minecraft:none\",level:1,type:\"minecraft:plains\"}}]}")
P.append(f"setblock ~{STATION_X} ~1 ~{ZP2} create:track_station{{TargetTrack:[I;0,-1,{ZC - ZP2}],TargetDirection:0b}}")
write("place", P)

SCHED = ("{Entries:["
         "{Instruction:{Id:\"create:destination\",Data:{Text:\"Maglev East\"}},Conditions:[[{Id:\"create:delay\",Data:{Value:15,TimeUnit:1}}]]},"
         "{Instruction:{Id:\"create:destination\",Data:{Text:\"Maglev West\"}},Conditions:[[{Id:\"create:delay\",Data:{Value:15,TimeUnit:1}}]]}"
         "],Cyclic:1b}")
write("build", [
    "# Builds the maglev start station + 4-car train heading EAST (south of you), then auto-builds the line. Run via /maglev build.",
    "execute align xyz run function maglevtrain:place",
    f"give @s create:schedule[create:train_schedule={SCHED},minecraft:custom_name='\"Maglev Autopilot\"'] 1",
    "scoreboard objectives add maglev dummy",
    f"scoreboard players set #left maglev {TOTAL}",
    "scoreboard players set #built maglev 0",
    "scoreboard players set #1024 maglev 1024",
    "kill @e[type=minecraft:marker,tag=maglev_head]",
    f"execute align xyz positioned ~{SECTION} ~ ~ run summon minecraft:marker ~ ~ ~ {{Tags:[\"maglev_head\"]}}",
    f"execute align xyz positioned ~{SECTION} ~ ~ run forceload add ~ ~ ~ ~",
    "schedule function maglevtrain:tick_builder 5t",
    msg(f"Station + train built. Laying {TOTAL} blocks of guideway east... (you can ride while it builds)"),
])
write("tick_builder", [
    "execute as @e[type=minecraft:marker,tag=maglev_head,limit=1] at @s run function maglevtrain:step",
    "execute if score #left maglev matches 1.. run schedule function maglevtrain:tick_builder 10t",
])
write("step", [
    "# runs as + at the builder head",
    f"forceload add ~ ~ ~{SEG * 3} ~{ZW2}",
    "execute unless loaded ~0 ~ ~1 run return 0",
    "execute unless loaded ~0 ~ ~9 run return 0",
    "execute unless loaded ~16 ~ ~1 run return 0",
    "execute unless loaded ~16 ~ ~9 run return 0",
    "execute unless loaded ~31 ~ ~1 run return 0",
    "execute unless loaded ~31 ~ ~9 run return 0",
    f"execute if score #left maglev matches {TERMINAL + 1}.. run function maglevtrain:segment",
    f"execute if score #left maglev matches ..{TERMINAL} run function maglevtrain:segment_terminal",
    f"scoreboard players remove #left maglev {SEG}",
    f"scoreboard players add #built maglev {SEG}",
    f"tp @s ~{SEG} ~ ~",
    f"forceload remove ~-{SEG * 3} ~ ~-1 ~{ZW2}",
    "forceload add ~ ~ ~ ~",
    "scoreboard players operation #tmp maglev = #built maglev",
    "scoreboard players operation #tmp maglev %= #1024 maglev",
    'execute if score #tmp maglev matches 0 run tellraw @a ["",{"text":"[Maglev] ","color":"aqua","bold":true},{"score":{"name":"#built","objective":"maglev"},"color":"white"},{"text":" blocks of guideway laid","color":"gray"}]',
    "execute if score #left maglev matches ..0 at @s run function maglevtrain:finish",
])
seg = ["# one 32-block piece of guideway"]
guideway(0, SEG - 1, seg)
write("segment", seg)
segt = ["# 32-block piece with terminal platform"]
guideway(0, SEG - 1, segt, clear_z0=ZP1)
platform(0, SEG - 1, segt)
write("segment_terminal", segt)
write("finish", [
    "# at the new head (= 1 block past the end of the track)",
    f"fill ~ ~0 ~{ZC - 1} ~ ~2 ~{ZC + 1} minecraft:yellow_concrete",
    f"setblock ~ ~3 ~{ZC} minecraft:redstone_lamp[lit=true]",
    f"setblock ~-20 ~1 ~{ZP2} create:track_station{{TargetTrack:[I;0,-1,{ZC - ZP2}],TargetDirection:0b}}",
    f"setblock ~-24 ~2 ~{ZP2} minecraft:oak_sign[rotation=4]{{front_text:{{messages:['\"\"','\"MAGLEV EAST\"','\"\"','\"\"']}}}}",
    f"forceload remove ~-{SEG * 3} ~ ~{SEG * 3} ~{ZW2}",
    "forceload add ~ ~ ~ ~",
    msg("Line finished! The east terminal station is at the end. Name it 'Maglev East' (and the start one 'Maglev West').", "green"),
])
write("more", [
    "# extend the line further east (run anywhere)",
    "scoreboard players set #left maglev 4096",
    "schedule function maglevtrain:tick_builder 5t",
    msg("Extending the line another 4096 blocks..."),
])
write("stop", ["scoreboard players set #left maglev 0", msg("Builder stopped.", "yellow")])
write("tick", [
    "# magnetic sparks under every train = levitation look",
    "execute as @e[type=create:carriage_contraption] at @s run particle minecraft:electric_spark ~ ~0.3 ~ 6 0.05 0.6 0 8",
])
os.makedirs(os.path.join(ROOT, "data", "minecraft", "tags", "function"), exist_ok=True)
open(os.path.join(ROOT, "data", "minecraft", "tags", "function", "tick.json"), "w").write('{"values":["maglevtrain:tick"]}\n')
open(os.path.join(ROOT, "pack.mcmeta"), "w").write('{ "pack": { "pack_format": 48, "description": "Maglev line builder - /function maglevtrain:build" } }\n')
print("train", LEN, "long,", len(T), "blocks; cars", [(c[0], c[1]) for c in CARS], "bogeys", [c[4] for c in CARS],
      "station x", STATION_X, "conductor seat x", CONDUCTOR_SEAT, "place cmds", len(P))

# ---------------- preview ----------------
COL = {"white_concrete": (236, 239, 241), "light_gray_concrete": (150, 152, 152), "blue_concrete": (40, 60, 160),
       "glass": (150, 200, 220), "black_stained_glass": (20, 22, 30), "smooth_quartz": (230, 225, 218),
       "magnetic_light": (120, 220, 255), "block_of_scarlet_neodymium": (210, 50, 60), "light_blue_seat": (90, 170, 230),
       "small_bogey": (60, 60, 60), "controls": (180, 140, 60)}
def col(b):
    k = b.split(":")[1].split("[")[0]
    for name, v in COL.items():
        if k == name or k.startswith(name): return v
    return (255, 0, 255)
S = 6
W, H = (LEN + 2) * S, 11 * S
bg = (25, 28, 40)
px = [[bg] * W for _ in range(H)]
def cell(cx, cy, rgb, half=False):
    for yy in range(S // 2 if half else 0, S):
        for xx in range(S):
            px[cy * S + yy][cx * S + xx] = rgb
for xx in range(LEN):
    for y in range(1, 5):
        for z in (ZL, ZC, ZR):
            b = T.get((xx, y, z))
            if b:
                cell(xx + 1, 5 - y, col(b), "type=bottom" in b); break
    for z in (ZL, ZC, ZR):
        for y in (4, 3, 2, 1):
            b = T.get((xx, y, z))
            if b: cell(xx + 1, 7 + (z - ZL), col(b)); break
raw = b"".join(b"\x00" + bytes(v for p in row for v in p) for row in px)
def chunk(t, d): return struct.pack(">I", len(d)) + t + d + struct.pack(">I", zlib.crc32(t + d) & 0xffffffff)
open(PREVIEW, "wb").write(b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", W, H, 8, 2, 0, 0, 0))
                          + chunk(b"IDAT", zlib.compress(raw)) + chunk(b"IEND", b""))
