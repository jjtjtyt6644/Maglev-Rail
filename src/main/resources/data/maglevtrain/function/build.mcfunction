# Builds the maglev start station + 4-car train heading EAST (south of you), then auto-builds the line. Run via /maglev build.
execute align xyz run function maglevtrain:place
give @s create:schedule[create:train_schedule={Entries:[{Instruction:{Id:"create:destination",Data:{Text:"Maglev East"}},Conditions:[[{Id:"create:delay",Data:{Value:15,TimeUnit:1}}]]},{Instruction:{Id:"create:destination",Data:{Text:"Maglev West"}},Conditions:[[{Id:"create:delay",Data:{Value:15,TimeUnit:1}}]]}],Cyclic:1b},minecraft:custom_name='"Maglev Autopilot"'] 1
scoreboard objectives add maglev dummy
scoreboard players set #left maglev 8192
scoreboard players set #built maglev 0
scoreboard players set #1024 maglev 1024
kill @e[type=minecraft:marker,tag=maglev_head]
execute align xyz positioned ~192 ~ ~ run summon minecraft:marker ~ ~ ~ {Tags:["maglev_head"]}
execute align xyz positioned ~192 ~ ~ run forceload add ~ ~ ~ ~
schedule function maglevtrain:tick_builder 5t
tellraw @a ["",{"text":"[Maglev] ","color":"aqua","bold":true},{"text": "Station + train built. Laying 8192 blocks of guideway east... (you can ride while it builds)", "color": "white"}]
