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
ZE1, ZM1, ZM2, ZE2 = ZC - 2, ZC - 1, ZC + 1, ZC + 2   # 5-wide train: outer walls z4/z8, interior z5..z7
ZL, ZR = ZE1, ZE2            # train outer sides (north ZE1 = platform side)

WHITE = "minecraft:white_concrete"
SKIRT = "minecraft:light_gray_concrete"
STRIPE = "minecraft:blue_concrete"
GLASS = "minecraft:glass"
BAND = "minecraft:light_blue_stained_glass"   # see-through livery band (lower windows)
SHIELD = "minecraft:black_stained_glass"
Q = "minecraft:smooth_quartz"
QSLAB = "minecraft:smooth_quartz_slab[type=bottom]"
def QST(f): return f"minecraft:smooth_quartz_stairs[facing={f}]"
def LIGHT(f): return f"alexscaves:magnetic_light[facing={f}]"
AZ = "alexscaves:block_of_azure_neodymium"
SC = "alexscaves:block_of_scarlet_neodymium"
SEAT = "create:light_blue_seat"
BLAZE = "create:blaze_burner[blaze=smouldering]"
BELLOWS = "minecraft:black_concrete"
TV_WARN = ["⚠ PLEASE", "REMAIN SEATED", "WHILE THE TRAIN", "IS MOVING"]
TV_INFO = ["NEXT STOP +", "ARRIVAL TIME", "SHOWN AT THE", "TOP OF SCREEN"]
def TV_SIGN(face, lines):
    msgs = ",".join("'\"" + l + "\"'" for l in lines)
    return (f"minecraft:dark_oak_wall_sign[facing={face}]"
            f"{{front_text:{{has_glowing_text:1b,color:\"light_blue\",messages:[{msgs}]}}}}")
def END_DOOR(half): return f"create:train_door[facing=east,half={half},hinge=left,open=false,visible=true]"
def DOOR(half): return f"create:train_door[facing=south,half={half},hinge=left,open=false,visible=true]"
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
        x0, b0 = x, x + NOSE + 1; b1 = b0 + 21; x1 = b1 + 1      # +1 = gangway to the next car
    elif kind == "mid":
        x0, b0 = x, x; b1 = b0 + 25; x1 = b1 + 1
    else:  # front
        x0, b0 = x, x; b1 = b0 + 21; x1 = b1 + 1 + NOSE
    CARS.append((x0, x1, b0, b1, (b0 + 3, b1 - 3), kind))
    x = x1 + 1        # next car starts right after the gangway
add_car("rear"); add_car("mid"); add_car("mid"); add_car("front")
LEN = CARS[-1][1] + 1

def body_col(x, end_wall):
    pillar = x % 4 == 0
    put(x, 1, ZE1, SKIRT); put(x, 1, ZE2, SKIRT)
    for z in (ZM1, ZC, ZM2): put(x, 1, z, WHITE)                 # floor
    for z in (ZE1, ZE2):                                         # floor-to-ceiling windows
        put(x, 2, z, WHITE if pillar else BAND)
        put(x, 3, z, WHITE if pillar else GLASS)
    for z in (ZE1, ZE2): put(x, 4, z, WHITE)                      # upper body (the car is 3 blocks tall inside)
    put(x, 5, ZE1, QST("south")); put(x, 5, ZE2, QST("north"))   # rounded roof
    put(x, 5, ZM1, Q); put(x, 5, ZM2, Q)
    put(x, 5, ZC, "minecraft:sea_lantern" if pillar and not end_wall else Q)   # ceiling lights down the aisle
    if end_wall:   # end wall with a door in the middle to walk to the next car
        for z in (ZM1, ZM2):
            for y in (2, 3, 4): put(x, y, z, WHITE)
        put(x, 2, ZC, END_DOOR("lower")); put(x, 3, ZC, END_DOOR("upper")); put(x, 4, ZC, WHITE)

def gangway(x):
    """Covered walkway between two cars (glued to the car in front of it)."""
    put(x, 1, ZC, WHITE)
    for z in (ZM1, ZM2):
        for y in (1, 2, 3, 4): put(x, y, z, BELLOWS)
    put(x, 4, ZC, BELLOWS); put(x, 5, ZC, BELLOWS)

