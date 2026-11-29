package syxmp.client;

/**
 * The game language and enabled mods ("name@version", load order). Joining requires the same list as the
 * host: a mod changes game data and rules, so two PCs with different mods run different
 * simulations (a desync no check would explain). Empty when the game's paths are not set up
 * (headless tests): an empty list on either side is not compared.
 */
public final class MpMods {

    private MpMods() {
    }

    public static String list() {
        StringBuilder mods = new StringBuilder();
        try {
            for (init.paths.ModInfo m : init.paths.PATHS.currentMods()) {
                if (mods.length() > 0)
                    mods.append(", ");
                mods.append(m.name).append('@').append(m.version);
            }
        } catch (Throwable t) {
            return ""; // no game (headless tests): nothing to compare, and nothing else is read
        }
        // The game language too: several saved texts (tourist reviews, event messages) are
        // written in it, so different languages fail the state check and resync for nothing.
        String lang = "";
        try {
            lang = new launcher.LSettings().lang.get();
        } catch (Throwable t) {
            lang = "?";
        }
        return "language " + (lang.isEmpty() ? "default" : lang) + "; mods " + mods;
    }

    /** null when compatible, else a message naming the difference. */
    public static String mismatch(String host, String joiner) {
        if (host == null || joiner == null || host.isEmpty() || joiner.isEmpty() || host.equals(joiner))
            return null;
        return "different game setup: host has [" + host + "], you have [" + joiner + "]";
    }
}
