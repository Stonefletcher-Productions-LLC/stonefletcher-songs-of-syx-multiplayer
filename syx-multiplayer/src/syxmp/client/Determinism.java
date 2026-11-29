package syxmp.client;

import game.GAME;
import snake2d.util.map.MAP_BOOLEAN;
import settlement.main.SETT;

/**
 * Targets of the agent's determinism patches (the "Determinism catalogue"):
 * places where vanilla simulation depends on frame rate, wall-clock threads
 * or local UI state. Each is a no-op outside multiplayer.
 */
public final class Determinism {

    private Determinism() {
    }

    /**
     * Replaces the per-frame {@code game.afterTick()} call in VIEW.update
     * (VIEW.java:193). Vanilla runs it once per rendered frame, and it does
     * real simulation work (maintenance consumption grid, world battle
     * polling) — frame-rate dependent. In multiplayer it runs once per Timer
     * unit from TickController instead.
     */
    private static int uncached;

    /**
     * Replaces GAME.updateI() inside the lazily refreshed class-level boosters (RoomUpgrades,
     * RoomIrrigated, ROOM_WATER: "if (|updateI - ci| >= 120) recompute", ROOM_POLICE per tick,
     * StatsMultipliers.maxAmount). They refresh on whichever access comes first, a UI panel or the
     * simulation, so each client's cached value had a different age and industry job times
     * (IndustryUtil.calcProductionRate: bonus.get(HCLASS_RACE.clP())) differed for up to 120 ticks
     * after any staffing change — the two-PC desync after building a room. In MP the counter
     * returned here moves by 256 on every call, so the staleness test is always true and the value
     * is a pure function of the shared state (the loops are over one blueprint's rooms).
     */
    public static int uncachedUpdateI() {
        if (!Multiplayer.active())
            return GAME.updateI();
        uncached = (uncached + 256) & 0x3FFFFFFF;
        return uncached;
    }

    // --- tick-keyed lazy caches (agent/TickGuardVisitor) ---------------------------------------

    private static final int FAR = 0x20000000;

    /**
     * Stands in for GAME.updateI() where the game compares it with a cache key
     * ({@code key == updateI}, {@code key != updateI}, {@code abs(key - updateI) > N}).
     *
     * - Simulation context (sub-step, command, afterTick): vanilla, except the FIRST read of a cache
     *   since the last load, which is forced to refresh (the value returned is far from the key).
     *   That depends only on the simulation, so it happens at the same moment on every client.
     * - UI context: a simulation-owned cache is always "fresh" for the UI (the key itself is
     *   returned), so a panel never refreshes it and shows the simulation's last value. Everything
     *   in the simulation packages is simulation-owned except a short list of display-only caches
     *   (TickGuards.displayOnly), which stay vanilla until the simulation is seen reading them.
     *
     * Many of these caches are incremental (they advance a scan or an index per refresh), which is
     * why the UI must not be allowed even one refresh of a cache the simulation uses.
     */
    public static int tickGuard(int key, int site) {
        if (!Multiplayer.active() || Multiplayer.reloading || !TickController.inLockstep())
            return GAME.updateI();
        if (Multiplayer.gameThread != null && Thread.currentThread() != Multiplayer.gameThread)
            return GAME.updateI();
        boolean[] read = syxmp.agent.TickGuards.simRead;
        if (Multiplayer.ticking || Multiplayer.executingCmds) {
            if (GUARD_LOG && site < syxmp.agent.TickGuards.simReads.length)
                syxmp.agent.TickGuards.simReads[site]++;
            if (!read[site]) {
                read[site] = true;
                syxmp.agent.TickGuards.simOwned[site] = true;
                return key + FAR;
            }
            return GAME.updateI();
        }
        if (syxmp.agent.TickGuards.simOwned[site]) {
            if (GUARD_LOG && key != GAME.updateI() && site < syxmp.agent.TickGuards.uiRefused.length)
                syxmp.agent.TickGuards.uiRefused[site]++;
            return key;
        }
        return GAME.updateI();
    }

    /**
     * The calendar-keyed variant ({@code if (day != TIME.days().bitsSinceStart()) roll over}): the
     * roll-over is a mutation (history shifts, daily resets), so there is no forced first refresh;
     * the UI simply never triggers it for a simulation-owned object and sees the last rolled state.
     */
    public static int timeGuard(int key, int now, int site) {
        if (!Multiplayer.active() || Multiplayer.reloading || !TickController.inLockstep())
            return now;
        if (Multiplayer.gameThread != null && Thread.currentThread() != Multiplayer.gameThread)
            return now;
        if (Multiplayer.ticking || Multiplayer.executingCmds) {
            syxmp.agent.TickGuards.simOwned[site] = true;
            if (GUARD_LOG && site < syxmp.agent.TickGuards.simReads.length)
                syxmp.agent.TickGuards.simReads[site]++;
            return now;
        }
        if (syxmp.agent.TickGuards.simOwned[site]) {
            if (GUARD_LOG && key != now && site < syxmp.agent.TickGuards.uiRefused.length)
                syxmp.agent.TickGuards.uiRefused[site]++;
            return key;
        }
        return now;
    }

