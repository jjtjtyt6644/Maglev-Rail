# Builds the maglev start station + 4-car train heading EAST (south of you). The mod's Java builder then lays the line.
schedule clear maglevtrain:tick_builder
kill @e[type=minecraft:marker,tag=maglev_head]
execute align xyz run function maglevtrain:place
