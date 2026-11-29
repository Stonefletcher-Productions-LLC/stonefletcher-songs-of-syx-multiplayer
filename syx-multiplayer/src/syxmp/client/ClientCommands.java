package syxmp.client;

import syxmp.common.CommandType;
import syxmp.common.Packets;
import syxmp.net.ByteWriter;

/** Client-side helpers for sending non-SYNC commands to the server. */
public final class ClientCommands {

    private ClientCommands() {
    }

    public static void send(CommandType type, ByteWriter payload) {
        ByteWriter packet = new ByteWriter(payload.size() + 8);
        packet.writeByte(type.ordinal());
        packet.writeBytes(payload.toArray());
        sendPacket(packet);
    }

    private static long lastDroppedLog;

    /**
     * Every CLIENT_COMMAND goes through here. Only a connection that has finished joining may carry
     * one: during a rejoin (desync resync, reconnect) the player kept clicking, those commands went
     * out on the new connection before its handshake, and the host closes a handshaking connection
     * on any in-game packet - so the rejoin failed again and again while the player's actions went
     * nowhere (live session: "cannot expand the farm, cannot delete the planned room").
     * @return whether it was sent (callers still treat the action as handled: it must not run locally).
     */
    public static boolean sendPacket(ByteWriter packet) {
        MultiplayerSession s = Multiplayer.session;
        if (s == null || s.connection == null
                || s.connection.stateEnum() != syxmp.net.ConnectionStateEnum.CLIENT_PLAYING) {
            long now = System.currentTimeMillis();
            if (now - lastDroppedLog > 5000) {
                lastDroppedLog = now;
                syxmp.util.MpLog.info("not in the session yet: player action dropped");
                syxmp.ui.MpStatus.set("rejoining the host: action not sent");
            }
            return false;
        }
        s.connection.send(Packets.CLIENT_COMMAND, packet);
        return true;
    }

    public static void requestSpeed(double speed) {
        ByteWriter w = new ByteWriter(8);
        w.writeDouble(speed);
        send(CommandType.GLOBAL_TIME_SPEED, w);
    }

    public static void requestPauseToggle() {
        requestSpeed(TickController.speed == 0 ? TickController.prevNonZeroSpeed : 0);
    }
}
