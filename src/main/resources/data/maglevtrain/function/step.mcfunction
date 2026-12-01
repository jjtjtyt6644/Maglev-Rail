# runs as + at the builder head
forceload add ~ ~ ~96 ~9
execute unless loaded ~0 ~ ~1 run return 0
execute unless loaded ~0 ~ ~9 run return 0
execute unless loaded ~16 ~ ~1 run return 0
execute unless loaded ~16 ~ ~9 run return 0
execute unless loaded ~31 ~ ~1 run return 0
execute unless loaded ~31 ~ ~9 run return 0
execute if score #left maglev matches 161.. run function maglevtrain:segment
execute if score #left maglev matches ..160 run function maglevtrain:segment_terminal
scoreboard players remove #left maglev 32
scoreboard players add #built maglev 32
tp @s ~32 ~ ~
forceload remove ~-96 ~ ~-1 ~9
forceload add ~ ~ ~ ~
scoreboard players operation #tmp maglev = #built maglev
scoreboard players operation #tmp maglev %= #1024 maglev
execute if score #tmp maglev matches 0 run tellraw @a ["",{"text":"[Maglev] ","color":"aqua","bold":true},{"score":{"name":"#built","objective":"maglev"},"color":"white"},{"text":" blocks of guideway laid","color":"gray"}]
execute if score #left maglev matches ..0 at @s run function maglevtrain:finish
