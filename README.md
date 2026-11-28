# MinecraftBetaCustomSounds
Minecraft Beta 1.7.3 ModLoader client side mod that adds advanced volume controls, and allows the usage of custom sound packs.
## Disclaimer
This mod was made with Claude Sonnet 5.5. 
## Installation
**Requires** Risugami's ModLoader to be installed: https://mcarchive.net/mods/modloader?gvsn=b1.7.3
1. Download CustomSounds.zip
2. Extract the zip in the .minecraft\mods\ folder.
3. Done.
## Features
- Adds a 'Sounds...' button with advanced volume controls to the Minecraft options screen:
<img width="384" height="205" alt="Options" src="https://github.com/user-attachments/assets/7acb6c69-56c2-4664-b6ee-08d1579095f1" />
<img width="384" height="205" alt="Sounds" src="https://github.com/user-attachments/assets/37b33b9f-ea3b-4695-b028-2ddb4233f598" />
<img width="384" height="205" alt="Liquids" src="https://github.com/user-attachments/assets/64f73b74-36fe-4127-9bcd-57fdb9f1401c" />
<img width="384" height="205" alt="Misc" src="https://github.com/user-attachments/assets/ff239187-6e0f-49ef-83cd-36c594c506e1" />

- Allows for custom sound packs to be used over the default Minecraft sounds
- Backports lava sound functionality from Minecraft 1.2.1
- Allows discs to play a random track from the list.
## Usage
All volume settings are configurable in-game, in the Options->Sounds menu. Lava volume is set to 0 by default, as b1.7.3 does not originally have that functionality.

All sound packs and settings are stored in the .minecraft\mods\customsounds\ folder.

The customsounds.config allows you to choose which sound packs should be loaded, and in which order, when the game starts or when you press the 'Reload sounds' button. The ExamplePack comes with a \sound\liquid\lava.ogg file, that replaces the old lava sound with the one most people are used to.
