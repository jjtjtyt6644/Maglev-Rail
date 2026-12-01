# at the new head (= 1 block past the end of the track)
fill ~ ~0 ~5 ~ ~2 ~7 minecraft:yellow_concrete
setblock ~ ~3 ~6 minecraft:redstone_lamp[lit=true]
setblock ~-20 ~1 ~2 create:track_station{TargetTrack:[I;0,-1,4],TargetDirection:0b}
setblock ~-24 ~2 ~2 minecraft:oak_sign[rotation=4]{front_text:{messages:['""','"MAGLEV EAST"','""','""']}}
