package com.bl4de4x.recorder;

import com.mojang.blaze3d.platform.NativeImage;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.network.chat.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public class CaptureTest implements ClientModInitializer {
    private int ticksLeft = 0;

    @Override
    public void onInitializeClient() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, access) ->
            dispatcher.register(ClientCommandManager.literal("blcapture").executes(context -> {
                ticksLeft = 60;
                context.getSource().sendFeedback(Component.literal("Capturing 3 images..."));
                return 1;
            })));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (ticksLeft <= 0) return;
            ticksLeft--;
            // One image per second, after the chat screen has closed
            if (ticksLeft % 20 == 0) capture(client, 3 - ticksLeft / 20);
        });
    }

    private void capture(Minecraft client, int number) {
        Screenshot.takeScreenshot(client.getMainRenderTarget(), image -> save(client, image, number));
    }

    private void save(Minecraft client, NativeImage image, int number) {
        try (image) {
            Path folder = client.gameDirectory.toPath().resolve("bl4de4x_test");
            Files.createDirectories(folder);
            image.writeToFile(folder.resolve("frame" + number + ".png"));
            tell(client, "Saved frame" + number + ".png");
        } catch (IOException e) {
            tell(client, "Capture failed: " + e.getMessage());
        }
    }

    private void tell(Minecraft client, String message) {
        if (client.player != null) {
            client.player.displayClientMessage(Component.literal(message), false);
        }
    }
}
