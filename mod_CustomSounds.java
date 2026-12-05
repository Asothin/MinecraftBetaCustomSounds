import java.io.*;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import net.minecraft.client.Minecraft;

/**
 * CustomSounds for Minecraft Beta 1.7.3 (ModLoader).
 *
 * 1. Sound packs: loads packs from  .minecraft/mods/customsounds/  in the order listed in
 *    customsounds.config.  A pack that is listed earlier always wins: a later pack may only
 *    supply sounds that no earlier pack provided ("fill in the gaps").  Anything no pack
 *    provides keeps the original game sound.
 *
 * 2. Volume: customsounds-volume.config sets a 0-100 % volume per sound category. It applies to
 *    every sound the game plays (original, AudioMod and pack sounds alike). The same settings are
 *    available in game under Options > Sounds...
 *
 * 3. Lava sounds: backport of the liquid.lava / liquid.lavapop behaviour from Minecraft 1.2.1.
 *
 * Works with or without AudioMod (it only touches the sound pools through reflection and the
 * public hr.a(String, File) method, and wraps the sound manager by subclassing it).
 */
public class mod_CustomSounds extends BaseMod {

    // ------------------------------------------------------------------ constants

    static final String VERSION = "1.1";
    static final String FOLDER = "customsounds";
    static final String CONFIG_NAME = "customsounds.config";
    static final String VOLUME_CONFIG_NAME = "customsounds-volume.config";

    /** Pool indices. Pool 3 only exists when AudioMod is installed. */
    static final int POOL_SOUND = 0, POOL_STREAMING = 1, POOL_MUSIC = 2, POOL_CAVE = 3;
    /** Private field names inside the sound manager (class yo) for each pool. */
    static final String[] POOL_FIELDS = {"b", "c", "d", "cave"};
    static final String[] POOL_LABELS = {"sound", "streaming", "music", "cavemusic"};

    static final String DEFAULT_CONFIG =
            "# CustomSounds configuration\r\n"
            + "#\r\n"
            + "# List the sound packs to load, ONE PER LINE (a comma-separated list also works).\r\n"
            + "# A pack is either a .zip file or a folder inside this folder (mods/customsounds/).\r\n"
            + "# The \".zip\" ending is optional:  ExamplePack  and  ExamplePack.zip  are the same.\r\n"
            + "#\r\n"
            + "# ORDER MATTERS. The pack at the TOP has the highest priority.\r\n"
            + "# Every pack below it only fills in sounds that no pack above it provides,\r\n"
            + "# and never replaces a sound from a pack above it. Sounds that no pack\r\n"
            + "# provides keep the original Minecraft sound.\r\n"
            + "#\r\n"
            + "# Lines starting with # are ignored. Remove the # in front of a name to enable it.\r\n"
            + "#\r\n"
            + "# Example (MyFavouritePack wins over ExamplePack wherever both have a sound):\r\n"
            + "#   MyFavouritePack\r\n"
            + "#   ExamplePack\r\n"
            + "#\r\n"
            + "# ---- How a pack is laid out (see ExamplePack.zip for every sound the game can play) ----\r\n"
            + "#   sound/       sound effects (steps, mobs, doors, explosions, ...)\r\n"
            + "#   streaming/   music-disc tracks played by jukeboxes (cat.ogg, cat1.ogg, cat2.ogg ... = random pick per disc)\r\n"
            + "#   music/       background music\r\n"
            + "#   cavemusic/   cave background music (only used when AudioMod is installed;\r\n"
            + "#                it has no default sounds, put any .ogg/.wav files here)\r\n"
            + "#\r\n"
            + "# File names:\r\n"
            + "#  * Use .ogg (recommended) or .wav. (.xm / .s3m / .mod only if AudioMod is installed.)\r\n"
            + "#  * A sound may have several variants; the game picks one at random each time.\r\n"
            + "#    Name them  NAME.ogg  or  NAME1.ogg, NAME2.ogg, NAME3.ogg ...  (numbers at the end only).\r\n"
            + "#  * If a pack contains ANY file for a sound, the original game sound is replaced completely\r\n"
            + "#    (all of its original variants are removed, not just one).\r\n"
            + "#  * Folders without a readme.txt (the pack root, sound/, sound/ambient/, sound/tile/ and\r\n"
            + "#    cavemusic/) have no default Minecraft sounds directly in them: use their sub-folders.\r\n"
            + "#\r\n"
            + "# Volume per sound category: customsounds-volume.config (same folder as this file),\r\n"
            + "# or in game under Options > Sounds...\r\n"
            + "\r\n"
            + "ExamplePack\r\n";

    // ------------------------------------------------------------------ volume categories

    /**
     * Volume categories, in the order they appear in customsounds-volume.config and in the menu:
     * Options > Sounds... (0-9), Liquids... (10-13), Misc... (14-21); the last one is config-only.
     */
    static final String[] CAT_NAMES = {
        "Animals", "Hostile Mobs", "Damage", "Step/Block Break", "Fire", "Explosion", "Portal", "Weather", "Cave", "Piston",
        "Water", "Lava", "Splash", "Fire/Lava Fizzle",
        "Music Disc", "Notes", "Pickup", "Door", "Fuse", "Redstone Click", "Fishing Bobber", "Bow",
        "Cave Music (AudioMod)"
    };
    /** Slider captions in the menu (same order as CAT_NAMES). */
    static final String[] UI_LABELS = {
        "Animals", "Hostile Mobs", "Damage", "Step/Break", "Fire", "Explosion", "Portal", "Weather", "Cave", "Piston",
        "Water", "Lava", "Splash", "Fire/Lava Fizzle",
        "Music Disc", "Notes", "Pickup", "Door", "Fuse", "Redstone Click", "Fishing Bobber", "Bow",
        "Cave Music"
    };
    /** What each category covers (written as a comment above the setting in the config file). */
    static final String[] CAT_INFO = {
        "Chickens, cows, pigs, sheep and wolves (sound/mob/chicken, chickenhurt, chickenplop, cow, cowhurt, pig, pigdeath, sheep and sound/mob/wolf/)",
        "Creepers, skeletons, slimes, spiders, zombies, zombie pigmen and ghasts (sound/mob/ ... and sound/mob/zombiepig/, sound/mob/ghast/)",
        "Taking damage (sound/random/hurt)",
        "Footsteps and block breaking, plus breaking glass (sound/step/ and sound/random/glass)",
        "Fire (sound/fire/)",
        "Explosions (sound/random/explode)",
        "Nether portal (sound/portal/)",
        "Rain and thunder (sound/ambient/weather/)",
        "Cave ambience (sound/ambient/cave/)",
        "Piston extending and retracting (sound/tile/)",
        "Water (sound/liquid/water)",
        "Lava (sound/liquid/lava and lavapop) - see the note below",
        "Splashing (sound/random/splash)",
        "Fire / lava fizzle (sound/random/fizz)",
        "Music disc records played by a jukebox (streaming/)",
        "Note blocks (sound/note/)",
        "Item pickup (sound/random/pop)",
        "Door opening and closing (sound/random/door_open and door_close)",
        "TNT and creeper fuse (sound/random/fuse)",
        "Redstone / button / lever / menu click (sound/random/click)",
        "Fishing bobber (sound/random/drr)",
        "Bow shot (sound/random/bow)",
        "Cave background music, only exists when AudioMod is installed (cavemusic/). Not shown in the menu."
    };
    /** Section headings written into the config file before these category indexes. */
    static final int[] SECTION_AT = {0, 10, 14, 22};
    static final String[] SECTION_TITLE = {
        "Options > Sounds...", "Options > Sounds... > Liquids...", "Options > Sounds... > Misc...",
        "Config file only (not in the menu)"
    };
    static final int C_ANIMALS = 0, C_HOSTILE = 1, C_DAMAGE = 2, C_STEP = 3, C_FIRE = 4, C_EXPLOSION = 5,
            C_PORTAL = 6, C_WEATHER = 7, C_CAVE = 8, C_PISTON = 9,
            C_WATER = 10, C_LAVA = 11, C_SPLASH = 12, C_FIZZ = 13,
            C_DISC = 14, C_NOTES = 15, C_PICKUP = 16, C_DOOR = 17, C_FUSE = 18, C_CLICK = 19, C_BOBBER = 20, C_BOW = 21,
            C_CAVEMUSIC = 22;

    /** Test hook: when set, used instead of .minecraft/mods/customsounds. */
    static File configDirOverride;
    static File resourcesDirOverride;                     // test hook

    /** The game's own resources folder (.minecraft/resources), where the original sounds live. */
    static File resourcesDir() {
        if (resourcesDirOverride != null) return resourcesDirOverride;
        return new File(Minecraft.b(), "resources");
    }

    /** Folders inside resources/ that feed each pool (the game installs these in order). */
    static final String[][] POOL_RESOURCE_DIRS = {{"sound", "newsound"}, {"streaming"}, {"music", "newmusic"}, {}};

