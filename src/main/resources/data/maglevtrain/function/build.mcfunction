# Builds the maglev start station + 4-car train heading EAST (south of you). The mod's Java builder then lays the line.
schedule clear maglevtrain:tick_builder
kill @e[type=minecraft:marker,tag=maglev_head]
execute align xyz run function maglevtrain:place
give @s create:schedule[create:train_schedule={Entries:[{Instruction:{Id:"create:destination",Data:{Text:"Maglev East"}},Conditions:[[{Id:"create:delay",Data:{Value:15,TimeUnit:1}}]]},{Instruction:{Id:"create:destination",Data:{Text:"Maglev West"}},Conditions:[[{Id:"create:delay",Data:{Value:15,TimeUnit:1}}]]}],Cyclic:1b},minecraft:custom_name='"Maglev Autopilot"'] 1
