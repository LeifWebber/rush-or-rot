package dev.rushorrot.lobby.workshop;

import dev.rushorrot.lobby.CampTool;
import dev.rushorrot.permission.RushOrRotPermissions;
import java.util.List;
import net.minecraft.world.item.Items;

/**
 * The camp's way into the workshop for builders: a bound cartography table in the last hotbar slot; right-clicking it
 * opens the workshop chest instead of typing {@code /ror lobby}.
 */
public final class WorkshopTable {
    public static final CampTool TABLE = new CampTool("ror_workshop_table", Items.CARTOGRAPHY_TABLE, "大厅工坊",
            List.of("右键打开大厅工坊：草稿、建造与发布", "只有建设者在营地时持有", "离开营地或进入挑战时自动收回"), 8,
            player -> RushOrRotPermissions.isWorkshopBuilder(player) && Workshop.get(player.level().getServer()).isPresent(),
            player -> Workshop.get(player.level().getServer()).ifPresent(workshop -> workshop.openMenu(player)));

    private WorkshopTable() {}
}