    static File configDir() {
        if (configDirOverride != null) return configDirOverride;
        return new File(Minecraft.b(), "mods" + File.separator + FOLDER);
    }

    // ------------------------------------------------------------------ general settings (top of the volume config)

    /** true = the Options screen gets a "Sounds..." button. */
    static volatile boolean addOptionsButton = true;
    /** true = openGuiKey opens the Sounds screen while playing. */
    static volatile boolean enableKeybind = false;
    /** The key as written in the config (an LWJGL key name such as "u", "F8"). */
    static volatile String openGuiKey = "u";

    private static final String NL = "\r\n";
    private static final String GENERAL_HEADING = "# ==================== General ====================" + NL + NL;

    private static String addBlock() {
        return "# Adds the \"Sounds...\" button to the Options screen (right after \"Controls...\")." + NL
             + "#     true  = show the button (default)" + NL
             + "#     false = leave the Options screen as it is" + NL
             + "addOptionsButton=" + addOptionsButton + NL + NL;
    }

    private static String enableBlock() {
        return "# Lets you open the Sounds screen with a key while you are playing. When it is opened this way," + NL
             + "# \"Done\" goes straight back to the game instead of to the Options screen." + NL
             + "#     true  = the key below opens the Sounds screen" + NL
             + "#     false = no key (default)" + NL
             + "enableKeybind=" + enableKeybind + NL + NL;
    }

    private static String keyBlock() {
        return "# The key for the setting above: a letter or a key name such as u, k, F8, SEMICOLON (default: u)." + NL
             + "openGuiKey=" + openGuiKey + NL + NL;
    }

    static String generalSettingsText() {
        return GENERAL_HEADING + addBlock() + enableBlock() + keyBlock();
    }

    private static Boolean parseBool(String v) {
        v = v.trim().toLowerCase(Locale.ENGLISH);
        if (v.equals("true") || v.equals("yes") || v.equals("on") || v.equals("1")) return Boolean.TRUE;
        if (v.equals("false") || v.equals("no") || v.equals("off") || v.equals("0")) return Boolean.FALSE;
        return null;
    }

    private static String unquote(String v) {
        v = v.trim();
        if (v.length() >= 2 && (v.charAt(0) == '\'' || v.charAt(0) == '"') && v.charAt(v.length() - 1) == v.charAt(0))
            v = v.substring(1, v.length() - 1).trim();
        return v;
    }

    /** Writes the current volumes to customsounds-volume.config (called by the menu). */
    static void saveVolumes() {
        try {
            File dir = configDir();
            if (!dir.isDirectory()) dir.mkdirs();
            writeString(new File(dir, VOLUME_CONFIG_NAME), volumeConfigText(volume));
        } catch (Throwable t) {
            log().log(Level.WARNING, "[CustomSounds] could not save " + VOLUME_CONFIG_NAME, t);
        }
    }

    static int defaultVolume(int cat) {
        return cat == C_LAVA ? 0 : 100;
    }

    /** Current volume of every category in percent (0-100). Replaced when the config is loaded. */
    static volatile int[] volume = defaultVolumes();

    static int[] defaultVolumes() {
        int[] v = new int[CAT_NAMES.length];
        for (int i = 0; i < v.length; i++) v[i] = defaultVolume(i);
        return v;
    }

    private static final Map<String, Integer> NAME_TO_CAT = new HashMap<String, Integer>();
    private static final String[] PREFIX_NAMES = {"step.", "tile.", "portal.", "note.", "mob.wolf.",
            "mob.zombiepig.", "mob.ghast.", "fire.", "ambient.weather.", "ambient.cave."};
    private static final int[] PREFIX_CATS = {C_STEP, C_PISTON, C_PORTAL, C_NOTES, C_ANIMALS,
            C_HOSTILE, C_HOSTILE, C_FIRE, C_WEATHER, C_CAVE};
    private static final Map<String, Integer> CAT_CACHE = new ConcurrentHashMap<String, Integer>();

    static {
        String[][] exact = {
            {"random.bow", "" + C_BOW}, {"random.click", "" + C_CLICK},
            {"random.door_open", "" + C_DOOR}, {"random.door_close", "" + C_DOOR},
            {"random.drr", "" + C_BOBBER}, {"random.explode", "" + C_EXPLOSION},
            {"random.fizz", "" + C_FIZZ}, {"random.fuse", "" + C_FUSE}, {"random.hurt", "" + C_DAMAGE},
            {"random.pop", "" + C_PICKUP}, {"random.splash", "" + C_SPLASH}, {"random.glass", "" + C_STEP},
            {"liquid.water", "" + C_WATER}, {"liquid.lava", "" + C_LAVA}, {"liquid.lavapop", "" + C_LAVA},
        };
        for (String[] e : exact) NAME_TO_CAT.put(e[0], Integer.valueOf(e[1]));
        for (String n : new String[]{"chicken", "chickenhurt", "chickenplop", "cow", "cowhurt", "pig", "pigdeath", "sheep"})
            NAME_TO_CAT.put("mob." + n, C_ANIMALS);
        for (String n : new String[]{"creeper", "creeperdeath", "skeleton", "skeletonhurt", "slime", "slimeattack",
                "spider", "spiderdeath", "zombie", "zombiehurt", "zombiedeath"})
            NAME_TO_CAT.put("mob." + n, C_HOSTILE);
    }

    /** Category index for a sound-effect name such as "step.grass", or -1 if it has no category. */
    static int categoryOf(String name) {
        if (name == null) return -1;
        Integer cached = CAT_CACHE.get(name);
        if (cached != null) return cached.intValue();
        int cat = -1;
        Integer e = NAME_TO_CAT.get(name);
        if (e != null) cat = e.intValue();
        else {
            for (int i = 0; i < PREFIX_NAMES.length; i++) {
                if (name.startsWith(PREFIX_NAMES[i])) { cat = PREFIX_CATS[i]; break; }
            }
        }
        CAT_CACHE.put(name, Integer.valueOf(cat));
        return cat;
    }

    /** Volume multiplier (1.0 = unchanged) for a sound-effect name. */
    static float mul(String name) {
        int c = categoryOf(name);
        return c < 0 ? 1.0f : volume[c] / 100.0f;
    }

    static float mulCat(int cat) {
        return volume[cat] / 100.0f;
    }

    static String defaultVolumeConfig() {
        return volumeConfigText(defaultVolumes());
    }

    /** The text of customsounds-volume.config for the given volumes (also used when the menu saves). */
    static String volumeConfigText(int[] v) {
        StringBuilder sb = new StringBuilder();
        String nl = "\r\n";
        sb.append("# CustomSounds - volume settings").append(nl);
        sb.append("#").append(nl);
        sb.append("# One setting per line:   Category Name=Volume").append(nl);
        sb.append("# Volume is a whole number from 0 to 100 (percent):").append(nl);
        sb.append("#     0 = muted,   100 = normal / full volume (default)").append(nl);
        sb.append("#").append(nl);
        sb.append("# A setting applies to EVERY sound in its category: the original Minecraft sounds,").append(nl);
        sb.append("# sounds added by AudioMod and sounds from your sound packs.").append(nl);
        sb.append("#").append(nl);
        sb.append("# The audio engine cannot play louder than the game's normal volume, so the maximum is 100.").append(nl);
        sb.append("# Values above 100 are treated as 100.").append(nl);
        sb.append("# Category names are not case sensitive. Lines starting with # are ignored.").append(nl);
        sb.append("#").append(nl);
        sb.append("# The settings are listed in the order they appear in the game menu (Options > Sounds...).").append(nl);
        sb.append("# The menu edits this file: it is rewritten whenever you let go of a slider, so comments").append(nl);
        sb.append("# you add yourself are not kept. Music volume is not here: use the normal Music slider.").append(nl);
        sb.append(nl);
        sb.append(generalSettingsText());
        for (int i = 0; i < CAT_NAMES.length; i++) {
            for (int k = 0; k < SECTION_AT.length; k++) {
                if (SECTION_AT[k] == i) {
                    sb.append("# ==================== ").append(SECTION_TITLE[k]).append(" ====================").append(nl);
                    sb.append(nl);
                }
            }
            if (i == C_LAVA) {
                sb.append("# Lava: Minecraft b1.7.3 contains a lava sound (sound/liquid/lava.ogg) in its game files, but the").append(nl);
                sb.append("# game never plays it. This mod backports the lava sound behaviour of Minecraft 1.2.1 (ambient").append(nl);
                sb.append("# bubbling and lava pops), using the game's own lava sound unless a sound pack provides").append(nl);
                sb.append("# sound/liquid/lava.ogg and/or lavapop.ogg. If a pack's lava sound is removed again, the game's").append(nl);
                sb.append("# original is used. Because vanilla never plays lava sounds, this is muted (0) by default.").append(nl);
                sb.append("# Set it to 100 (or any other value) to hear them.").append(nl);
            } else {
                sb.append("# ").append(CAT_INFO[i]).append(nl);
            }
            sb.append(CAT_NAMES[i]).append('=').append(v[i]).append(nl);
            sb.append(nl);
        }
        return sb.toString();
    }

