package io.github.karl3uwu.zombud.devtools;

import io.github.karl3uwu.zombud.api.Env;
import io.github.karl3uwu.zombud.Logger;
import io.github.karl3uwu.zombud.api.Patch;
import zombie.network.packets.INetworkPacket;

// doesn't work on _client_ without warmup
@Patch(className = "zombie.network.PacketsCache", methodName = "getPacket", warmUp = true)
public class Patch_PacketsCache {
    @Patch.OnExit
    public static void exit(@Patch.Return Object obj) {
        if (obj == null)
            return;
        if (!KRLPacketLog.isEnabled())
            return;

        String simpleName = obj.getClass().getSimpleName();
        if (!KRLPacketLog.shouldLog(simpleName))
            return;

        String prefix = "default: ";
        if (Env.isClient())
            prefix = "client: ";
        else if (Env.isServer())
            prefix = "server: ";

        INetworkPacket pkt = (INetworkPacket) obj;
        try {
            Logger.info(prefix + pkt.getDescription());
        } catch (Exception e) {
            Logger.info(prefix + simpleName + " - " + e.getMessage());
        }
    }
}
