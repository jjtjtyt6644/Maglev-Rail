execute as @e[type=minecraft:marker,tag=maglev_head,limit=1] at @s run function maglevtrain:step
execute if score #left maglev matches 1.. run schedule function maglevtrain:tick_builder 10t
