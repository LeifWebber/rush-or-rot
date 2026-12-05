package dev.hardrush;

import dev.hardrush.disguise.MonsterDisguise;
import dev.hardrush.monster.MonsterRoles;
import dev.hardrush.round.RoundRuntime;
import dev.hardrush.lobby.LobbyRuntime;
import dev.hardrush.locator.PlayerLocator;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;

/** Production bootstrap. MonsterDisguise is the live observer appearance service. */
public final class HardRush implements ModInitializer {
    private static boolean initialized;
    @Override public void onInitialize() { initialize(); }
    public static void initialize() {
        if(initialized)return;
        initialized=true;
        MonsterRoles.initialize();LobbyRuntime.initialize();RoundRuntime.initialize();dev.hardrush.permission.DraftCommandScope.initialize();
        dev.hardrush.world.CampSleep.initialize();
        ServerTickEvents.END_SERVER_TICK.register(server->{MonsterRoles.tick(server);dev.hardrush.monster.MonsterWorthRewards.tick(server);MonsterDisguise.tick(server);PlayerLocator.tick(server);dev.hardrush.hunt.HuntTrails.tick(server);});
        net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents.AFTER.register((level,player,pos,state,blockEntity)->{
            if(player instanceof net.minecraft.server.level.ServerPlayer miner)dev.hardrush.hunt.HuntTrails.mined(miner,pos);});
        dev.hardrush.player.PlayerDisconnects.register((player,server,cause)->{MonsterRoles.onDisconnect(player);MonsterDisguise.onDisconnect(player);});
        ServerPlayConnectionEvents.JOIN.register((handler,sender,server)->{MonsterRoles.onJoin(handler.player);MonsterDisguise.onJoin(handler.player);});
        ServerLifecycleEvents.SERVER_STOPPING.register(server->{MonsterRoles.stop(server);dev.hardrush.monster.MonsterWorthRewards.stop(server);MonsterDisguise.stop(server);PlayerLocator.stop(server);dev.hardrush.hunt.HuntTrails.clear(server);dev.hardrush.hunt.HuntRetracks.stop(server);dev.hardrush.hunt.HuntBurrows.stop(server);});
        // ServerReplay compatibility (issues #153, #154): never loaded, nor any Arcade class, without a verified ServerReplay.
        if(dev.hardrush.replay.ReplayMixinPlugin.active())dev.hardrush.replay.ReplayCompat.install();
        org.slf4j.LoggerFactory.getLogger("hardrush").info("HardRush production runtime; competition enabled={}",HardRushProperties.competitionEnabled());
    }
}