def cab(x, drive_dir):
    """Driver cab: glass all round. Middle controls = yours (stand right behind them).
    Side controls + Blaze Burner behind them = the autopilot's conductor, out of your way."""
    put(x, 1, ZE1, SKIRT); put(x, 1, ZE2, SKIRT)
    for z in (ZM1, ZC, ZM2): put(x, 1, z, WHITE)
    for z in (ZE1, ZE2):
        for y in (2, 3, 4): put(x, y, z, GLASS)
    put(x, 2, ZC, CONTROLS(drive_dir))
    put(x, 2, ZM2, CONTROLS(drive_dir))
    put(x, 5, ZE1, QST("south")); put(x, 5, ZE2, QST("north"))
    put(x, 5, ZM1, Q); put(x, 5, ZC, GLASS); put(x, 5, ZM2, Q)

# nose height profiles (top surface, in blocks) for each of the 5 columns, k = 1..10 from the cab
HC = [5.5, 5.5, 5.0, 4.5, 4.0, 3.5, 3.0, 2.5, 2.0, 1.5]   # centre
HM = [5.5, 5.0, 4.5, 4.0, 3.5, 3.0, 2.5, 2.5, 2.0, 1.0]   # z5 / z7
HE = [5.0, 4.5, 4.0, 3.5, 3.0, 2.5, 2.0, 2.0, 1.5, 0.0]   # outer z4 / z8 (lowest = rounded nose)
def nose_col(x, z, top, kind, k, rear):
    y = 1
    while y + 1 <= top:
        b = WHITE
        if kind == "edge" and y == 2: b = STRIPE                          # blue livery sweeps down the nose
        if y in (3, 4) and (k <= 3 if kind != "edge" else k <= 2): b = GLASS    # big wrap-around windshield
        if kind == "edge" and y == 2 and k == 1: b = GLASS
        put(x, y, z, b); y += 1
    if top > 0 and top - y >= 0.5 - 1e-9:
        put(x, y, z, QSLAB)
    if kind == "edge" and k == 8:
        put(x, 1, z, SC if rear else LIGHT("east"))

def nose(cabx, step, rear):
    for k in range(1, NOSE + 1):
        xx = cabx + step * k
        nose_col(xx, ZC, HC[k-1], "centre", k, rear)
        for z in (ZM1, ZM2): nose_col(xx, z, HM[k-1], "mid", k, rear)
        for z in (ZE1, ZE2): nose_col(xx, z, HE[k-1], "edge", k, rear)

BLAZES = []
for (x0, x1, b0, b1, bog, kind) in CARS:
    for xx in range(b0, b1 + 1):
        end = (xx == b0 and kind in ("mid", "front")) or (xx == b1 and kind in ("mid", "rear"))
        body_col(xx, end_wall=end)
    if kind == "rear":
        cabx = b0 - 1; cab(cabx, "west"); nose(cabx, -1, True)
        BLAZES.append(cabx + 1)
    elif kind == "front":
        cabx = b1 + 1; cab(cabx, "east"); nose(cabx, 1, False)
        BLAZES.append(cabx - 1)
    if kind != "front":
        gangway(x1)
    # "TV" screens on the end walls (glowing signs on a black bezel) facing into the car
    ends = []
    if kind in ("mid", "front"): ends.append((b0, b0 + 1, "east"))
    if kind in ("rear", "mid"): ends.append((b1, b1 - 1, "west"))
    for wall, sx, face in ends:
        for z, lines in ((ZM1, TV_WARN), (ZM2, TV_INFO)):   # overhead screens
            put(wall, 4, z, "minecraft:black_concrete")
            put(sx, 4, z, TV_SIGN(face, lines))
    doors = (b0 + 2, b1 - 2)
    for d in doors:                                   # Create train doors (platform side); they open by themselves at stations
        put(d, 2, ZE1, DOOR("lower")); put(d, 3, ZE1, DOOR("upper"))
    for xx in range(b0 + 2, b1 - 1, 2):               # two rows of seats, aisle in the middle
        if kind != "mid" and xx in (b0 + 1, b1 - 1): continue
        for z in (ZM1, ZM2):
            if z == ZM1 and any(abs(xx - d) <= 1 for d in doors): continue   # keep the doorways clear
            put(xx, 2, z, SEAT)
    for xx in range(b0 + 2, b1 - 1):                  # overhead luggage racks above the seats (not over doorways)
        if any(abs(xx - d) <= 1 for d in doors) or xx in (b0 + 1, b1 - 1): continue
        for z in (ZM1, ZM2):
            if (xx, 4, z) not in T: put(xx, 4, z, "minecraft:smooth_quartz_slab[type=top]")
    for bx in bog:
        put(bx, 1, ZC, BOGEY)
