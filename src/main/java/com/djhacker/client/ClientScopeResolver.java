package com.djhacker.client;

import com.djhacker.core.ScopeKey;
import java.util.Optional;

/** C adapter: client-visible ServerData address or real integrated-server ROOT path only. */
public interface ClientScopeResolver {
    Optional<ScopeKey> currentScope();
    static ClientScopeResolver live() {
        return () -> {
            var mc = net.minecraft.client.Minecraft.getInstance();
            if (mc.getConnection() == null || mc.level == null) return Optional.empty();
            var integrated = mc.getSingleplayerServer();
            if (integrated != null) return ScopeKey.standardFactory().singleplayer(
                    integrated.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT));
            var server = mc.getCurrentServer();
            return server == null ? Optional.empty() : ScopeKey.standardFactory().server(server.ip);
        };
    }
}
