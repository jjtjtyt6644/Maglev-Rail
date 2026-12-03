# branch (platform 11) platform only - never touches the track
fill ~0 ~0 ~1 ~31 ~8 ~2 air
fill ~0 ~-1 ~1 ~31 ~1 ~2 minecraft:smooth_quartz
fill ~0 ~1 ~3 ~31 ~1 ~3 minecraft:yellow_concrete
setblock ~0 ~6 ~2 alexscaves:magnetic_light[facing=down]
fill ~4 ~2 ~1 ~4 ~6 ~1 minecraft:quartz_pillar
setblock ~8 ~6 ~2 alexscaves:magnetic_light[facing=down]
fill ~12 ~2 ~1 ~12 ~6 ~1 minecraft:quartz_pillar
setblock ~12 ~4 ~2 minecraft:dark_oak_wall_sign[facing=south]{front_text:{has_glowing_text:1b,color:"light_blue",messages:['"PLATFORM"','"11"','"BRANCH"','""']}}
setblock ~16 ~6 ~2 alexscaves:magnetic_light[facing=down]
setblock ~16 ~6 ~1 maglevfix:departure_board[facing=east]
fill ~20 ~2 ~1 ~20 ~6 ~1 minecraft:quartz_pillar
setblock ~24 ~6 ~2 alexscaves:magnetic_light[facing=down]
fill ~28 ~2 ~1 ~28 ~6 ~1 minecraft:quartz_pillar
setblock ~28 ~4 ~2 minecraft:dark_oak_wall_sign[facing=south]{front_text:{has_glowing_text:1b,color:"light_blue",messages:['"PLATFORM"','"11"','"BRANCH"','""']}}
fill ~0 ~7 ~1 ~31 ~7 ~3 minecraft:smooth_quartz_slab[type=bottom]
fill ~0 ~7 ~2 ~31 ~7 ~2 minecraft:light_blue_stained_glass