# conductors: Blaze Burners behind the side (autopilot) controls. A block can't die or wander off, and Create
# accepts a lit Blaze Burner as a conductor (right-click it with the schedule, or use /maglev start).
for bx in BLAZES:
    put(bx, 2, ZM2, BLAZE)
    put(bx, 2, ZC, "create:black_seat")               # cushioned driver's seat behind the middle controls
# driver's cab: a wall with an ordinary (hinged) door between the cab and the passengers. Stations only open the
# sliding train doors, so this one stays shut at every stop - only the driver opens it.
for bx, step in ((BLAZES[0], 1), (BLAZES[1], -1)):
    wx = bx + step                                    # one column into the car, behind the driver's spot
    face = "east" if step > 0 else "west"
    for z in (ZM1, ZM2):
        for y in (2, 3, 4): put(wx, y, z, WHITE)
    put(wx, 2, ZC, f"minecraft:birch_door[facing={face},half=lower,hinge=left,open=false]")
    put(wx, 3, ZC, f"minecraft:birch_door[facing={face},half=upper,hinge=left,open=false]")
    put(wx, 4, ZC, WHITE)
    put(wx, 4, ZM1, WHITE); put(wx, 4, ZM2, WHITE)
    # a second control panel on the other side of the cab's Blaze Burner (in this wall): Create then counts the
    # burner as the driver for BOTH directions, whichever way round the train was assembled
    put(wx, 2, ZM2, f"create:controls[facing={'east' if step < 0 else 'west'}]")
CONDUCTOR_SEAT, REAR_SEAT = BLAZES[1], BLAZES[0]
for (xx, y, z), b in list(T.items()):        # rear lamps face backwards
    if xx < CARS[0][2] and b == LIGHT("east"): T[(xx, y, z)] = LIGHT("west")

FRONT_BOGEY = CARS[-1][4][1]
STATION_X = FRONT_BOGEY + 1                  # marker 1 block ahead of the front bogey
DOORS = [d for c in CARS for d in (c[2] + 2, c[3] - 2)]

# ---------------- guideway ----------------
GRAVITY = [("minecraft:sand", "minecraft:sandstone"), ("minecraft:red_sand", "minecraft:red_sandstone"),
           ("minecraft:gravel", "minecraft:stone"), ("minecraft:suspicious_sand", "minecraft:sandstone"),
           ("minecraft:suspicious_gravel", "minecraft:stone")]
CLEAR_SIDE = 0           # nothing cleared beside the outer walls: branch tracks sit flush against the main line
CLEAR_UP = 7             # headroom: train is 5 tall (y1..y5), clear up to y7
TRACKS = 3               # platform 1 = local, 2 = express, 3 = local (staggered)
DZ = 9                   # track spacing (each track: platform 2 + wall + train 5 + wall)
ZMAX = ZW2 + DZ * (TRACKS - 1) + CLEAR_SIDE
BOARD = "maglevfix:departure_board"
KIND = ["LOCAL", "EXPRESS", "LOCAL"]
PLAT_BASE = 0            # platform numbers start at PLAT_BASE + 1 (branch lines are platforms 4 and 5)

def chunked(o):
    """fill helper that splits long x ranges into 64-wide pieces (fill is limited to 32768 blocks)."""
    def F(a, y1, z1, bb, y2, z2, blk, mode=""):
        for xa in range(a, bb + 1, 64):
            xb = min(xa + 63, bb)
            o(f"fill ~{xa} ~{y1} ~{z1} ~{xb} ~{y2} ~{z2} {blk}{(' ' + mode) if mode else ''}")
    return F

