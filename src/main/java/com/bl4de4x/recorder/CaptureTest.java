package com.bl4de4x.recorder;

import com.mojang.blaze3d.platform.NativeImage;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.network.chat.Component;

import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

public class CaptureTest implements ClientModInitializer {
    private static final int TOTAL = 100; // 5 seconds at 20 FPS

    private record Frame(int width, int height, int[] pixels) {}

    // Small queue so a slow encoder cannot fill the game's memory
    private final BlockingQueue<Frame> queue = new ArrayBlockingQueue<>(8);
    private volatile boolean captureDone;
    private volatile boolean busy;
    private int delay;
    private int requested;
    private int received;
    private int dropped;

    @Override
    public void onInitializeClient() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, access) ->
            dispatcher.register(ClientCommandManager.literal("blrecord").executes(context -> {
                if (busy) {
                    context.getSource().sendFeedback(Component.literal("Still working, please wait."));
                    return 0;
                }
                start(context.getSource().getClient());
                return 1;
            })));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (!busy || requested >= TOTAL) return;
            if (delay > 0) { // wait for the chat screen to close
                delay--;
                return;
            }
            requested++;
            Screenshot.takeScreenshot(client.getMainRenderTarget(), this::accept);
        });
    }

    private void start(Minecraft client) {
        String ffmpeg = System.getenv("POJAV_FFMPEG_PATH");
        if (ffmpeg == null) {
            tell(client, "FFmpeg plugin not found.");
            return;
        }
        queue.clear();
        captureDone = false;
        requested = 0;
        received = 0;
        dropped = 0;
        delay = 20;
        busy = true;
        Path folder = client.gameDirectory.toPath().resolve("bl4de4x_videos");
        Thread writer = new Thread(() -> encode(client, ffmpeg, folder), "bl4de4x-encoder");
        writer.setDaemon(true);
        writer.start();
        tell(client, "Recording 5 seconds...");
    }

    private void accept(NativeImage image) {
        try (image) {
            if (!queue.offer(new Frame(image.getWidth(), image.getHeight(), image.getPixelsABGR()))) {
                dropped++;
            }
        }
        if (++received >= TOTAL) captureDone = true;
    }

    private void encode(Minecraft client, String ffmpeg, Path folder) {
        Process process = null;
        try {
            Files.createDirectories(folder);
            Path video = folder.resolve("test_" + System.currentTimeMillis() + ".mp4");
            Path log = folder.resolve("ffmpeg.log");
            OutputStream input = null;
            ByteBuffer buffer = null;
            int width = 0;
            int height = 0;
            long lastFrame = System.currentTimeMillis();

            while (!captureDone || !queue.isEmpty()) {
                Frame frame = queue.poll(100, TimeUnit.MILLISECONDS);
                if (frame == null) {
                    if (System.currentTimeMillis() - lastFrame > 15000) {
                        throw new IllegalStateException("no frames for 15 seconds");
                    }
                    continue;
                }
                lastFrame = System.currentTimeMillis();
                if (process == null) {
                    width = frame.width();
                    height = frame.height();
                    process = new ProcessBuilder(ffmpeg, "-y",
                            "-f", "rawvideo", "-pix_fmt", "rgba",
                            "-s", width + "x" + height, "-r", "20", "-i", "-",
                            "-an", "-vf", "scale=trunc(iw/2)*2:trunc(ih/2)*2",
                            "-c:v", "libx264", "-preset", "ultrafast",
                            "-pix_fmt", "yuv420p", video.toAbsolutePath().toString())
                            .redirectErrorStream(true)
                            .redirectOutput(log.toFile())
                            .start();
                    input = process.getOutputStream();
                    buffer = ByteBuffer.allocate(width * height * 4).order(ByteOrder.LITTLE_ENDIAN);
                }
                if (frame.width() != width || frame.height() != height) continue;
                buffer.asIntBuffer().put(frame.pixels());
                input.write(buffer.array());
            }

            if (process == null) throw new IllegalStateException("no frames captured");
            input.close();
            if (!process.waitFor(60, TimeUnit.SECONDS)) {
                throw new IllegalStateException("FFmpeg timed out");
            }
            if (process.exitValue() != 0) {
                throw new IllegalStateException("FFmpeg error, see ffmpeg.log");
            }
            tell(client, "Saved " + video.getFileName() + " (dropped frames: " + dropped + ")");
        } catch (Exception e) {
            tell(client, "Recording failed: " + e.getMessage());
        } finally {
            if (process != null && process.isAlive()) process.destroyForcibly();
            requested = TOTAL;
            queue.clear();
            busy = false;
        }
    }

    private void tell(Minecraft client, String message) {
        client.execute(() -> {
            if (client.player != null) {
                client.player.displayClientMessage(Component.literal(message), false);
            }
        });
    }
}
