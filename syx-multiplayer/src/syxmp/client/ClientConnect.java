package syxmp.client;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;

import syxmp.client.state.ClientJoiningState;
import syxmp.net.ConnectionStateEnum;
import syxmp.net.TcpConnection;
import syxmp.util.MpLog;

/** Connects to a host and starts the join handshake. */
public final class ClientConnect {

    private ClientConnect() {
    }

    /**
     * Connect asynchronously. Current limitation: join from inside a running
     * game (any game) — packet handling is driven by the game's frame loop.
     */
    public static void connect(String address, int port, String username, String password) {
        if (Multiplayer.active()) {
            MpLog.err("already in a multiplayer session");
            return;
        }
        MultiplayerSession session = newSession(username);
        session.joinAddress = address;
        session.joinPort = port;
        session.joinPassword = password;
        syxmp.ui.MpStatus.set("connecting to " + address + ":" + port + "...");
        MpLog.info("connecting to " + address + ":" + port + " as " + username);

        Thread t = new Thread(() -> {
            try {
                Socket socket = new Socket();
                socket.connect(new InetSocketAddress(address, port), 10_000);
                MainThread.enqueue(() -> {
                    if (Multiplayer.session != session)
                        return; // cancelled meanwhile
                    try {
                        TcpConnection conn = new TcpConnection(socket, MainThread::enqueue);
                        conn.onClosed = (reason, info) -> onConnectionLost(conn, reason, info);
                        start(conn, session, password);
                        conn.startReading();
                    } catch (IOException e) {
                        MpLog.err("failed to set up connection", e);
                        Multiplayer.session = null;
                        syxmp.ui.MpStatus.fail("connection failed: " + e.getMessage());
                    }
                });
            } catch (IOException e) {
                MpLog.err("failed to connect to " + address + ":" + port, e);
                if (Multiplayer.session == session)
                    Multiplayer.session = null;
                syxmp.ui.MpStatus.fail("could not connect to " + address + ":" + port + ": " + e.getMessage());
            }
        }, "SyxMP-Connect");
        t.setDaemon(true);
        t.start();
    }

    /** Join through an already-open transport connection (Steam P2P). Game thread. */
    public static void attach(syxmp.net.ConnectionBase conn, String username, String password) {
        if (Multiplayer.active()) {
            MpLog.err("already in a multiplayer session");
            return;
        }
        start(conn, newSession(username), password);
    }

    private static MultiplayerSession newSession(String username) {
        MultiplayerSession session = new MultiplayerSession();
        session.username = username;
        session.isHost = false;
        Multiplayer.session = session;
        return session;
    }

    private static void start(syxmp.net.ConnectionBase conn, MultiplayerSession session, String password) {
        conn.username = session.username;
        session.connection = conn;
        conn.changeState(ConnectionStateEnum.CLIENT_JOINING,
                new ClientJoiningState(conn, session, password));
    }

    /** Transport callback: the connection died. */
    public static void onConnectionLost(syxmp.net.ConnectionBase conn, syxmp.common.MpDisconnectReason reason, String info) {
        MpLog.err("connection lost: " + reason + (info != null ? " (" + info + ")" : ""));
        MultiplayerSession session = Multiplayer.session;
        if (session != null && session.connection == conn) {
            Multiplayer.session = null;
            syxmp.ui.MpStatus.fail("disconnected: " + reason + (info != null ? " (" + info + ")" : ""));
            syxmp.steam.SteamMp.sessionEnded();
            if (rejoining) {
                if (rejoinAttempts >= MAX_REJOIN_ATTEMPTS)
                    rejoinFailed(reason + (info != null ? " " + info : ""));
                else
                    retryAtMs = System.currentTimeMillis() + 3000L * rejoinAttempts;
            }
        }
    }

    /**
     * Desync recovery (clients only): drop and rejoin the same host. The rejoin
     * creates a fresh join point, so everyone is back in lockstep from loaded
     * state within seconds — no manual action needed.
     */
    public static void resync(String why) {
        MultiplayerSession old = Multiplayer.session;
        if (old == null || old.isHost)
            return;
        rjUser = old.username;
        rjAddr = old.joinAddress;
        rjPort = old.joinPort;
        rjLobby = old.joinLobby;
        rjPw = old.joinPassword;
        rejoining = true;
        rejoinAttempts = 0;
        disconnect(why);
        MpLog.info("resync: rejoining after " + why);
        rejoinNow();
    }

    // ---- rejoin (resync) state ------------------------------------------------------------------
    // While rejoining, the old game must not run on: it is replaced by the host's world, and every
    // click in it went nowhere (see ClientCommands.sendPacket). The game is frozen until the world
    // arrives (TickController), and a failed attempt is retried (a Steam P2P connect can time out).

    /** A desync rejoin is in progress (the game is frozen until the host's world is loaded). */
    public static volatile boolean rejoining;
    private static int rejoinAttempts;
    private static long retryAtMs;
    private static String rjUser, rjAddr, rjPw;
    private static int rjPort;
    private static long rjLobby;
    private static final int MAX_REJOIN_ATTEMPTS = 5;

    private static void rejoinNow() {
        rejoinAttempts++;
        retryAtMs = 0;
        syxmp.ui.MpStatus.set("rejoining the host" + (rejoinAttempts > 1 ? " (attempt " + rejoinAttempts + ")" : "") + "...");
        if (rjLobby != 0)
            syxmp.steam.SteamMp.joinLobby(rjLobby, rjUser, rjPw);
        else if (rjAddr != null)
            connect(rjAddr, rjPort, rjUser, rjPw);
        else
            rejoinFailed("no host address");
    }

    /** The host's world is loaded: the rejoin is over. */
    public static void rejoinDone() {
        if (rejoining)
            MpLog.info("rejoin complete");
        rejoining = false;
        rejoinAttempts = 0;
        retryAtMs = 0;
    }

    private static void rejoinFailed(String why) {
        rejoining = false;
        MpLog.err("could not rejoin the host: " + why);
        syxmp.ui.MpStatus.fail("could not rejoin the host (" + why + "): join again from the multiplayer menu");
    }

    /** Every frame (TickController): retry a failed rejoin; keep the status visible. */
    public static void frame() {
        if (!rejoining)
            return;
        if (retryAtMs != 0 && System.currentTimeMillis() >= retryAtMs && Multiplayer.session == null)
            rejoinNow();
        else if (System.currentTimeMillis() - syxmp.ui.MpStatus.changedAt > 10000)
            syxmp.ui.MpStatus.set("rejoining the host...");
    }

    /** Leave the current session (client or host). Safe to call when not connected. */
    public static void disconnect(String why) {
        MultiplayerSession session = Multiplayer.session;
        if (session == null)
            return;
        MpLog.info("leaving session: " + why);
        Multiplayer.session = null;
        if (session.connection != null)
            session.connection.close(syxmp.common.MpDisconnectReason.GENERIC_KEYED, why);
        if (Multiplayer.localServer != null) {
            Multiplayer.localServer.stop(why);
            Multiplayer.localServer = null;
        }
        TickController.simulatingTarget = -1;
        TickController.onSimulatingDone = null;
        Multiplayer.reloading = false;
        syxmp.steam.SteamMp.sessionEnded();
    }
}