    static String normCategory(String s) {
        s = s.toLowerCase(Locale.ENGLISH).replaceAll("\\(.*?\\)", " ").replaceAll("\\s+", " ").trim();
        return s;
    }

    /** Reads (and creates, if missing) the volume config. Invalid entries keep their default. */
    static int[] loadVolumes(File dir, Logger log) {
        File cfg = new File(dir, VOLUME_CONFIG_NAME);
        if (!cfg.isFile()) {
            try { writeString(cfg, defaultVolumeConfig()); log.info("[CustomSounds] created " + cfg); }
            catch (IOException e) { log.log(Level.WARNING, "[CustomSounds] could not write default volume config", e); }
        }
        int[] v = defaultVolumes();
        addOptionsButton = true; enableKeybind = false; openGuiKey = "u"; keyCode = Integer.MIN_VALUE;
        boolean foundAdd = false, foundEnable = false, foundKey = false;
        Map<String, Integer> index = new HashMap<String, Integer>();
        for (int i = 0; i < CAT_NAMES.length; i++) index.put(normCategory(CAT_NAMES[i]), Integer.valueOf(i));
        index.put("step/break", Integer.valueOf(C_STEP));          // the caption used in the menu
        BufferedReader r = null;
        try {
            r = new BufferedReader(new InputStreamReader(new FileInputStream(cfg), "UTF-8"));
            String line;
            int lineNo = 0;
            while ((line = r.readLine()) != null) {
                lineNo++;
                int hash = line.indexOf('#');
                if (hash >= 0) line = line.substring(0, hash);
                line = line.trim();
                if (line.length() == 0) continue;
                int eq = line.indexOf('=');
                if (eq < 0) { log.warning("[CustomSounds] " + VOLUME_CONFIG_NAME + " line " + lineNo + ": expected Name=Volume"); continue; }
                String key = normCategory(line.substring(0, eq));
                if (key.equals("addoptionsbutton") || key.equals("enablekeybind")) {
                    Boolean b = parseBool(unquote(line.substring(eq + 1)));
                    boolean isAdd = key.equals("addoptionsbutton");
                    if (isAdd) foundAdd = true; else foundEnable = true;
                    if (b == null) log.warning("[CustomSounds] " + VOLUME_CONFIG_NAME + " line " + lineNo + ": '" + line.substring(eq + 1).trim() + "' is not true or false, using " + (isAdd ? "true" : "false"));
                    else if (isAdd) addOptionsButton = b.booleanValue(); else enableKeybind = b.booleanValue();
                    continue;
                }
                if (key.equals("openguikey")) {
                    foundKey = true;
                    String k = unquote(line.substring(eq + 1));
                    if (k.length() > 0) openGuiKey = k;
                    continue;
                }
                if (key.equals("music")) continue;                   // removed: the normal Music slider does this
                Integer cat = index.get(key);
                if (cat == null) { log.warning("[CustomSounds] " + VOLUME_CONFIG_NAME + " line " + lineNo + ": unknown category '" + line.substring(0, eq).trim() + "'"); continue; }
                String val = line.substring(eq + 1).trim();
                try {
                    int n = Integer.parseInt(val);
                    if (n < 0 || n > 100) {
                        log.warning("[CustomSounds] " + VOLUME_CONFIG_NAME + " line " + lineNo + ": " + n + " is outside 0-100, using " + Math.max(0, Math.min(100, n)));
                        n = Math.max(0, Math.min(100, n));
                    }
                    v[cat.intValue()] = n;
                } catch (NumberFormatException nfe) {
                    log.warning("[CustomSounds] " + VOLUME_CONFIG_NAME + " line " + lineNo + ": '" + val + "' is not a whole number, using " + defaultVolume(cat.intValue()));
                }
            }
        } catch (IOException e) {
            log.log(Level.WARNING, "[CustomSounds] could not read " + cfg, e);
        } finally {
            closeQuietly(r);
        }
        if (!(foundAdd && foundEnable && foundKey)) {
            // An older config: put the general settings (with their defaults) at the top, keep everything else.
            try {
                StringBuilder missing = new StringBuilder(GENERAL_HEADING);
                if (!foundAdd) missing.append(addBlock());
                if (!foundEnable) missing.append(enableBlock());
                if (!foundKey) missing.append(keyBlock());
                String old = readString(cfg);
                writeString(cfg, missing + old);
                log.info("[CustomSounds] added the new general settings to " + VOLUME_CONFIG_NAME);
            } catch (Throwable t) {
                log.log(Level.WARNING, "[CustomSounds] could not add the general settings to " + VOLUME_CONFIG_NAME, t);
            }
        }
        return v;
    }

    // ------------------------------------------------------------------ data types

    /** One audio file that a pack supplies. */
    static final class Entry {
        final String name;   // path inside the pool, e.g. "step/grass1.ogg"  (what hr.a() expects)
        final File file;
        final String pack;
        Entry(String name, File file, String pack) { this.name = name; this.file = file; this.pack = pack; }
    }

    /** The merged result of all packs for all pools. */
    static final class Plan {
        @SuppressWarnings("unchecked")
        final LinkedHashMap<String, List<Entry>>[] overrides = new LinkedHashMap[4];
        @SuppressWarnings("unchecked")
        final Map<String, String>[] owner = new HashMap[4];
        int accepted, skippedLower, skippedBad;
        Plan() {
            for (int i = 0; i < 4; i++) {
                overrides[i] = new LinkedHashMap<String, List<Entry>>();
                owner[i] = new HashMap<String, String>();
            }
        }
        int keyCount() { int n = 0; for (int i = 0; i < 4; i++) n += overrides[i].size(); return n; }
    }

    // ------------------------------------------------------------------ runtime state

