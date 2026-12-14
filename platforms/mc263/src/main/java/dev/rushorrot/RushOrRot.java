package dev.rushorrot;

import dev.rushorrot.disguise.MonsterDisguise;
import dev.rushorrot.monster.MonsterRoles;
import dev.rushorrot.round.RoundRuntime;
import dev.rushorrot.lobby.LobbyRuntime;
import dev.rushorrot.locator.PlayerLocator;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;

/** Production bootstrap. MonsterDisguise is the live observer appearance service. */
public final class RushOrRot implements ModInitializer {
    private static boolean initialized;
    @Override public void onInitialize() { initialize(); }
    public static void initialize() {
        if(initialized)return;
        initialized=true;
        MonsterRoles.initialize();LobbyRuntime.initialize();RoundRuntime.initialize();dev.rushorrot.permission.DraftCommandScope.initialize();
        dev.rushorrot.world.CampSleep.initialize();
        ServerTickEvents.END_SERVER_TICK.register(server->{MonsterRoles.tick(server);dev.rushorrot.monster.MonsterWorthRewards.tick(server);MonsterDisguise.tick(server);PlayerLocator.tick(server);dev.rushorrot.hunt.HuntTrails.tick(server);});
        net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents.AFTER.register((level,player,pos,state,blockEntity)->{
            if(player instanceof net.minecraft.server.level.ServerPlayer miner){dev.rushorrot.hunt.HuntTrails.mined(miner,pos);dev.rushorrot.revival.DeedTracking.mined(miner,state);}});
        // 要塞指针: a holder's compasses follow it into each level's own target.
        net.fabricmc.fabric.api.entity.event.v1.ServerEntityLevelChangeEvents.AFTER_PLAYER_CHANGE_LEVEL.register((player,origin,destination)->dev.rushorrot.revival.WaypointCompass.retarget(player));
        dev.rushorrot.player.PlayerDisconnects.register((player,server,cause)->{MonsterRoles.onDisconnect(player);MonsterDisguise.onDisconnect(player);});
        ServerPlayConnectionEvents.JOIN.register((handler,sender,server)->{MonsterRoles.onJoin(handler.player);MonsterDisguise.onJoin(handler.player);});
        ServerLifecycleEvents.SERVER_STOPPING.register(server->{MonsterRoles.stop(server);dev.rushorrot.monster.MonsterWorthRewards.stop(server);MonsterDisguise.stop(server);PlayerLocator.stop(server);dev.rushorrot.hunt.HuntTrails.clear(server);dev.rushorrot.hunt.HuntRetracks.stop(server);dev.rushorrot.hunt.HuntBurrows.stop(server);});
        // ServerReplay compatibility (issues #153, #154): never loaded, nor any Arcade class, without a verified ServerReplay.
        if(dev.rushorrot.replay.ReplayMixinPlugin.active())dev.rushorrot.replay.ReplayCompat.install();
        org.slf4j.LoggerFactory.getLogger("rush_or_rot").info("Rush or Rot production runtime; competition enabled={}",RushOrRotProperties.competitionEnabled());
    }
}