def guideway(x0, x1, out, clear_z0=ZP1):
    o = out.append
    F = chunked(o)
    F(x0, 0, clear_z0, x1, CLEAR_UP, ZMAX, "air")               # clear a margin around all tracks
    for loose, solid in GRAVITY:                                 # nothing can fall into the cut
        F(x0, CLEAR_UP + 1, clear_z0, x1, CLEAR_UP + 16, ZMAX, solid, "replace " + loose)
    F(x0, -1, ZW1, x1, -1, ZW2 + DZ * (TRACKS - 1), "minecraft:light_gray_concrete")
    for k in range(TRACKS):
        dz = DZ * k
        F(x0, -2, ZG1 + dz, x1, -2, ZG2 + dz, "minecraft:gray_concrete", "keep")
        for xx in range(x0, x1 + 1):
            if xx % 16 == 0:                                     # piers to the ground / sea floor
                e = min(xx + 1, x1)
                F(xx, -3, ZC + dz, e, -30, ZC + dz, "minecraft:light_gray_concrete", "keep")
                F(xx, -3, ZC + dz, e, -30, ZC + dz, "minecraft:light_gray_concrete", "replace minecraft:water")
        F(x0, 0, ZW1 + dz, x1, 1, ZW1 + dz, "minecraft:light_gray_concrete")
        F(x0, 0, ZW2 + dz, x1, 1, ZW2 + dz, "minecraft:light_gray_concrete")
        for xx in range(x0, x1 + 1):                             # coils: N (blue) / S (red) poles
            m = xx % 8
            if m in (1, 5):
                blk = AZ if m == 1 else SC
                e = min(xx + 1, x1)
                F(xx, 0, ZW1 + dz, e, 0, ZW1 + dz, blk); F(xx, 0, ZW2 + dz, e, 0, ZW2 + dz, blk)
        F(x0, 0, ZG1 + dz, x1, 0, ZG1 + dz, "alexscaves:magnetic_levitation_rail[shape=east_west]")
        F(x0, 0, ZG2 + dz, x1, 0, ZG2 + dz, "alexscaves:magnetic_levitation_rail[shape=east_west]")
        F(x0, 0, ZC + dz, x1, 0, ZC + dz, "create:track[shape=xo]")
        for xx in range(x0, x1 + 1):
            if xx % 16 == 8:
                o(f"setblock ~{xx} ~2 ~{ZW1 + dz} {LIGHT('up')}"); o(f"setblock ~{xx} ~2 ~{ZW2 + dz} {LIGHT('up')}")

def SIGN(face, lines, color="white"):
    msgs = ",".join("'\"" + l + "\"'" for l in lines)
    return f"minecraft:dark_oak_wall_sign[facing={face}]{{front_text:{{has_glowing_text:1b,color:\"{color}\",messages:[{msgs}]}}}}"

def platform(x0, x1, out):
    """One platform per track, on its north side, each with canopy, platform-number signs and a small board."""
    o = out.append
    F = chunked(o)
    for k in range(TRACKS):
        dz = DZ * k
        F(x0, 0, ZP1 + dz, x1, 8, ZP2 + dz, "air")
        F(x0, -1, ZP1 + dz, x1, 1, ZP2 + dz, Q)
        F(x0, 1, ZW1 + dz, x1, 1, ZW1 + dz, "minecraft:yellow_concrete")
        for xx in range(x0, x1 + 1):
            if xx % 8 == 4: F(xx, 2, ZP1 + dz, xx, 6, ZP1 + dz, "minecraft:quartz_pillar")
            if xx % 16 == 12:   # platform number on the pillar
                o(f"setblock ~{xx} ~4 ~{ZP2 + dz} " + SIGN("south", ["PLATFORM", str(k + 1 + PLAT_BASE), KIND[k], ""], "light_blue"))
            if xx % 8 == 0: o(f"setblock ~{xx} ~6 ~{ZP2 + dz} {LIGHT('down')}")
            if xx % 32 == 16: o(f"setblock ~{xx} ~6 ~{ZP1 + dz} {BOARD}[facing=east]")   # small platform board (one per piece: every station gets them)
        F(x0, 7, ZP1 + dz, x1, 7, ZW1 + dz, QSLAB)
        F(x0, 7, ZP2 + dz, x1, 7, ZP2 + dz, "minecraft:light_blue_stained_glass")