    private Plan plan;
    private boolean ready;            // plan built
    private boolean disabled;
    private boolean uiFailed;
    private boolean wrapFailed;
    private int errors;
    private int frame;
    private final Object[] pools = new Object[4];                         // cached hr instances
    @SuppressWarnings("unchecked")
    private final Map<String, List<Object>>[] mine = new HashMap[4];      // key -> bh entries we registered
    private final Set<Object> mineSet = Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>());
    @SuppressWarnings("unchecked")
    private final Map<String, List<Object>>[] stash = new HashMap[4];     // key -> original entries we removed
    private final Lava lava = new Lava();
    private boolean announced;

    private static mod_CustomSounds instance;
    static volatile int loadGeneration;               // bumped by every "Reload sounds"
    static volatile boolean reloading;                // "Reload sounds" is running
    private static volatile Plan pendingPlan;         // built in the background, applied on the game thread

    public mod_CustomSounds() {
        instance = this;
        for (int i = 0; i < 4; i++) { mine[i] = new HashMap<String, List<Object>>(); stash[i] = new HashMap<String, List<Object>>(); }
        // ModLoader only calls OnTickInGame / OnTickInGUI for mods that register for them.
        // (false = call every frame; tick() throttles itself.) GUI hook covers the main menu,
        // where the game finishes installing its original sounds.
        ModLoader.SetInGameHook(this, true, false);
        ModLoader.SetInGUIHook(this, true, false);
    }

    // ------------------------------------------------------------------ BaseMod hooks

    @Override
    public String Version() {
        return VERSION;
    }

    @Override
    public void ModsLoaded() {
        try {
            File dir = configDir();
            plan = buildPlan(dir, log());
            volume = loadVolumes(dir, log());
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < volume.length; i++) {
                if (volume[i] != 100) sb.append(sb.length() > 0 ? ", " : "").append(CAT_NAMES[i]).append('=').append(volume[i]);
            }
            log().info("[CustomSounds] volume settings that differ from 100: " + (sb.length() > 0 ? sb : "none"));
            ready = true;
        } catch (Throwable t) {
            log().log(Level.SEVERE, "[CustomSounds] failed to load", t);
            disabled = true;
        }
    }

    @Override
    public boolean OnTickInGame(Minecraft mc) {
        tick(mc);
        return true;     // returning false would unregister the hook
    }

    @Override
    public boolean OnTickInGUI(Minecraft mc, da gui) {
        // Add the Sounds... button to the Options screen that is open, in place (the screen itself is not
        // replaced, so anything other mods add to it, e.g. a FOV slider, stays).
        if (!disabled && ready && !uiFailed && !wrapFailed && addOptionsButton && gui instanceof co) {
            try {
                addSoundsButton(gui);
            } catch (Throwable t) {
                uiFailed = true;
                log().log(Level.WARNING, "[CustomSounds] could not add the Sounds... button to the Options screen", t);
            }
        }
        tick(mc);
        return true;
    }

    private static Logger log() {
        return ModLoader.getLogger();
    }

    /**
     * The game downloads/installs its original sounds on a background thread that may still
     * be running when we start, so we re-check periodically and strip any original that
     * shows up under a name a pack provides. This is cheap (one hash lookup per overridden name).
     */
    private void tick(Minecraft mc) {
        if (disabled || !ready || mc == null) return;
        try {
            if (mc.B == null) return;

            if (!wrapFailed && !(mc.B instanceof Wrap)) {
                try {
                    installWrap(mc);
                    log().info("[CustomSounds] volume control active");
                } catch (Throwable t) {
                    wrapFailed = true;
                    log().log(Level.SEVERE, "[CustomSounds] could not hook the sound manager - volume settings will not apply", t);
                }
            }

            handleKeybind(mc);
            lava.tick(mc, mineSet);
            if (mc.B instanceof Wrap) ((Wrap) mc.B).syncDiscVolume();

            Plan np = pendingPlan;
            if (np != null) {
                pendingPlan = null;
                try {
                    applyReload(mc, np);
                    log().info("[CustomSounds] sounds reloaded (" + np.keyCount() + " sound name(s) overridden)");
                } finally {
                    reloading = false;
                }
            }

            if (plan != null && plan.keyCount() > 0 && (++frame % 5) == 0) reconcileAll(mc);
            errors = 0;
        } catch (Throwable t) {
            // ConcurrentModification while the game thread is installing resources is harmless;
            // we simply retry on the next check.
            if (++errors == 1 || errors % 50 == 0) log().log(Level.WARNING, "[CustomSounds] retrying after error", t);
            if (errors > 500) {
                disabled = true;
                log().severe("[CustomSounds] too many errors, disabling.");
            }
        }
    }

    // ------------------------------------------------------------------ pool access

    /** Looks a private field up on the object's class or any superclass (the Wrap subclasses yo). */
    static Object findPool(Object soundManager, String fieldName) {
        for (Class<?> c = soundManager.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(fieldName);
                f.setAccessible(true);
                return f.get(soundManager);
            } catch (NoSuchFieldException e) {
                // try the superclass
            } catch (Throwable t) {
                return null;
            }
        }
        return null;
    }

    private static Field mapField, listField;

    @SuppressWarnings("unchecked")
    private static Map<String, List<Object>> poolMap(hr pool) throws Exception {
        if (mapField == null) { mapField = hr.class.getDeclaredField("d"); mapField.setAccessible(true); }
        return (Map<String, List<Object>>) mapField.get(pool);
    }

    @SuppressWarnings("unchecked")
    private static List<Object> poolList(hr pool) throws Exception {
        if (listField == null) { listField = hr.class.getDeclaredField("e"); listField.setAccessible(true); }
        return (List<Object>) listField.get(pool);
    }

    /**
     * Makes {@code pool} contain only the pack sounds for every key in {@code overrides}.
     * Original entries for those keys are removed; keys that no pack provides are untouched.
     * Safe to call repeatedly.
     */
    static void reconcile(hr pool, Map<String, List<Entry>> overrides,
                          Map<String, List<Object>> registered, Set<Object> mineSet) throws Exception {
        reconcile(pool, overrides, registered, mineSet, new HashMap<String, List<Object>>());
    }

    static void reconcile(hr pool, Map<String, List<Entry>> overrides,
                          Map<String, List<Object>> registered, Set<Object> mineSet,
                          Map<String, List<Object>> stash) throws Exception {
        Map<String, List<Object>> map = poolMap(pool);
        List<Object> all = poolList(pool);
        for (Map.Entry<String, List<Entry>> o : overrides.entrySet()) {
            String key = o.getKey();

            // 1. remove anything under this key that is not ours (the vanilla / AudioMod entries)
            List<Object> cur = map.get(key);
            if (cur != null) {
                for (Iterator<Object> it = cur.iterator(); it.hasNext(); ) {
                    Object b = it.next();
                    if (!mineSet.contains(b)) {
                        it.remove();
                        List<Object> kept = stash.get(key);                // remembered, so Reload can restore it
                        if (kept == null) { kept = new ArrayList<Object>(); stash.put(key, kept); }
                        kept.add(b);
                        all.remove(b);
                        if (pool.a > 0) pool.a--;
                    }
                }
            }

            // 2. register ours once
            if (!registered.containsKey(key)) {
                List<Object> list = new ArrayList<Object>();
                for (Entry e : o.getValue()) {
                    Object b = pool.a(e.name, e.file);       // hr.a(String, File) returns the new bh
                    mineSet.add(b);
                    list.add(b);
                }
                registered.put(key, list);
            }
        }
    }

    /** Patches every pool the plan touches (cheap when nothing changed). */
    private void reconcileAll(Minecraft mc) throws Exception {
        for (int p = 0; p < 4; p++) {
            if (plan.overrides[p].isEmpty()) continue;
            if (pools[p] == null) {
                pools[p] = findPool(mc.B, POOL_FIELDS[p]);
                if (pools[p] == null) continue;           // e.g. no AudioMod -> no cave pool
            }
            reconcile((hr) pools[p], plan.overrides[p], mine[p], mineSet, stash[p]);
        }
        if (!announced && plan.keyCount() > 0) {
            announced = true;
            log().info("[CustomSounds] sound pools patched (" + plan.keyCount() + " sound name(s) overridden)");
        }
    }

    // ------------------------------------------------------------------ key binding

    private static volatile int keyCode = Integer.MIN_VALUE;   // MIN_VALUE = not resolved yet, 0 = unusable
    private boolean keyWasDown;
    private boolean keyFailed;

    /** LWJGL key number for openGuiKey (falls back to U when the name is not a key). */
    static int resolveKey() throws Exception {
        int code = keyCode;
        if (code != Integer.MIN_VALUE) return code;
        Class<?> kb = Class.forName("org.lwjgl.input.Keyboard");
        java.lang.reflect.Method index = kb.getMethod("getKeyIndex", String.class);
        String name = openGuiKey.trim();
        code = ((Integer) index.invoke(null, name.toUpperCase(Locale.ENGLISH))).intValue();
        if (code == 0) {
            log().warning("[CustomSounds] openGuiKey '" + name + "' is not a key name, using U");
            code = ((Integer) index.invoke(null, "U")).intValue();
        }
        keyCode = code;
        return code;
    }

    /** Opens the Sounds screen when the key is pressed during the game (not while another screen is open). */
    private void handleKeybind(Minecraft mc) {
        if (!enableKeybind || keyFailed || uiFailed) { keyWasDown = false; return; }
        try {
            int code = resolveKey();
            boolean down = ((Boolean) Class.forName("org.lwjgl.input.Keyboard").getMethod("isKeyDown", int.class)
                    .invoke(null, Integer.valueOf(code))).booleanValue();
            if (down && !keyWasDown && mc.f != null && mc.r == null) {
                mc.a(new SoundsScreen(null, PAGE_MAIN));     // no parent: "Done" resumes the game
            }
            keyWasDown = down;
        } catch (Throwable t) {
            keyFailed = true;
            log().log(Level.WARNING, "[CustomSounds] the key binding does not work", t);
        }
    }

    /** Puts the pools back as the game had them, then applies a freshly built plan. Game thread only. */
    private void applyReload(Minecraft mc, Plan np) throws Exception {
        List<String> given = new ArrayList<String>();
        for (int p = 0; p < 4; p++) {
            if (pools[p] instanceof hr) {
                restore((hr) pools[p], mine[p], stash[p], POOL_RESOURCE_DIRS[p]);
                for (String key : mine[p].keySet()) {
                    if (np.overrides[p].containsKey(key)) continue;       // still provided by a pack
                    List<Object> now = poolMap((hr) pools[p]).get(key);
                    given.add(POOL_LABELS[p] + ":" + key + "=" + (now == null ? 0 : now.size()) + " original file(s)");
                }
            }
            mine[p].clear();
            stash[p].clear();
        }
        mineSet.clear();
        plan = np;
        announced = false;
        reconcileAll(mc);
        if (!given.isEmpty()) log().info("[CustomSounds] back to the game's own sounds: " + given);
    }

    /** Removes our entries from a pool and gives back the original ones we had taken out. */
    static void restore(hr pool, Map<String, List<Object>> registered, Map<String, List<Object>> stash) throws Exception {
        restore(pool, registered, stash, new String[0]);
    }

    static void restore(hr pool, Map<String, List<Object>> registered, Map<String, List<Object>> stash,
                        String[] resourceDirs) throws Exception {
        Map<String, List<Object>> map = poolMap(pool);
        List<Object> all = poolList(pool);
        for (Map.Entry<String, List<Object>> r : registered.entrySet()) {
            List<Object> cur = map.get(r.getKey());
            if (cur == null) continue;
            for (Object b : r.getValue()) {
                if (cur.remove(b)) {
                    all.remove(b);
                    if (pool.a > 0) pool.a--;
                }
            }
            if (cur.isEmpty()) map.remove(r.getKey());
        }
        for (Map.Entry<String, List<Object>> r : stash.entrySet()) {
            List<Object> cur = map.get(r.getKey());
            if (cur == null) { cur = new ArrayList<Object>(); map.put(r.getKey(), cur); }
            for (Object b : r.getValue()) {
                cur.add(b);
                all.add(b);
                pool.a++;
            }
        }
        // Safety net: a sound we replaced that has no original left in the pool (it was never remembered, e.g.
        // the game installed it after we took it out) is installed again from the game's resources folder.
        for (String key : registered.keySet()) {
            List<Object> cur = map.get(key);
            if (cur != null && !cur.isEmpty()) continue;
            for (String dir : resourceDirs) reinstallOriginals(pool, key, new File(resourcesDir(), dir), "");
        }
    }

    /** Registers the game's own files that belong to pool key {@code key} (same naming as hr.a). */
    private static void reinstallOriginals(hr pool, String key, File dir, String prefix) {
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (f.getName().startsWith(".")) continue;
            if (f.isDirectory()) {
                reinstallOriginals(pool, key, f, prefix + f.getName() + "/");
                continue;
            }
            String rel = prefix + f.getName();
            int dot = rel.indexOf('.');
            if (dot <= 0) continue;
            String k = rel.substring(0, dot);
            if (pool.b) {
                int end = k.length();
                while (end > 0 && Character.isDigit(k.charAt(end - 1))) end--;
                k = k.substring(0, end);
            }
            if (k.replace('/', '.').equals(key)) pool.a(rel, f);
        }
    }

    /**
     * "Reload sounds": re-reads customsounds.config and the packs in the background; the result is applied by
     * the next tick. Returns false if nothing was started.
     */
    static boolean requestReload() {
        final mod_CustomSounds m = instance;
        if (m == null || m.disabled || !m.ready || reloading) return false;
        reloading = true;
        loadGeneration++;
        final File dir = configDir();
        Thread t = new Thread("CustomSounds-reload") {
            @Override public void run() {
                try {
                    pendingPlan = buildPlan(dir, log());
                } catch (Throwable e) {
                    log().log(Level.WARNING, "[CustomSounds] reload failed", e);
                    reloading = false;
                }
            }
        };
        t.setDaemon(true);
        t.start();
        return true;
    }

    // ------------------------------------------------------------------ volume: sound manager wrapper

    static Object allocate(Class<?> c) throws Exception {
        Class<?> uc = Class.forName("sun.misc.Unsafe");
        Field f = uc.getDeclaredField("theUnsafe");
        f.setAccessible(true);
        Object unsafe = f.get(null);
        return uc.getMethod("allocateInstance", Class.class).invoke(unsafe, c);
    }

    /**
     * Replaces Minecraft.B (the sound manager, class yo - or AudioMod's replacement of it) with a
     * subclass that scales the volume of everything it plays. All state is copied across, the pools
     * stay shared, and nothing else in the game holds a reference to the old object.
     */
    static void installWrap(Minecraft mc) throws Exception {
        Object old = mc.B;
        Object wrap = allocate(Wrap.class);       // no constructor: yo() would create fresh empty pools
        for (Class<?> k = old.getClass(); k != null && k != Object.class; k = k.getSuperclass()) {
            for (Field f : k.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                f.setAccessible(true);
                f.set(wrap, f.get(old));
            }
        }
        mc.B = (yo) wrap;
    }

    /** Sound manager subclass: scales volume per category. Only instantiated via allocate(). */
    static final class Wrap extends yo {
        private static Field ssField, optField;
        private static Method mSetVolume, mPlaying;
        private static int musicCat = -1;           // -1 = normal music, left to the game's own Music slider

        private static Object ss() {
            try {
                if (ssField == null) { ssField = yo.class.getDeclaredField("a"); ssField.setAccessible(true); }
                return ssField.get(null);
            } catch (Throwable t) { return null; }
        }

        private static boolean playing(String source) {
            try {
                Object s = ss();
                if (s == null) return false;
                if (mPlaying == null) mPlaying = s.getClass().getMethod("playing", String.class);
                return ((Boolean) mPlaying.invoke(s, source)).booleanValue();
            } catch (Throwable t) { return false; }
        }

        private static void setVolume(String source, float v) {
            try {
                Object s = ss();
                if (s == null) return;
                if (mSetVolume == null) mSetVolume = s.getClass().getMethod("setVolume", String.class, float.class);
                mSetVolume.invoke(s, source, Float.valueOf(Math.max(0f, Math.min(1f, v))));
            } catch (Throwable t) { /* leave the game's own volume */ }
        }

        private kv options() {
            try {
                if (optField == null) { optField = yo.class.getDeclaredField("f"); optField.setAccessible(true); }
                return (kv) optField.get(this);
            } catch (Throwable t) { return null; }
        }

        // 3D sound effects: everything the world plays (steps, mobs, blocks, rain, ...)
        @Override
        public void b(String name, float x, float y, float z, float vol, float pitch) {
            float m = mul(name);
            if (m != 1.0f) {
                if (m <= 0f) return;
                vol *= m;
            }
            super.b(name, x, y, z, vol, pitch);
        }

        // flat (non-positional) sounds: menu clicks and the like
        @Override
        public void a(String name, float vol, float pitch) {
            float m = mul(name);
            if (m != 1.0f) {
                if (m <= 0f) return;
                vol *= m;
            }
            super.a(name, vol, pitch);
        }

        // jukebox records
        @Override
        public void a(String name, float x, float y, float z, float vol, float pitch) {
            super.a(name, x, y, z, vol, pitch);
            if (name != null) {
                kv o = options();
                if (o != null) {
                    lastDisc = 0.5F * o.b * mulCat(C_DISC);                  // the game uses 0.5 * sound volume
                    setVolume("streaming", lastDisc);
                }
            }
        }

        private float lastDisc = -1f;

        /** Called every frame (in game and in menus): follows the Disc slider / game Sound slider while a disc plays. */
        void syncDiscVolume() {
            kv o = options();
            if (o == null) return;
            float want = 0.5F * o.b * mulCat(C_DISC);
            if (want == lastDisc) return;
            if (playing("streaming")) {
                setVolume("streaming", want);
                lastDisc = want;
            }
        }

        private static Field timerField;

        /** The game's countdown to the next music track (private int i); -1 if it cannot be read. */
        private int musicTimer() {
            try {
                if (timerField == null) { timerField = yo.class.getDeclaredField("i"); timerField.setAccessible(true); }
                return timerField.getInt(this);
            } catch (Throwable t) { return -1; }
        }

        // called every tick: starts background music
        @Override
        public void c() {
            int before = musicTimer();
            boolean was = playing("BgMusic");
            super.c();
            int after = musicTimer();
            // The game counts the timer down while no music plays and resets it to a large value the moment it
            // starts a track. That is a synchronous signal; asking the audio engine "is it playing yet?" is not,
            // because the engine starts sources on its own thread a moment later.
            boolean started = (before >= 0 && after >= 0) ? after > before : (!was && playing("BgMusic"));
            if (started) {
                musicCat = pickMusicCategory(this);
                if (musicCat >= 0) applyMusic();
            }
        }

        // called when the options change: the game resets the music volume
        @Override
        public void a() {
            super.a();
            if (musicCat >= 0 && playing("BgMusic")) applyMusic();
        }

        private void applyMusic() {
            kv o = options();
            if (o != null && musicCat >= 0) setVolume("BgMusic", o.a * mulCat(musicCat));   // the game uses the music volume
        }
    }

    /** AudioMod plays cave music (pool "cave") when the player cannot see the sky. -1 = normal music (not scaled). */
    static int pickMusicCategory(Object soundManager) {
        try {
            if (findPool(soundManager, "cave") == null) return -1;
            Minecraft mc = ModLoader.getMinecraftInstance();
            if (mc == null || mc.h == null || mc.f == null) return -1;
            boolean sky = mc.f.l(floor(mc.h.aM), floor(mc.h.aN), floor(mc.h.aO));
            return sky ? -1 : C_CAVEMUSIC;
        } catch (Throwable t) {
            return -1;
        }
    }

    static int floor(double d) {
        int i = (int) d;
        return d < (double) i ? i - 1 : i;
    }

    // ------------------------------------------------------------------ lava sounds (backport from 1.2.1)

    /**
     * Minecraft 1.2.1 added two lava sounds to BlockFluid's random display tick. On a lava surface
     * (air above that is not an opaque block):
     *   - 1 in 100 per visit: spawn the "lava" bubble particle and play liquid.lavapop at the bubble
     *     (volume 0.2-0.4, pitch 0.9-1.05)
     *   - 1 in 200 per visit: play liquid.lava at the block (volume 0.2-0.4, pitch 0.9-1.05)
     * b1.7.3 already spawns the bubble particle, so the pop sound is triggered from that particle (it
     * lines up exactly with the bubble), and the ambient sound is rolled with the same sampling the
     * game uses for random display ticks (1000 random spots within 16 blocks of the player per tick).
     * Neither does anything unless the Lava volume is above 0 and a pack provides the sound files.
     */
    static final class Lava {
        private WeakReference<fd> worldRef = new WeakReference<fd>(null);
        private Listener listener;
        private final Random rand = new Random();
        private long lastTime = Long.MIN_VALUE;
        private int checkCounter;
        private boolean soundPresent;

        void tick(Minecraft mc, Set<Object> mineSet) {
            fd w = mc.f;
            if (w == null || mc.h == null) return;
            if (worldRef.get() != w) {                       // new world (also after changing dimension)
                worldRef = new WeakReference<fd>(w);
                listener = new Listener(w, rand);
                w.a(listener);
                lastTime = Long.MIN_VALUE;
            }
            if (volume[C_LAVA] <= 0) return;                 // disabled: no work at all
            if ((checkCounter++ % 40) == 0) soundPresent = hasLavaSound(mc);
            if (!soundPresent) return;

            long t = w.t();
            if (t == lastTime) return;                       // one pass per game tick, not per frame
            lastTime = t;
            if (mc.o) return;                                // game paused

            int px = floor(mc.h.aM), py = floor(mc.h.aN), pz = floor(mc.h.aO);
            for (int i = 0; i < 1000; i++) {
                int x = px + rand.nextInt(16) - rand.nextInt(16);
                int y = py + rand.nextInt(16) - rand.nextInt(16);
                int z = pz + rand.nextInt(16) - rand.nextInt(16);
                int id = w.a(x, y, z);
                if (id != 10 && id != 11) continue;           // flowing / still lava
                if (w.f(x, y + 1, z) != ln.a || w.g(x, y + 1, z)) continue;
                if (rand.nextInt(200) == 0) {
                    w.a((double) x, (double) y, (double) z, "liquid.lava",
                            0.2F + rand.nextFloat() * 0.2F, 0.9F + rand.nextFloat() * 0.15F);
                }
            }
        }

        /** True when the sound pool has a lava sound (so the sampling work is worth doing). */
        private static boolean hasLavaSound(Minecraft mc) {
            try {
                Object pool = findPool(mc.B, "b");
                if (!(pool instanceof hr)) return false;
                Map<String, List<Object>> m = poolMap((hr) pool);
                List<Object> a = m.get("liquid.lava"), b = m.get("liquid.lavapop");
                return (a != null && !a.isEmpty()) || (b != null && !b.isEmpty());
            } catch (Throwable t) {
                return false;
            }
        }

        /** World listener: plays the lava pop together with the game's own lava bubble particle. */
        static final class Listener implements pm {
            private final fd world;
            private final Random rand;
            Listener(fd world, Random rand) { this.world = world; this.rand = rand; }

            public void a(String name, double x, double y, double z, double vx, double vy, double vz) {
                if (volume[C_LAVA] > 0 && "lava".equals(name)) {
                    world.a(x, y, z, "liquid.lavapop", 0.2F + rand.nextFloat() * 0.2F, 0.9F + rand.nextFloat() * 0.15F);
                }
            }

            // the rest of the interface is not needed
            public void a(int i, int j, int k) { }
            public void b(int i, int j, int k, int l, int m, int n) { }
            public void a(String name, double x, double y, double z, float vol, float pitch) { }
            public void a(sn entity) { }
            public void b(sn entity) { }
            public void e() { }
            public void a(String record, int i, int j, int k) { }
            public void a(int i, int j, int k, ow tileEntity) { }
            public void a(gs player, int i, int j, int k, int l, int m) { }
        }
    }


    // ------------------------------------------------------------------ menu: Options > Sounds...

    static final int BTN_SOUNDS = 300, BTN_LIQUIDS = 301, BTN_MISC = 302, BTN_FOLDER = 303, BTN_RELOAD = 304, BTN_DONE = 200;
    static final int PAGE_MAIN = 0, PAGE_LIQUIDS = 1, PAGE_MISC = 2;
    /** Slider order per page: row by row, left column then right column. */
    static final int[][] PAGES = {
        {C_ANIMALS, C_HOSTILE, C_DAMAGE, C_STEP, C_FIRE, C_EXPLOSION, C_PORTAL, C_WEATHER, C_CAVE, C_PISTON},
        {C_WATER, C_LAVA, C_SPLASH, C_FIZZ},
        {C_DISC, C_NOTES, C_PICKUP, C_DOOR, C_FUSE, C_CLICK, C_BOBBER, C_BOW}
    };
    static final String[] PAGE_TITLES = {"Sounds", "Liquids", "Misc"};

    /**
     * Adds "Sounds..." right after "Controls..." to the open Options screen (once per layout of the screen:
     * the game rebuilds the button list when the window is resized, and this runs again then).
     * Positions are taken from the buttons already there, so extra buttons/sliders from other mods are kept.
     */
    static void addSoundsButton(da gui) {
        java.util.List list = gui.e;
        if (list == null) return;
        ke controls = null, video = null, done = null;
        for (int i = 0; i < list.size(); i++) {
            Object o = list.get(i);
            if (!(o instanceof ke)) continue;
            ke k = (ke) o;
            if (k.f == BTN_SOUNDS) return;                 // already added
            if (k.f == 100) controls = k;
            else if (k.f == 101) video = k;
            else if (k.f == 200) done = k;
        }
        if (controls == null || done == null) return;      // screen not built yet (or not the Options screen)
        int need = 48 - (done.d - controls.d);             // room for one more 24px row between Controls and Done
        if (need > 0) {
            controls.d -= need;
            if (video != null) video.d -= need;
        }
        int at = list.indexOf(controls) + 1;
        list.add(at, new SoundsButton(gui, controls.c, controls.d + 24, controls.a, controls.b));
    }

    /** The "Sounds..." button on the Options screen: opens the Sounds screen when clicked. */
    static final class SoundsButton extends ke {
        private final da screen;
        SoundsButton(da screen, int x, int y, int w, int h) {
            super(BTN_SOUNDS, x, y, w, h, "Sounds...");
            this.screen = screen;
        }
        @Override
        public boolean c(Minecraft mc, int mouseX, int mouseY) {
            if (!super.c(mc, mouseX, mouseY)) return false;
            mc.a(new SoundsScreen(screen, PAGE_MAIN));
            return true;
        }
    }

    /**
     * Vertical layout shared by the three screens, for a screen of the given height:
     * {first slider row, row spacing, Liquids/Misc button row, folder button, Done button, title}.
     * The Done button sits at the same height on every page.
     */
    static int[] layout(int height) {
        boolean tight = height < 232;                    // very small window: squeeze a little
        int step = tight ? 22 : 24;
        int gap = tight ? 10 : 12;
        int nav = 4 * step + 20 + gap;                   // offsets from the first row: below the five slider rows
        int folder = nav + 20 + gap;
        int done = folder + 20 + (tight ? 2 : 4);
        // Aligned from the top like the game's own Options / Video Settings screens (first row at height/6);
        // only pushed up when the whole stack would not fit under that.
        int y0 = Math.max(24, Math.min(height / 6, height - 4 - (done + 20)));
        return new int[]{y0, step, y0 + nav, y0 + folder, y0 + done, Math.min(20, y0 - 12)};
    }

    /** One of the three sound screens: Sounds (main), Liquids..., Misc.... */
    static final class SoundsScreen extends da {
        private final da parent;
        private final int page;
        private ke reloadButton;

        SoundsScreen(da parent, int page) {
            this.parent = parent;
            this.page = page;
        }

        @Override
        public void b() {
            int[] cats = PAGES[page];
            int[] lay = layout(d);
            int left = c / 2 - 155, right = c / 2 + 5;
            for (int i = 0; i < cats.length; i++) {
                int x = (i % 2 == 0) ? left : right;
                int y = lay[0] + (i / 2) * lay[1];
                e.add(new Slider(1000 + cats[i], x, y, 150, UI_LABELS[cats[i]], cats[i]));
            }
            if (page == PAGE_MAIN) {
                e.add(new ke(BTN_LIQUIDS, left, lay[2], 150, 20, "Liquids..."));
                e.add(new ke(BTN_MISC, right, lay[2], 150, 20, "Misc..."));
                e.add(new ke(BTN_FOLDER, left, lay[3], 150, 20, "Open sound pack folder"));
                ke reload = new ke(BTN_RELOAD, right, lay[3], 150, 20, "Reload sounds");
                if (reloading) { reload.e = "Reloading..."; reload.g = false; }
                reloadButton = reload;
                e.add(reload);
            }
            e.add(new ke(BTN_DONE, c / 2 - 75, lay[4], 150, 20, "Done"));
        }

        @Override
        protected void a(ke button) {
            if (!button.g) return;
            switch (button.f) {
                case BTN_DONE:
                    saveVolumes();
                    b.a(parent);
                    break;
                case BTN_LIQUIDS:
                    b.a(new SoundsScreen(this, PAGE_LIQUIDS));
                    break;
                case BTN_MISC:
                    b.a(new SoundsScreen(this, PAGE_MISC));
                    break;
                case BTN_FOLDER:
                    openFolder(button);
                    break;
                case BTN_RELOAD:
                    if (requestReload()) {
                        button.e = "Reloading...";
                        button.g = false;
                    }
                    break;
                default:
                    break;                              // sliders handle themselves
            }
        }

        @Override
        public void a(int mouseX, int mouseY, float partialTicks) {
            if (reloadButton != null && !reloading && !reloadButton.g) {     // finished: back to normal
                reloadButton.e = "Reload sounds";
                reloadButton.g = true;
            }
            i();                                        // the dirt / world-dimming background
            a(g, PAGE_TITLES[page], c / 2, layout(d)[5], 16777215);
            super.a(mouseX, mouseY, partialTicks);      // draws the buttons and sliders
        }
    }

    /** A 0-100 % slider for one sound category, drawn like the game's own sliders. */
    static final class Slider extends ke {
        private final int cat;
        private final String label;
        private float value;
        private boolean dragging;

        Slider(int id, int x, int y, int width, String label, int cat) {
            super(id, x, y, width, 20, label);
            this.cat = cat;
            this.label = label;
            this.value = Math.max(0f, Math.min(1f, volume[cat] / 100f));
            updateText();
        }

        int percent() {
            return volume[cat];
        }

        private void updateText() {
            int pct = volume[cat];
            e = label + ": " + (pct == 0 ? "OFF" : pct + "%");
        }

        private void setFromMouse(int mouseX) {
            float v = (float) (mouseX - (c + 4)) / (float) (a - 8);
            if (v < 0f) v = 0f;
            if (v > 1f) v = 1f;
            int pct = Math.round(v * 100f);
            volume[cat] = pct;
            value = pct / 100f;                         // the knob snaps to whole percents
            updateText();
        }

        @Override
        protected int a(boolean hovered) {
            return 0;                                   // no hover highlight on the track
        }

        // called while the button is drawn: moves the knob while dragging, then draws it
        @Override
        protected void b(Minecraft mc, int mouseX, int mouseY) {
            if (!h) return;
            if (dragging) setFromMouse(mouseX);
            glWhite();
            int kx = c + (int) (value * (float) (a - 8));
            b(kx, d, 0, 66, 4, 20);
            b(kx + 4, d, 196, 66, 4, 20);
        }

        @Override
        public boolean c(Minecraft mc, int mouseX, int mouseY) {
            if (super.c(mc, mouseX, mouseY)) {
                setFromMouse(mouseX);
                dragging = true;
                return true;
            }
            return false;
        }

        @Override
        public void a(int mouseX, int mouseY) {
            if (dragging) {
                dragging = false;
                saveVolumes();                          // keep customsounds-volume.config in sync
            }
        }

        private static Method glColor;
        private static boolean glTried;

        /** GL11.glColor4f(1,1,1,1) through reflection (LWJGL is not needed to compile the mod). */
        private static void glWhite() {
            try {
                if (!glTried) {
                    glTried = true;
                    glColor = Class.forName("org.lwjgl.opengl.GL11")
                            .getMethod("glColor4f", float.class, float.class, float.class, float.class);
                }
                if (glColor != null) glColor.invoke(null, 1f, 1f, 1f, 1f);
            } catch (Throwable t) {
                glColor = null;
            }
        }
    }

    /** Opens .minecraft/mods/customsounds in the system's file manager (off the game thread). */
    static void openFolder(final ke button) {
        final File dir = configDir();
        if (!dir.isDirectory()) dir.mkdirs();
        Thread t = new Thread("CustomSounds-open-folder") {
            public void run() {
                if (!openInFileManager(dir)) button.e = "Could not open folder";
            }
        };
        t.setDaemon(true);
        t.start();
    }

    static boolean openInFileManager(File dir) {
        try {
            if (java.awt.Desktop.isDesktopSupported()
                    && java.awt.Desktop.getDesktop().isSupported(java.awt.Desktop.Action.OPEN)) {
                java.awt.Desktop.getDesktop().open(dir);
                return true;
            }
        } catch (Throwable ignored) {
            // fall through to the OS commands
        }
        try {
            String os = System.getProperty("os.name", "").toLowerCase(Locale.ENGLISH);
            String path = dir.getAbsolutePath();
            String[] cmd = os.contains("win") ? new String[]{"explorer.exe", path}
                    : os.contains("mac") ? new String[]{"open", path}
                    : new String[]{"xdg-open", path};
            Runtime.getRuntime().exec(cmd);
            return true;
        } catch (Throwable t) {
            log().log(Level.WARNING, "[CustomSounds] could not open " + dir, t);
            return false;
        }
    }

    // ------------------------------------------------------------------ plan building

    static Plan buildPlan(File dir, Logger log) {
        if (!dir.isDirectory() && !dir.mkdirs()) {
            log.warning("[CustomSounds] cannot create " + dir);
        }
        File cfg = new File(dir, CONFIG_NAME);
        if (!cfg.isFile()) {
            try { writeString(cfg, DEFAULT_CONFIG); log.info("[CustomSounds] created " + cfg); }
            catch (IOException e) { log.log(Level.WARNING, "[CustomSounds] could not write default config", e); }
        }
        Plan plan = new Plan();
        List<String> names = readConfig(cfg);
        File cache = new File(dir, ".cache");
        boolean tracker = trackerSupported();
        int index = 0;
        for (String name : names) {
            File packFile = resolvePack(dir, name);
            if (packFile == null) {
                log.warning("[CustomSounds] pack '" + name + "' listed in " + CONFIG_NAME + " was not found - skipped");
                continue;
            }
            int before = plan.accepted;
            try {
                File root = packFile;
                if (packFile.isFile()) root = extractZip(packFile, cache);
                scan(root, "", name, plan, tracker, log);
            } catch (Throwable t) {
                log.log(Level.WARNING, "[CustomSounds] could not read pack '" + name + "'", t);
                continue;
            }
            index++;
            log.info("[CustomSounds] pack #" + index + " '" + name + "': " + (plan.accepted - before) + " sound file(s) used");
        }
        log.info("[CustomSounds] " + plan.keyCount() + " sound name(s) overridden"
                + (plan.skippedLower > 0 ? ", " + plan.skippedLower + " file(s) ignored because a higher-priority pack already provides that sound" : "")
                + (plan.skippedBad > 0 ? ", " + plan.skippedBad + " file(s) skipped (invalid name)" : ""));
        return plan;
    }

    static List<String> readConfig(File cfg) {
        List<String> out = new ArrayList<String>();
        Set<String> seen = new HashSet<String>();
        BufferedReader r = null;
        try {
            r = new BufferedReader(new InputStreamReader(new FileInputStream(cfg), "UTF-8"));
            String line;
            while ((line = r.readLine()) != null) {
                int hash = line.indexOf('#');
                if (hash >= 0) line = line.substring(0, hash);
                for (String part : line.split(",")) {
                    String n = part.trim();
                    if (n.length() == 0) continue;
                    if (seen.add(n.toLowerCase(Locale.ENGLISH))) out.add(n);   // first mention wins
                }
            }
        } catch (IOException e) {
            // no config -> no packs
        } finally {
            closeQuietly(r);
        }
        return out;
    }

    static File resolvePack(File dir, String name) {
        File f = new File(dir, name);
        if (f.isDirectory() || (f.isFile() && name.toLowerCase(Locale.ENGLISH).endsWith(".zip"))) return f;
        File z = new File(dir, name + ".zip");
        if (z.isFile()) return z;
        // case-insensitive fallback (Windows users are used to it, Linux is not)
        File[] kids = dir.listFiles();
        if (kids != null) {
            for (File k : kids) {
                String kn = k.getName().toLowerCase(Locale.ENGLISH);
                String want = name.toLowerCase(Locale.ENGLISH);
                if (kn.equals(want) && (k.isDirectory() || kn.endsWith(".zip"))) return k;
                if (kn.equals(want + ".zip") && k.isFile()) return k;
            }
        }
        return null;
    }

    static boolean trackerSupported() {
        try { Class.forName("paulscode.sound.codecs.CodecIBXM"); return true; }
        catch (Throwable t) { return false; }
    }

    static boolean allowedExt(String ext, boolean tracker) {
        if (ext.equals("ogg") || ext.equals("wav")) return true;
        return tracker && (ext.equals("xm") || ext.equals("s3m") || ext.equals("mod"));
    }

    static int rootToPool(String seg) {
        if (seg.equals("sound") || seg.equals("newsound")) return POOL_SOUND;
        if (seg.equals("streaming")) return POOL_STREAMING;
        if (seg.equals("music") || seg.equals("newmusic")) return POOL_MUSIC;
        if (seg.equals("cavemusic")) return POOL_CAVE;
        return -1;
    }

    /** Walks a pack folder (or its extracted cache) in a stable, sorted order. */
    static void scan(File dir, String prefix, String pack, Plan plan, boolean tracker, Logger log) {
        File[] kids = dir.listFiles();
        if (kids == null) return;
        Arrays.sort(kids, new Comparator<File>() {
            public int compare(File a, File b) { return a.getName().compareToIgnoreCase(b.getName()); }
        });
        for (File k : kids) {
            String n = k.getName();
            if (n.startsWith(".")) continue;
            if (k.isDirectory()) scan(k, prefix + n + "/", pack, plan, tracker, log);
            else addFile(prefix + n, k, pack, plan, tracker, log);
        }
    }

    /** Applies the gap-filling rule for one file. relPath is relative to the pack root, '/' separated. */
    static void addFile(String relPath, File file, String pack, Plan plan, boolean tracker, Logger log) {
        String p = relPath.toLowerCase(Locale.ENGLISH);
        int dot = p.lastIndexOf('.');
        if (dot < 0 || !allowedExt(p.substring(dot + 1), tracker)) return;      // readme.txt etc.

        String[] seg = p.split("/");
        int ri = -1, pool = -1;
        for (int i = 0; i < seg.length - 1; i++) {
            pool = rootToPool(seg[i]);
            if (pool >= 0) { ri = i; break; }                                   // also copes with a wrapper folder
        }
        if (ri < 0) return;

        StringBuilder rel = new StringBuilder();
        for (int i = ri + 1; i < seg.length; i++) {
            if (rel.length() > 0) rel.append('/');
            rel.append(seg[i]);
        }
        String name = rel.toString();
        String noExt = name.substring(0, name.lastIndexOf('.'));
        if (noExt.length() == 0 || noExt.indexOf('.') >= 0 || noExt.endsWith("/") || noExt.startsWith("/")) {
            plan.skippedBad++;
            log.warning("[CustomSounds] skipped '" + relPath + "' (dots are only allowed before the file extension)");
            return;
        }

        // Same rule as hr.a(): see below.
        // Streaming (music discs): the disc names themselves end in digits ("13"), so "13" is kept as a name and
        // "13" + digits ("131", "132", ...) are its variants. Any other name (cat1, cat2 -> cat) strips digits.
        String key = noExt;
        boolean isDigitsOnly = true;
        for (int i = 0; i < key.length(); i++) if (!Character.isDigit(key.charAt(i))) isDigitsOnly = false;
        if (pool == POOL_STREAMING && isDigitsOnly && key.startsWith("13")) {
            key = "13";
        } else {
            int end = key.length();
            while (end > 0 && Character.isDigit(key.charAt(end - 1))) end--;
            key = key.substring(0, end);
        }
        if (key.length() == 0 || key.endsWith("/")) {
            plan.skippedBad++;
            log.warning("[CustomSounds] skipped '" + relPath + "' (name consists only of digits)");
            return;
        }
        key = key.replace('/', '.');

        String owner = plan.owner[pool].get(key);
        if (owner == null) {
            plan.owner[pool].put(key, pack);
            plan.overrides[pool].put(key, new ArrayList<Entry>());
        } else if (!owner.equals(pack)) {
            plan.skippedLower++;                // an earlier pack already provides this sound
            return;
        }
        List<Entry> variants = plan.overrides[pool].get(key);
        // The audio engine caches decoded sounds by this identifier (the entry name), so each load of the packs
        // gets its own tag: otherwise "Reload sounds" would keep playing the old audio of a changed file, or
        // the game's original lava.ogg instead of the pack's.
        int extAt = name.lastIndexOf('.');
        String tag = ".cs" + loadGeneration;
        String entryName = name.substring(0, extAt) + tag + name.substring(extAt);
        if (pool == POOL_STREAMING) {
            // The streaming pool does not strip digits when it registers a file, so give every variant the
            // same pool key ("cat") and a unique file identifier ("cat.2.ogg").
            entryName = key + tag + "." + variants.size() + name.substring(extAt);
        }
        variants.add(new Entry(entryName, file, pack));
        plan.accepted++;
    }

    // ------------------------------------------------------------------ zip support

    /**
     * Extracts audio files from a zip into its own cache folder. The folder name contains a fingerprint of the
     * zip's contents (entry names, sizes and checksums), so a changed zip always gets a fresh, empty folder and
     * old extractions can never leak into it, even when they cannot be deleted (Windows keeps files open while
     * the sound engine streams them). Older folders of the same zip are removed on a best-effort basis.
     */
    static File extractZip(File zip, File cacheRoot) throws IOException {
        String safe = zip.getName().replaceAll("[^A-Za-z0-9._-]", "_");
        boolean tracker = trackerSupported();
        File out = new File(cacheRoot, safe + "." + zipFingerprint(zip, tracker));
        File stamp = new File(out, ".stamp");

        // remove leftovers of earlier versions of this zip (the old layout used the bare zip name)
        File[] old = cacheRoot.listFiles();
        if (old != null) {
            for (File f : old) {
                String n = f.getName();
                if (f.equals(out) || !f.isDirectory()) continue;
                if (n.equals(safe) || (n.startsWith(safe + ".") && n.substring(safe.length() + 1).matches("[0-9a-f]{16}"))) deleteRecursive(f);
            }
        }

        if (stamp.isFile()) return out;                       // this exact version is already extracted completely

        deleteRecursive(out);
        if (!out.mkdirs() && !out.isDirectory()) throw new IOException("cannot create " + out);
        String outCanon = out.getCanonicalPath() + File.separator;

        ZipInputStream zin = new ZipInputStream(new BufferedInputStream(new FileInputStream(zip)));
        try {
            ZipEntry ze;
            byte[] buf = new byte[16384];
            while ((ze = zin.getNextEntry()) != null) {
                if (ze.isDirectory()) continue;
                String en = ze.getName().replace('\\', '/');
                int dot = en.lastIndexOf('.');
                if (dot < 0 || !allowedExt(en.substring(dot + 1).toLowerCase(Locale.ENGLISH), tracker)) continue;
                File dest = new File(out, en);
                if (!dest.getCanonicalPath().startsWith(outCanon)) continue;    // zip-slip guard
                File parent = dest.getParentFile();
                if (!parent.isDirectory() && !parent.mkdirs()) throw new IOException("cannot create " + parent);
                OutputStream os = new BufferedOutputStream(new FileOutputStream(dest));
                try {
                    int n;
                    while ((n = zin.read(buf)) > 0) os.write(buf, 0, n);
                } finally {
                    os.close();
                }
            }
        } finally {
            zin.close();
        }
        writeString(stamp, "complete");
        return out;
    }

    /** 16 hex digits identifying the zip's content: entry names, sizes and CRCs, plus the tracker setting. */
    static String zipFingerprint(File zip, boolean tracker) throws IOException {
        java.util.zip.ZipFile zf = new java.util.zip.ZipFile(zip);
        try {
            List<String> parts = new ArrayList<String>();
            for (Enumeration<? extends ZipEntry> en = zf.entries(); en.hasMoreElements(); ) {
                ZipEntry e = en.nextElement();
                if (e.isDirectory()) continue;
                parts.add(e.getName() + "|" + e.getSize() + "|" + e.getCrc());
            }
            Collections.sort(parts);
            long h = 1125899906842597L;                       // simple 64-bit string hash
            h = 31 * h + (tracker ? 1 : 0);
            for (String p : parts) for (int i = 0; i < p.length(); i++) h = 31 * h + p.charAt(i);
            h = 31 * h + parts.size();
            String hex = Long.toHexString(h);
            while (hex.length() < 16) hex = "0" + hex;
            return hex;
        } finally {
            zf.close();
        }
    }

    // ------------------------------------------------------------------ small io helpers

    static void deleteRecursive(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteRecursive(k);
        f.delete();
    }

    static String readString(File f) throws IOException {
        InputStream in = new FileInputStream(f);
        try {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] b = new byte[4096];
            int n;
            while ((n = in.read(b)) > 0) bo.write(b, 0, n);
            return new String(bo.toByteArray(), "UTF-8");
        } finally {
            in.close();
        }
    }

    static void writeString(File f, String s) throws IOException {
        OutputStream os = new FileOutputStream(f);
        try { os.write(s.getBytes("UTF-8")); } finally { os.close(); }
    }

    static void closeQuietly(Closeable c) {
        if (c != null) try { c.close(); } catch (IOException ignored) { }
    }
}
