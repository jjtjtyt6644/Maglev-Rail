# extend the line further east (run anywhere)
scoreboard players set #left maglev 4096
schedule function maglevtrain:tick_builder 5t
tellraw @a ["",{"text":"[Maglev] ","color":"aqua","bold":true},{"text": "Extending the line another 4096 blocks...", "color": "white"}]
