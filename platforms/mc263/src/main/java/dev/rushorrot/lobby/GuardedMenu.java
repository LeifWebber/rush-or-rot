package dev.rushorrot.lobby;

import net.minecraft.server.level.ServerPlayer;

/**
 * A server-owned menu that validates every click itself and never lets a real item in or out. The network gates that hold
 * a sealed or frozen body's container packets let a guarded menu's packets through, so the menu works for anyone who
 * may open it. Implemented by {@link ButtonMenu}, the camp merchants' {@link CampTrades.Menu} and the
 * camp's {@link MonsterLocker.Menu}, which moves only projections.
 */
public interface GuardedMenu {
    static boolean isOpen(ServerPlayer player) { return player.containerMenu instanceof GuardedMenu; }
}