    /** Replaces RDLevelsTmp.level(building, region): the simulation never sees a UI preview. */
    public static int previewLevel(world.region.building.RDLevelsTmp tmp, world.region.building.RDBuilding bu,
            world.map.regions.Region reg) {
        if (Multiplayer.active() && (Multiplayer.ticking || Multiplayer.executingCmds))
            return bu.level.get(reg);
        return tmp.level(bu, reg);
    }

    /** Replaces VIEW.s().isActive() where the simulation asked it: which view a player has open is not game state. */
    public static boolean settViewActive(view.sett.SettView v) {
        if (Multiplayer.active() && (Multiplayer.ticking || Multiplayer.executingCmds))
            return true;
        return v.isActive();
    }

    /** Replaces GameWindow.zoomout() where the simulation asked it: the camera is not game state (fully zoomed out). */
    public static int simZoomout(view.subview.GameWindow w) {
        if (Multiplayer.active() && (Multiplayer.ticking || Multiplayer.executingCmds))
            return 100;
        return w.zoomout();
    }

    /** Replaces a local graphics setting's get() where the simulation multiplies it into game state: always on in MP. */
    public static int simSettingOn(init.settings.S.Setting setting) {
        if (Multiplayer.active())
            return 1;
        return setting.get();
    }

    private static boolean devForcedLogged, devForceBroken;

