# Minecraft Beta Custom Sounds
Minecraft Beta 1.7.3 ModLoader client side mod that adds advanced volume controls, and allows the usage of custom sound packs.
## Disclaimer
This mod was made with Claude Sonnet 5.5. 
## Installation
**Requires** Risugami's ModLoader to be installed: https://mcarchive.net/mods/modloader?gvsn=b1.7.3
1. Download CustomSounds.zip
2. Extract the zip in the .minecraft\mods\ folder.
3. Done.

### Updating
1. Download CustomSounds.zip
2. Delete the CustomSounds.jar in the mods .minecraft\mods\ folder.
3. Extract the new CustomSounds.jar in to the mods folder.
4. You don't have to replace the customsounds folder. They update automatically after launch. If you replace the folder you will lose your current settings.
5. Done.
## Features
- Adds a 'Sounds...' button with advanced volume controls to the Minecraft options screen:
<img width="384" height="205" alt="Options" src="https://github.com/user-attachments/assets/7acb6c69-56c2-4664-b6ee-08d1579095f1" />
<img width="384" height="205" alt="Sounds" src="https://github.com/user-attachments/assets/37b33b9f-ea3b-4695-b028-2ddb4233f598" />
<img width="384" height="205" alt="Liquids" src="https://github.com/user-attachments/assets/64f73b74-36fe-4127-9bcd-57fdb9f1401c" />
<img width="384" height="205" alt="Misc" src="https://github.com/user-attachments/assets/ff239187-6e0f-49ef-83cd-36c594c506e1" />

- Allows for custom sound packs to be used over the default Minecraft sounds.
- Backports lava sound functionality from Minecraft 1.2.1 (Lava volume set to 0 by default).
- Allows discs to play a random track from a list.
## Usage
All volume settings are configurable in-game, in the Options->Sounds menu. Lava volume is set to 0 by default, as b1.7.3 does not originally have that functionality. All values are stored in the customsounds-volume.config. 

All sound packs and settings are stored in the .minecraft\mods\customsounds\ folder, and can be quickly accessed by pressing the 'Open sound pack folder' button.

The customsounds.config allows you to choose which sound packs should be loaded, and in which order, when the game starts or when you press the 'Reload sounds' button. The ExamplePack comes with a \sound\liquid\lava.ogg file, that replaces the old lava sound with the one most people are used to. To remove it, you can either delete the ExamplePack.zip, comment out the pack from the customsounds.config, or delete the lava.ogg file, from inside of the pack.
### Making a sound pack
The ExamplePack.zip contains the entire folder structure used by the mod. Each folder that can contain sound files has a readme.txt, that explains which sound files can be placed there. Accepted formats are .ogg (recommended) and .wav files. Most folders accept numbered lists to allow the sound engine to pull a random sound from amongst them, including those that don't normally utilize it (e.g. fire1.ogg, fire2.ogg). To activate your pack, add your packs "Name.zip" to the customsounds.config list, and restart your game or press the 'Reload sounds' button.
### Removing the Sounds button & key binding
The 'Sounds' button can be turned off from the 'Options' screen in the customsounds-volume.config by setting 'addOptionsButton' to 'false'. To allow access to the 'Sounds' screen while that is the case you can set 'enableKeybind' to 'true', and specify which key should be used to open the menu (default: u). The keybind is disabled by default to avoid conflicts with other mods.
## How it works?
When the game first starts and whenever you press the 'Reload sounds' button, the mod will store sounds in .minecraft\mods\customsounds\\.cache\ folder. For certain sounds like music, if the sound is already playing a second folder within the .cache folder is made, until the file can be safely removed later. The mod will attempt to clear any unused files in the .cache folder on the next start or sound reload. For most files this happens immediately when you reload sounds.

If you experience any problems with sounds getting stuck or not unloading, you can close the game and delete the .cache folder.
## Compatibility
- This mod is designed to function with or without Risugami's AudioMod.
- Compatible with OptiFine and BetaTweaks.
- Since this mod adds a button to the 'Options' menu, any mod that modifies the menu or adds its own buttons may cause conflicts. If that is the case the 'Sounds' button can be disabled (see 'Removing the Sounds button & key binding' section).