def bridge(xb, out):
    """Footbridge over all tracks at y6 (trains are 4 tall), stairs down to each platform, giant departure board."""
    o = out.append
    F = chunked(o)
    zN, zS = ZP1, ZW2 + DZ * (TRACKS - 1)
    F(xb - 1, 6, zN, xb + 8, 9, zS, "air")                        # room for bridge + stairs (opens the canopy here)
    F(xb, 6, zN, xb + 1, 6, zS, "minecraft:smooth_quartz")
    F(xb - 1, 7, zN, xb - 1, 7, zS, "minecraft:white_stained_glass_pane")
    F(xb + 2, 7, zN, xb + 2, 7, zS, "minecraft:white_stained_glass_pane")
    for k in range(TRACKS):
        dz = DZ * k
        for i in range(5):    # stairs: platform (stand at y2) up to the bridge (stand at y7), going west
            F(xb + 2 + i, 6 - i, ZP1 + dz, xb + 2 + i, 6 - i, ZP2 + dz, QST("west"))
            F(xb + 2 + i, 7 - i, ZP1 + dz, xb + 2 + i, 8 - i, ZP2 + dz, "air")
        F(xb + 2, 7, ZP1 + dz, xb + 2, 7, ZP2 + dz, "air")      # gap in the railing at the stairs
    zc = (zN + zS) // 2
    o(f"setblock ~{xb - 1} ~9 ~{zc} {BOARD}[facing=west,big=true]")   # the giant departures board

def write(name, lines):
    os.makedirs(FN, exist_ok=True)
    open(os.path.join(FN, name + ".mcfunction"), "w", encoding="utf-8", newline="\n").write("\n".join(lines) + "\n")

SECTION = 256            # start section x-2..255; the Java builder (BuilderJob.SECTION) continues from x256
SEG = 32
TOTAL = 8192             # auto-built length (blocks)
TERMINAL = 160           # last 160 blocks get a platform
def msg(text, color="white"):
    return 'tellraw @a ["",{"text":"[Maglev] ","color":"aqua","bold":true},' + json.dumps({"text": text, "color": color}) + "]"

# ---- place: station section + train ----
P = ["# ===== start station section ====="]
guideway(-2, SECTION - 1, P, clear_z0=ZP1)
# the platform also covers where a train coming back WEST stops (its rear bogey at the marker)
P0, P1 = min(DOORS) - 5, 95   # covers a 2-car train; the mod adds platform to fit longer trains (trains stop centred both ways)
platform(P0, P1, P)
P += [f"setblock ~{P0-2} ~0 ~{ZP1} {QST('east')}", f"setblock ~{P0-2} ~0 ~{ZP2} {QST('east')}",
      f"fill ~{P0-1} ~0 ~{ZP1} ~{P0-1} ~0 ~{ZP2} {Q}",
      f"setblock ~{P0-1} ~1 ~{ZP1} {QST('east')}", f"setblock ~{P0-1} ~1 ~{ZP2} {QST('east')}"]   # (the station's name sign is put up by the mod - it's whatever you named it)
BRIDGE_X = P0 + 3
bridge(BRIDGE_X, P)
write("place", P)
# ---- the train as separate car pieces: the mod composes rear + N middle cars + front (2-8 cars), one per track ----
for name, (x0, x1, *_r) in (("car_rear", CARS[0]), ("car_mid", CARS[1]), ("car_front", CARS[-1])):
    C = [f"# {name}: {x1 - x0 + 1} blocks long, anchored at its west end"]
    for (key, b) in sorted(T.items(), key=lambda kv: ("bogey" in kv[1], kv[0])):
        if x0 <= key[0] <= x1: C.append(f"setblock ~{key[0] - x0} ~{key[1]} ~{key[2]} {b}")
    n = x1 - x0 + 1
    C.append(f"summon create:super_glue ~{n / 2:g} ~1 ~{ZC}.5 {{From:[0.0d,0.0d,0.0d],To:[{n}.0d,5.0d,5.0d]}}")
    write(name, C)

SCHED = ("{Entries:["
         "{Instruction:{Id:\"create:destination\",Data:{Text:\"Maglev East\"}},Conditions:[[{Id:\"create:delay\",Data:{Value:15,TimeUnit:1}}]]},"
         "{Instruction:{Id:\"create:destination\",Data:{Text:\"Maglev West\"}},Conditions:[[{Id:\"create:delay\",Data:{Value:15,TimeUnit:1}}]]}"
         "],Cyclic:1b}")
