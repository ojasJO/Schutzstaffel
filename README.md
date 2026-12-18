# Camera Multiplayer

Camera Multiplayer is a first-person Android game you play with people in the same room. Everyone holds their phone sideways and sees a live view from the rear camera, with a crosshair, health and ammo indicators, and buttons to fire and reload. You walk to move around and turn your phone to aim.

## How a hit works

The crosshair stays in the middle of the screen. When you press fire, the game checks whether it lines up with a part of another player that your camera can actually see. You can hold the button to keep firing, and the game makes that check for every round. A miss still uses ammo. You can reload whenever you have room in the magazine, and the game starts a reload automatically when it runs empty.

## How the room changes the game

The room you're standing in is the map. If a couch hides part of another player, only the part you can see can register a hit. If they disappear from view entirely, they're out of sight in the game too. Where everyone is standing and what the camera can see change from one moment to the next as people move around.

## How a round plays out

Before the countdown, everyone checks that their camera view is clear. Once the round starts, confirmed hits take away health. When your health runs out, the other player gets an elimination and your fire button stops working. You stay where you are and wait for a short respawn timer, then come back with full health and ammo.

When time runs out, whoever has the most eliminations wins. If the leaders are tied, the round ends in a draw. You can see how many hits you landed and start a rematch from the results screen.
