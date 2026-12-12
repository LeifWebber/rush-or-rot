package dev.rushorrot.admin;

import dev.rushorrot.lobby.CampTool;
import dev.rushorrot.permission.RushOrRotPermissions;
import java.util.List;
import net.minecraft.world.item.Items;

/**
 * The camp's way into the operator panel: a bound command block in the hotbar of every operator who may run the match;
 * right-clicking it does what typing {@code /ror admin} does. In a round the command stays the way in.
 */
public final class AdminConsole {
    public static final CampTool CONSOLE = new CampTool("ror_admin_console", Items.COMMAND_BLOCK, "管理面板",
            List.of("右键打开管理面板：开局、暂停、调整与战绩", "只有管理员在营地时持有", "离开营地或进入挑战时自动收回"), 7,
            player -> RushOrRotPermissions.isRealOp(player, RushOrRotPermissions.OP_ADMIN),
            AdminPanel::openOrStatus);

    private AdminConsole() {}
}
