package com.jewey.rosia.screen.button.mana_forge;

import com.jewey.rosia.common.blocks.entity.block_entity.ManaForgeBlockEntity;
import com.jewey.rosia.screen.ManaForgeScreen;
import com.mojang.blaze3d.systems.RenderSystem;
import net.dries007.tfc.client.RenderHelpers;
import net.dries007.tfc.network.PacketHandler;
import net.dries007.tfc.network.ScreenButtonPacket;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.network.chat.Component;
import net.minecraftforge.network.PacketDistributor;

public class ManaForgeDownButton extends Button
{
    private final ManaForgeBlockEntity forge;

    public ManaForgeDownButton(ManaForgeBlockEntity forge, int guiLeft, int guiTop)
    {
        super(guiLeft + 43, guiTop + 67, 18, 18, Component.nullToEmpty("Down"), button -> {
            PacketHandler.send(PacketDistributor.SERVER.noArg(), new ScreenButtonPacket(1, null));
        }, RenderHelpers.NARRATION);

        this.forge = forge;
    }

    @Override
    public void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick)
    {
        RenderSystem.setShader(GameRenderer::getPositionTexShader);
        RenderSystem.setShaderTexture(0, ManaForgeScreen.TEXTURE);
        RenderSystem.setShaderColor(1f, 1f, 1f, 1f);

        graphics.blit(ManaForgeScreen.TEXTURE, getX(), getY(), 176, 29, width, height, 256, 256);
    }
}