write("build", [
    "# Builds the maglev start station + 4-car train heading EAST (south of you). The mod's Java builder then lays the line.",
    "schedule clear maglevtrain:tick_builder",
    "kill @e[type=minecraft:marker,tag=maglev_head]",
    "execute align xyz run function maglevtrain:place",
])
seg = ["# one 32-block piece of guideway"]
guideway(0, SEG - 1, seg)
write("segment", seg)
segt = ["# 32-block piece with terminal platform"]
guideway(0, SEG - 1, segt, clear_z0=ZP1)
platform(0, SEG - 1, segt)
write("segment_terminal", segt)
pp = ["# platform only (never touches the track) - used to lengthen platforms on a running line"]
platform(0, SEG - 1, pp)
write("platform_piece", pp)
clr = ["# remove a 32-block piece of the line (guideway, platforms, bridges, boards) and the piers under it"]
_F = chunked(clr.append)
_F(0, -2, ZP1 - 1, SEG - 1, CLEAR_UP + 3, ZMAX + 1, "air")
for _k in range(TRACKS):
    _F(0, -30, ZC + DZ * _k, SEG - 1, -3, ZC + DZ * _k, "air", "replace minecraft:light_gray_concrete")
write("clear", clr)
br = ["# footbridge + giant board, anchored at its west end"]
bridge(0, br)
write("bridge", br)
fin = ["# at the new head (= 1 block past the end of the track)"]
for k in range(TRACKS):
    dz = DZ * k
    fin += [f"fill ~ ~0 ~{ZC - 1 + dz} ~ ~2 ~{ZC + 1 + dz} minecraft:yellow_concrete",
            f"setblock ~ ~3 ~{ZC + dz} minecraft:redstone_lamp[lit=true]",
            f"setblock ~-20 ~1 ~{ZP2 + dz} create:track_station{{TargetTrack:[I;0,-1,{ZC - ZP2}],TargetDirection:0b}}"]
fin.append(f"setblock ~-24 ~2 ~{ZP2} minecraft:oak_sign[rotation=4]{{front_text:{{messages:['\"\"','\"MAGLEV EAST\"','\"\"','\"\"']}}}}")
write("finish", fin)
# ---- branch lines: ONE track each, beside the main line (platform 4 curves left, platform 5 curves right) ----
TRACKS, ZMAX, KIND = 1, ZW2, ["BRANCH"]
MAX_PLATFORMS = 16       # 3 main + up to 13 branches
for num in range(4, MAX_PLATFORMS + 1):
    PLAT_BASE = num - 1
    bp = [f"# branch (platform {num}) start section: guideway + platform; the mod adds the train and station"]
    guideway(-2, SECTION - 1, bp, clear_z0=ZP1)
    platform(P0, P1, bp)
    bp += [f"setblock ~{P0-2} ~0 ~{ZP1} {QST('east')}", f"setblock ~{P0-2} ~0 ~{ZP2} {QST('east')}",
           f"fill ~{P0-1} ~0 ~{ZP1} ~{P0-1} ~0 ~{ZP2} {Q}",
           f"setblock ~{P0-1} ~1 ~{ZP1} {QST('east')}", f"setblock ~{P0-1} ~1 ~{ZP2} {QST('east')}"]
    write(f"br{num}_place", bp)
    bt = [f"# branch (platform {num}) 32-block piece with platform"]
    guideway(0, SEG - 1, bt, clear_z0=ZP1)
    platform(0, SEG - 1, bt)
    write(f"br{num}_segment_terminal", bt)
    bpp = [f"# branch (platform {num}) platform only - never touches the track"]
    platform(0, SEG - 1, bpp)
    write(f"br{num}_platform", bpp)