    /**
     * Once per frame in a session: the launcher's developer / debug options change game logic
     * (AIManager.java:423 evaluates plan.shouldContinue only in developer mode; GAME.Notify pauses
     * the vanilla speed in developer+debug), so one player with them on runs a different
     * simulation. They are switched off for the session (the S fields are final instance fields,
     * settable by reflection).
     */
    public static void enforceSessionSettings() {
        if (devForceBroken || !Multiplayer.active())
            return;
        init.settings.S st = init.settings.S.get();
        if (st == null || !st.developer && !st.debug)
            return;
        try {
            for (String f : new String[] {"developer", "debug"}) {
                java.lang.reflect.Field fl = init.settings.S.class.getDeclaredField(f);
                fl.setAccessible(true);
                fl.setBoolean(st, false);
            }
            if (!devForcedLogged) {
                devForcedLogged = true;
                syxmp.util.MpLog.info("developer/debug mode switched off for the multiplayer session (they change game logic)");
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            devForceBroken = true;
            syxmp.util.MpLog.err("could not switch off developer/debug mode; every player must turn it off in the launcher", e);
        }
    }

    private static java.lang.reflect.Method mDeliverable, mDeliverableSecret;
    private static java.lang.reflect.Field fLockedUntil;

    /**
     * Replaces settlement.room.military.supply.Cache.deliverable(res) in the depot's GUI: outside
     * the simulation the same number, without the side effect (the quarter-day delivery lock).
     */
    public static int supplyDeliverableView(Object cache, init.resources.RESOURCE res) {
        try {
            if (mDeliverable == null) {
                Class<?> c = cache.getClass();
                mDeliverable = c.getDeclaredMethod("deliverable", init.resources.RESOURCE.class);
                mDeliverableSecret = c.getDeclaredMethod("deliverableSecret", init.resources.RESOURCE.class);
                fLockedUntil = c.getDeclaredField("lockedUntil");
                mDeliverable.setAccessible(true);
                mDeliverableSecret.setAccessible(true);
                fLockedUntil.setAccessible(true);
            }
            if (!Multiplayer.active() || Multiplayer.ticking || Multiplayer.executingCmds)
                return (Integer) mDeliverable.invoke(cache, res);
            if (((double[]) fLockedUntil.get(cache))[res.index()] > game.time.TIME.currentSecond())
                return 0;
            return Math.max(0, (Integer) mDeliverableSecret.invoke(cache, res));
        } catch (ReflectiveOperationException | RuntimeException e) {
            return 0; // a tooltip value: never let it throw into the GUI
        }
    }

    /** ThingsGore.bleed from drawing a spiked head: only the simulation may create gore in multiplayer. */
    public static void goreBleedView(settlement.thing.ThingsGore g, int x, int y, double dx, double dy,
            snake2d.util.color.COLOR c) {
        if (Multiplayer.active() && !Multiplayer.ticking && !Multiplayer.executingCmds)
            return;
        g.bleed(x, y, dx, dy, c);
    }

    private static final java.util.WeakHashMap<Object, Float> visualFloats = new java.util.WeakHashMap<>();
    private static final java.util.Map<String, java.lang.reflect.Field> visualFields = new java.util.HashMap<>();

    /** A read of a visual float field while drawing (PatchTable.VISUAL_FLOATS): this PC's own value in multiplayer. */
    public static float visualFloatGet(Object o, float real) {
        if (!drawingOutsideSim())
            return real;
        Float v = visualFloats.get(o);
        return v == null ? real : v;
    }

    /** A write of a visual float field while drawing: kept per PC; returns what the saved field keeps. */
    public static float visualFloatPut(Object o, float v, String field) {
        if (!drawingOutsideSim())
            return v;
        visualFloats.put(o, v);
        try {
            String key = o.getClass().getName() + "." + field;
            java.lang.reflect.Field f = visualFields.get(key);
            if (f == null) {
                f = o.getClass().getDeclaredField(field);
                f.setAccessible(true);
                visualFields.put(key, f);
            }
            return f.getFloat(o);
        } catch (ReflectiveOperationException e) {
            return v;
        }
    }

    private static boolean drawingOutsideSim() {
        return Multiplayer.active() && !Multiplayer.ticking && !Multiplayer.executingCmds;
    }

    /** HSprite.renderSimple from Humanoid.renderSimple: the saved animation timer is the simulation's, drawing leaves it. */
    public static void hspriteRenderSimple(settlement.entity.humanoid.spirte.HSprite sp, settlement.entity.humanoid.Humanoid a,
            settlement.entity.humanoid.ai.main.AIManager d, snake2d.Renderer r, util.rendering.ShadowBatch s, float ds, int x, int y) {
        if (!drawingOutsideSim()) {
            sp.renderSimple(a, d, r, s, ds, x, y);
            return;
        }
        float t = a.spriteTimer;
        try {
            sp.renderSimple(a, d, r, s, ds, x, y);
        } finally {
            a.spriteTimer = t;
        }
    }

    /** HSprite.render from Humanoid.render: the same guard for the detailed renderer. */
    public static void hspriteRender(settlement.entity.humanoid.spirte.HSprite sp, settlement.entity.humanoid.Humanoid a,
            settlement.entity.humanoid.ai.main.AIManager d, snake2d.Renderer r, util.rendering.ShadowBatch s, float ds, int x, int y) {
        if (!drawingOutsideSim()) {
            sp.render(a, d, r, s, ds, x, y);
            return;
        }
        float t = a.spriteTimer;
        try {
            sp.render(a, d, r, s, ds, x, y);
        } finally {
            a.spriteTimer = t;
        }
    }

    private static java.lang.reflect.Field fAnimalTimer;
    private static java.lang.reflect.Method mAnimalSpriteRender;
    /** Each animal's animation timer as THIS PC draws it (animals animate only while drawn). */
    private static final java.util.WeakHashMap<Object, Float> animalVisualTimer = new java.util.WeakHashMap<>();

    /**
     * Sprite.render from Animal.render. Vanilla advances the animal's SAVED spriteTimer while drawing; in
     * multiplayer the drawing uses a per-PC timer and the saved one is put back.
     */
    public static void animalSpriteRender(Object sprite, settlement.entity.animal.Animal a, boolean b, snake2d.Renderer r,
            util.rendering.ShadowBatch s, float ds, int x, int y) {
        try {
            if (mAnimalSpriteRender == null) {
                mAnimalSpriteRender = Class.forName("settlement.entity.animal.Sprite").getDeclaredMethod("render",
                        settlement.entity.animal.Animal.class, boolean.class, snake2d.Renderer.class,
                        util.rendering.ShadowBatch.class, float.class, int.class, int.class);
                mAnimalSpriteRender.setAccessible(true);
                fAnimalTimer = settlement.entity.animal.Animal.class.getDeclaredField("spriteTimer");
                fAnimalTimer.setAccessible(true);
            }
            if (!drawingOutsideSim()) {
                mAnimalSpriteRender.invoke(sprite, a, b, r, s, ds, x, y);
                return;
            }
            float saved = fAnimalTimer.getFloat(a);
            Float visual = animalVisualTimer.get(a);
            fAnimalTimer.setFloat(a, visual == null ? saved : visual);
            try {
                mAnimalSpriteRender.invoke(sprite, a, b, r, s, ds, x, y);
            } finally {
                animalVisualTimer.put(a, fAnimalTimer.getFloat(a));
                fAnimalTimer.setFloat(a, saved);
            }
        } catch (java.lang.reflect.InvocationTargetException e) {
            if (e.getCause() instanceof RuntimeException re)
                throw re;
            throw new IllegalStateException(e.getCause());
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("animal sprite render", e);
        }
    }

    private static java.lang.reflect.Field fDestX, fDestY;

    /** WPath.moving(e) for drawing and panels: the same answer, without zeroing the movement remainder. */
    public static boolean wpathMovingView(world.map.pathing.WPath p, snake2d.util.datatypes.RECTANGLEE e) {
        if (Multiplayer.active() && !Multiplayer.ticking && !Multiplayer.executingCmds) {
            try {
                if (fDestX == null) {
                    fDestX = world.map.pathing.WPath.class.getDeclaredField("destX");
                    fDestY = world.map.pathing.WPath.class.getDeclaredField("destY");
                    fDestX.setAccessible(true);
                    fDestY.setAccessible(true);
                }
                if (fDestX.getShort(p) == -1 || fDestY.getShort(p) == -1)
                    return false; // (vanilla would also write movement = 0 here)
            } catch (ReflectiveOperationException | RuntimeException ex) {
                return false;
            }
        }
        return p.moving(e);
    }

    /** Stands in for VIEW.RI() inside the simulation packages (see TickGuardVisitor). */
    public static int renderI() {
        if (Multiplayer.active() && !Multiplayer.reloading && TickController.inLockstep()
                && (Multiplayer.ticking || Multiplayer.executingCmds)
                && (Multiplayer.gameThread == null || Thread.currentThread() == Multiplayer.gameThread))
            return ++syxmp.agent.TickGuards.simRenderI & 0xBFFFFFFF | 0x80000000;
        return view.main.VIEW.RI();
    }

    private static final boolean GUARD_LOG = "1".equals(System.getProperty("syxmp.guardlog"));
    private static long guardLogAt;

    /** -Dsyxmp.guardlog=1: every minute, which caches the simulation read and which UI refreshes were refused. */
    public static void guardLogFrame() {
        if (!GUARD_LOG || System.currentTimeMillis() < guardLogAt)
            return;
        guardLogAt = System.currentTimeMillis() + 60_000;
        syxmp.util.MpLog.info("[guard] tick caches:" + syxmp.agent.TickGuards.report());
    }

    public static void afterTick(GAME game) {
        if (Multiplayer.active() && (Multiplayer.reloading || TickController.inLockstep()))
            return;
        syxmp.dev.VerbTrace.uiContext = false;
        Multiplayer.ticking = true;
        try {
            game.afterTick();
        } finally {
            Multiplayer.ticking = false;
            syxmp.dev.VerbTrace.uiContext = true;
        }
    }

    /**
     * Replaces {@code MAP_BOOLEAN.is(tile)} calls inside sim classes that
     * consult the room-placement staging layer (PLACEMENT.embryo). Staging
     * is local UI state in multiplayer, so the shared simulation must not see
     * it (woodcutter/farm/pasture/fish constructors, snow, overlays).
     */
    public static boolean embryoIs(MAP_BOOLEAN map, int tile) {
        if (Multiplayer.active() && map == SETT.ROOMS().placement.embryo)
            return false;
        return map.is(tile);
    }

    /**
     * Replaces {@code VIEW.b().isActive()} inside simulation classes (see
     * PatchTable). The battle view is local UI; in multiplayer the shared
     * simulation always behaves as if it were closed, so a player opening it
     * does not pause the settlement resources on their machine only.
     */
    public static boolean battleViewActive(view.battle.BattleView b) {
        // In MP the local view state must not reach the sim; a GENERATED
        // battle (BattleState set by the synced engage on every client) is
        // the deterministic equivalent of "the battle view is open".
        if (Multiplayer.active())
            return syxmp.sync.GenBattleSync.inGeneratedBattle();
        return b.isActive();
    }

    /** Replaces {@code VIEW.world().UI.battle.isBusty()} in WBattles.canPoll. */
    public static boolean worldBattlePromptBusy(view.world.ui.battle.UIWBattlePrompt p) {
        // In MP the prompt opens and closes by synced commands (WorldBattleSync),
        // so the local flag is deterministic; the issuer, whose decision is in
        // flight, must not poll the next battle before everyone else does.
        if (Multiplayer.active())
            return p.isBusty() || syxmp.sync.WorldBattleSync.decisionPending();
        return p.isBusty();
    }

    /**
     * Replaces {@code RD.BUILDINGS().tmp().level(bu, reg)} inside RDBuilding
     * (the sim's boost/lock code, RDBuilding.java:328-523). The preview
     * buffer is the local building popup's draft; in MP the sim only ever
     * sees the real level (RDLevelsTmp.java:31 returns the draft while the
     * popup is open on this client).
     */
    public static int rdLevel(world.region.building.RDLevelsTmp tmp, world.region.building.RDBuilding bu,
            world.map.regions.Region reg) {
        if (Multiplayer.active())
            return bu.level.get(reg);
        return tmp.level(bu, reg);
    }

    public static boolean embryoIs(MAP_BOOLEAN map, int tx, int ty) {
        if (Multiplayer.active() && map == SETT.ROOMS().placement.embryo)
            return false;
        return map.is(tx, ty);
    }
}
