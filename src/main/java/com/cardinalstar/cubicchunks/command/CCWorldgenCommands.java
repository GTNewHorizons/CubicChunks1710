package com.cardinalstar.cubicchunks.command;

import net.minecraft.command.CommandBase;
import net.minecraft.command.ICommandSender;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.util.ChatComponentText;
import net.minecraft.util.MathHelper;

import com.cardinalstar.cubicchunks.lighting.LightingManager;
import com.cardinalstar.cubicchunks.mixin.api.ICubicWorldInternal;

public class CCWorldgenCommands extends CommandBase {

    @Override
    public String getCommandName() {
        return "cc-worldgen";
    }

    @Override
    public String getCommandUsage(ICommandSender sender) {
        return "/cc-worldgen [subcommand: relight-sky|relight-block] <cube radius>";
    }

    @Override
    public void processCommand(ICommandSender sender, String[] args) {
        if (args.length == 0) {
            sender.addChatMessage(new ChatComponentText(getCommandUsage(sender)));
            return;
        }

        switch (args[0]) {
            case "relight-sky" -> {
                int radius = args.length >= 2 ? parseIntWithMin(sender, args[1], 1) : 3;

                EntityPlayerMP player = getCommandSenderAsPlayer(sender);

                if (!(((ICubicWorldInternal) player.worldObj).getLightingManager() instanceof LightingManager lightingManager)) {
                    sender.addChatMessage(new ChatComponentText("This world does not support relighting"));
                    return;
                }

                int cX = MathHelper.floor_double(player.posX) >> 4;
                int cY = MathHelper.floor_double(player.posY) >> 4;
                int cZ = MathHelper.floor_double(player.posZ) >> 4;

                sender.addChatMessage(new ChatComponentText("Redoing skylight within " + radius + " cubes"));

                lightingManager.relightSky(cX, cY, cZ, radius);
            }
            default -> {
                sender.addChatMessage(new ChatComponentText(getCommandUsage(sender)));
            }
        }
    }
}