bs = ["# branch: one 32-block piece of single-track guideway"]
guideway(0, SEG - 1, bs)
write("br_segment", bs)
bc = ["# branch: remove a 32-block piece"]
_F = chunked(bc.append)
_F(0, -2, ZP1 - 1, SEG - 1, CLEAR_UP + 3, ZMAX + 1, "air")
_F(0, -30, ZC, SEG - 1, -3, ZC, "air", "replace minecraft:light_gray_concrete")
write("br_clear", bc)
bb = ["# branch footbridge piece: continues the interchange footbridge over one branch track, stairs down to its platform"]
bridge(0, bb)
write("br_bridge", [l for l in bb if BOARD not in l])
write("br_finish", ["# branch end (1 block past the track)", f"fill ~ ~0 ~{ZC - 1} ~ ~2 ~{ZC + 1} minecraft:yellow_concrete",
                    f"setblock ~ ~3 ~{ZC} minecraft:redstone_lamp[lit=true]",
                    f"setblock ~-20 ~1 ~{ZP2} create:track_station{{TargetTrack:[I;0,-1,{ZC - ZP2}],TargetDirection:0b}}"])
TRACKS, ZMAX, KIND, PLAT_BASE = 3, ZW2 + DZ * 2 + CLEAR_SIDE, ["LOCAL", "EXPRESS", "LOCAL"], 0

write("tick", [
    "# magnetic sparks under every train = levitation look",
    "execute as @e[type=create:carriage_contraption] at @s run particle minecraft:electric_spark ~ ~0.3 ~ 6 0.05 0.6 0 8",
])
os.makedirs(os.path.join(ROOT, "data", "minecraft", "tags", "function"), exist_ok=True)
open(os.path.join(ROOT, "data", "minecraft", "tags", "function", "tick.json"), "w").write('{"values":["maglevtrain:tick"]}\n')
open(os.path.join(ROOT, "pack.mcmeta"), "w").write('{ "pack": { "pack_format": 48, "description": "Maglev line builder - /function maglevtrain:build" } }\n')
print("car lengths", [c[1]-c[0]+1 for c in CARS], "front bogey rel", CARS[-1][4][1]-CARS[-1][0])
print("tracks", TRACKS, "bridge x", BRIDGE_X, "train", LEN, "long,", len(T), "blocks; cars", [(c[0], c[1]) for c in CARS], "bogeys", [c[4] for c in CARS],
      "station x", STATION_X, "conductor seat x", CONDUCTOR_SEAT, "place cmds", len(P))

# ---------------- preview ----------------
COL = {"white_concrete": (236, 239, 241), "light_gray_concrete": (150, 152, 152), "blue_concrete": (40, 60, 160),
       "glass": (150, 200, 220), "light_blue_stained_glass": (110, 170, 230), "train_door": (200, 200, 205), "blaze_burner": (230, 120, 40), "black_stained_glass": (20, 22, 30), "smooth_quartz": (230, 225, 218),
       "magnetic_light": (120, 220, 255), "block_of_scarlet_neodymium": (210, 50, 60), "light_blue_seat": (90, 170, 230),
       "small_bogey": (60, 60, 60), "controls": (180, 140, 60)}
def col(b):
    k = b.split(":")[1].split("[")[0]
    for name, v in COL.items():
        if k == name or k.startswith(name): return v
    return (255, 0, 255)
S = 6
W, H = (LEN + 2) * S, 12 * S
bg = (25, 28, 40)
px = [[bg] * W for _ in range(H)]
def cell(cx, cy, rgb, half=False):
    for yy in range(S // 2 if half else 0, S):
        for xx in range(S):
            px[cy * S + yy][cx * S + xx] = rgb
for xx in range(LEN):
    for y in range(1, 5):
        for z in (ZE1, ZM1, ZC, ZM2, ZE2):
            b = T.get((xx, y, z))
            if b:
                cell(xx + 1, 5 - y, col(b), "type=bottom" in b); break
    for z in (ZE1, ZM1, ZC, ZM2, ZE2):
        for y in (4, 3, 2, 1):
            b = T.get((xx, y, z))
            if b: cell(xx + 1, 6 + (z - ZE1), col(b)); break
raw = b"".join(b"\x00" + bytes(v for p in row for v in p) for row in px)
def chunk(t, d): return struct.pack(">I", len(d)) + t + d + struct.pack(">I", zlib.crc32(t + d) & 0xffffffff)
open(PREVIEW, "wb").write(b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", W, H, 8, 2, 0, 0, 0))
                          + chunk(b"IDAT", zlib.compress(raw)) + chunk(b"IEND", b""))
