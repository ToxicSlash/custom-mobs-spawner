package ci.cmobs;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.minecraft.util.Identifier;
import net.minecraft.util.Hand;
import net.minecraft.item.Items;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.Perspective;
import net.minecraft.client.gui.screen.ingame.InventoryScreen;
import net.minecraft.client.gui.screen.TitleScreen;
import net.minecraft.client.gui.screen.ConnectScreen;
import net.minecraft.client.gui.screen.DisconnectedScreen;
import net.minecraft.client.network.ServerAddress;
import net.minecraft.client.network.ServerInfo;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.util.ScreenshotRecorder;
import net.minecraft.entity.player.PlayerEntity;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

public final class PostureClientProbe {
    private static final String PREFIX = "com.ashtonthedev.custommobsspawner.client.";
    private static final Path COORD = Path.of(System.getProperty("cmobs.ci.posture"));
    private static String completed = "", active = "";
    private static int ticks;
    private static int previousRemoteId = -1;
    private static int previousOwnId = -1;
    private static net.minecraft.client.network.ClientPlayerEntity previousOwnPlayer;
    private static boolean holdingBlock;
    private static int blockAttempts;
    private static String lastScreen = "";
    private static boolean joinRequested;
    private static int readyTitleTicks;
    private static int joinedTicks;
    private static boolean joinReady;
    private static boolean disconnectedReported;
    private static String performancePhase = "";
    private static long nextPerformanceSample;
    private static int performanceSamples;
    private static final StringBuilder performanceCsv = new StringBuilder();
    private static Object field(Class<?> owner, String name) throws Exception {
        Field f = owner.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(null);
    }
    private static Object member(Object record, String name) throws Exception {
        Method m = record.getClass().getDeclaredMethod(name);
        m.setAccessible(true);
        return m.invoke(record);
    }
    private static int percent(Object value) {
        return Math.round(((Number)value).floatValue() * 100);
    }
    public static void register() {
        System.out.println("CMOBS_POSTURE_CLIENT_PROBE_INIT");
        ClientTickEvents.END_CLIENT_TICK.register(PostureClientProbe::tick);
    }
    private static void tick(MinecraftClient client) {
        String screen = client.currentScreen == null ? "none" : client.currentScreen.getClass().getName();
        if (!screen.equals(lastScreen)) {
            System.out.println("CMOBS_POSTURE_SCREEN " + screen + " connected=" + (client.player != null));
            lastScreen = screen;
        }
        if (client.player == null || client.world == null) {
            joinedTicks = 0;
            if (joinRequested && client.currentScreen instanceof DisconnectedScreen && !disconnectedReported) {
                disconnectedReported = true;
                try {
                    Files.writeString(COORD.resolve(client.getSession().getUsername() + ".disconnected"),
                            client.currentScreen.getTitle().getString());
                } catch (Exception e) {
                    throw new IllegalStateException("Could not report fixture disconnect", e);
                }
                System.out.println("CMOBS_POSTURE_DISCONNECTED " + client.getSession().getUsername());
            }
            if (!joinRequested && client.currentScreen instanceof TitleScreen && client.getOverlay() == null) {
                if (++readyTitleTicks >= 20) {
                    String address = System.getProperty("cmobs.ci.multiplayer");
                    if (address == null || !address.matches("127\\.0\\.0\\.1:[0-9]{1,5}"))
                        throw new IllegalStateException("Missing isolated loopback fixture address");
                    ClientSmoke.checkRenderer();
                    joinRequested = true;
                    System.out.println("CMOBS_POSTURE_CONNECT_REQUEST " + address);
                    ConnectScreen.connect(client.currentScreen, client, ServerAddress.parse(address),
                            new ServerInfo("CMobs CI", address, false), false);
                }
            } else if (!joinRequested) readyTitleTicks = 0;
            return;
        }
        try {
            String me = client.player.getName().getString();
            // A server-side join log precedes recipe synchronization. Require
            // stable in-world ticks before starting the other graphical client.
            if (!joinReady && client.getOverlay() == null && client.currentScreen == null
                    && client.getNetworkHandler() != null && client.player.isAlive()) {
                if (++joinedTicks >= 20) {
                    Files.writeString(COORD.resolve(me + ".joined"), "world ready");
                    joinReady = true;
                    System.out.println("CMOBS_POSTURE_WORLD_READY " + me);
                }
            } else if (!joinReady) joinedTicks = 0;
            Path phaseFile = COORD.resolve("phase.txt");
            String phase = Files.exists(phaseFile) ? Files.readString(phaseFile).trim() : "";
            // Hold actual client input until the server has observed the hit.
            if (phase.equals("hold-block") && me.equals("CMobsB")) {
                if (!holdingBlock) {
                    holdingBlock = true;
                    blockAttempts = 0;
                    if (client.currentScreen != null) client.setScreen(null);
                }
                client.options.useKey.setPressed(true);
                if (!client.player.isUsingItem() && client.player.getOffHandStack().isOf(Items.SHIELD)
                        && client.interactionManager != null && blockAttempts++ % 5 == 0) {
                    client.interactionManager.interactItem(client.player, Hand.OFF_HAND);
                }
                if (client.player.isUsingItem() && client.player.getItemUseTime() >= 10
                        && !Files.exists(COORD.resolve("hold-block-" + me + ".ok"))) {
                    Files.writeString(COORD.resolve("hold-block-" + me + ".ok"), "shield held");
                }
                return;
            }
            if (holdingBlock) {
                holdingBlock = false;
                client.options.useKey.setPressed(false);
                if (client.player.isUsingItem() && client.interactionManager != null)
                    client.interactionManager.stopUsingItem(client.player);
                Files.writeString(COORD.resolve("block-released-" + me + ".ok"), "released");
            }
            if (phase.equals("stop")) { client.scheduleStop(); return; }
            if (phase.startsWith("ftb-spell-")) {
                if (!me.equals("CMobsA") || phase.equals(completed)) return;
                String expected=phase.split("-")[2];
                var peer=client.world.getPlayers().stream().filter(p->p.getName().getString().equals("CMobsB")).findFirst().orElse(null);
                if (peer == null) return;
                Class<?> helper=Class.forName("net.spell_engine.utils.TargetHelper");
                Object relation=helper.getMethod("getRelation",net.minecraft.entity.LivingEntity.class,net.minecraft.entity.Entity.class)
                    .invoke(null,client.player,peer);
                if (!((Enum<?>)relation).name().equals(expected)) return;
                Files.writeString(COORD.resolve(phase+"-CMobsA.ok"),expected);
                completed=phase;
                return;
            }
            if (phase.startsWith("performance-") && !phase.contains("|")) {
                if (phase.equals(completed)) return;
                if (client.getNetworkHandler() == null || client.getOverlay() != null
                        || client.world.getPlayers().size() < 2 || !client.player.isAlive()) return;
                long now = System.nanoTime();
                if (!phase.equals(performancePhase)) {
                    performancePhase = phase;
                    performanceSamples = 0;
                    nextPerformanceSample = now + 2_000_000_000L;
                    performanceCsv.setLength(0);
                    performanceCsv.append("sample,fps,packets_sent_per_second,packets_received_per_second,heap_used_bytes,heap_committed_bytes,framebuffer_width,framebuffer_height\n");
                }
                if (now < nextPerformanceSample) return;
                var connection = client.getNetworkHandler().getConnection();
                Runtime runtime = Runtime.getRuntime();
                performanceCsv.append(++performanceSamples).append(',')
                        .append(client.getCurrentFps()).append(',')
                        .append(connection.getAveragePacketsSent()).append(',')
                        .append(connection.getAveragePacketsReceived()).append(',')
                        .append(runtime.totalMemory() - runtime.freeMemory()).append(',')
                        .append(runtime.totalMemory()).append(',')
                        .append(client.getWindow().getFramebufferWidth()).append(',')
                        .append(client.getWindow().getFramebufferHeight()).append('\n');
                nextPerformanceSample = now + 1_000_000_000L;
                if (performanceSamples == 10) {
                    Files.writeString(COORD.resolve(phase + "-" + me + ".csv"), performanceCsv.toString());
                    Files.writeString(COORD.resolve(phase + "-" + me + ".ok"), "10 samples");
                    completed = phase;
                }
                return;
            }
            if (phase.startsWith("combo-check-") && me.equals("CMobsA") && !phase.equals(completed)) {
                int expected = Integer.parseInt(phase.substring("combo-check-".length()).split("-")[0]);
                Class<?> hud = Class.forName(PREFIX + "ComboHudOverlay");
                if ((int)field(hud, "combo") == expected) {
                    Files.writeString(COORD.resolve(phase + "-" + me + ".ok"), "combo=" + expected);
                    completed = phase;
                }
                return;
            }
            if (phase.startsWith("miss-packet") && !phase.equals(completed)) {
                if (me.equals("CMobsA")) {
                    Identifier channel = new Identifier("cmobs", "failed_attack");
                    if (!ClientPlayNetworking.canSend(channel)) throw new IllegalStateException("Missing failed attack channel");
                    ClientPlayNetworking.send(channel, PacketByteBufs.empty());
                }
                Files.writeString(COORD.resolve(phase + "-" + me + ".ok"), "sent");
                completed = phase;
                return;
            }
            if ((phase.equals("tracking-away") || phase.equals("dimension-away")) && me.equals("CMobsA")) {
                if (previousRemoteId < 0) throw new IllegalStateException("No previously tracked posture target");
                boolean remoteLoaded = client.world.getPlayers().stream()
                        .anyMatch(p -> p.getName().getString().equals("CMobsB"));
                Class<?> overhead = Class.forName(PREFIX + "MobPostureBarRenderer");
                boolean stale = ((Map<?,?>)field(overhead, "POSTURE_STATES")).containsKey(previousRemoteId);
                boolean correctDimension = !phase.equals("dimension-away") || client.world.getRegistryKey().getValue().toString().equals("minecraft:the_nether");
                if (correctDimension && !remoteLoaded && !stale && !phase.equals(completed)) {
                    Files.writeString(COORD.resolve(phase + "-" + me + ".ok"), "old entity unloaded and cache cleared");
                    completed = phase;
                }
                return;
            }
            if (phase.equals("respawn-wait") && me.equals("CMobsB")) {
                if (client.player.isAlive() && previousOwnPlayer != null && previousOwnPlayer != client.player
                        && client.getOverlay() == null && !phase.equals(completed)) {
                    Class<?> hud = Class.forName(PREFIX + "PostureHudOverlay");
                    Class<?> overhead = Class.forName(PREFIX + "MobPostureBarRenderer");
                    if ((boolean)field(hud, "showPosture") || ((Map<?,?>)field(overhead, "POSTURE_STATES")).containsKey(previousOwnId)) return;
                    Files.writeString(COORD.resolve(phase + "-" + me + ".ok"), "new player instance and cleared posture");
                    completed = phase;
                }
                return;
            }
            if (client.world.getPlayers().size() < 2) return;
            if (!client.player.isAlive()) throw new IllegalStateException("Unexpected fixture player death: " + me);
            if (!Files.exists(COORD.resolve(me + ".ready"))) Files.writeString(COORD.resolve(me + ".ready"), "ready");
            if (phase.equals(completed)) return;
            String[] args = phase.split("\\|");
            if (args.length != 8) return;
            String label = args[0], targetName = args[1], view = args[6];
            int expected = Integer.parseInt(args[2]);
            boolean visible = Boolean.parseBoolean(args[3]), staggered = Boolean.parseBoolean(args[4]);
            boolean selfBar = Boolean.parseBoolean(args[5]);
            boolean owner = me.equals(targetName);
            boolean remoteBar = Boolean.parseBoolean(args[7]);
            if (!phase.equals(active)) {
                active = phase;
                ticks = 0;
                if (client.currentScreen != null) client.setScreen(null);
                client.options.setPerspective(switch (view) {
                    case "front" -> Perspective.THIRD_PERSON_FRONT;
                    case "back", "inventory" -> Perspective.THIRD_PERSON_BACK;
                    default -> Perspective.FIRST_PERSON;
                });
                if (view.equals("inventory")) client.setScreen(new InventoryScreen(client.player));
            }
            if (++ticks < 12 || client.getOverlay() != null) return;
            PlayerEntity target = client.world.getPlayers().stream()
                    .filter(p -> p.getName().getString().equals(targetName)).findFirst().orElse(null);
            if (target == null) return;
            if (!owner) previousRemoteId = target.getId();
            else { previousOwnId = client.player.getId(); previousOwnPlayer = client.player; }
            Class<?> overhead = Class.forName(PREFIX + "MobPostureBarRenderer");
            Object state = ((Map<?,?>)field(overhead, "POSTURE_STATES")).get(target.getId());
            boolean wantOverhead = visible && (owner ? selfBar : remoteBar);
            if (ticks % 60 == 0) {
                System.out.println("CMOBS_POSTURE_PHASE_DIAGNOSTIC " + label + " " + me
                        + " alive=" + client.player.isAlive() + " expected=" + expected
                        + " overhead=" + state + " wantOverhead=" + wantOverhead
                        + " screen=" + client.currentScreen);
            }
            if ((state != null) != wantOverhead) return;
            if (state != null) {
                if (percent(member(state, "fraction")) != expected ||
                        (boolean)member(state, "staggered") != staggered ||
                        percent(member(state, "staggerDamageFraction")) != (staggered ? 100 : 0)) return;
            }
            if (owner) {
                Class<?> hud = Class.forName(PREFIX + "PostureHudOverlay");
                if ((boolean)field(hud, "showPosture") != visible) return;
                if (visible && percent(field(hud, "postureFraction")) != expected) return;
            }
            try (NativeImage image = ScreenshotRecorder.takeScreenshot(client.getFramebuffer())) {
                image.writeTo(COORD.resolve(label + "-" + me + ".png"));
            }
            Files.writeString(COORD.resolve(label + "-" + me + ".ok"),
                    "owner=" + owner + " expected=" + expected + " overhead=" + (state != null)
                    + " staggered=" + staggered + " view=" + view);
            System.out.println("CMOBS_POSTURE_CLIENT_PHASE_OK " + label + " " + me);
            completed = phase;
        } catch (Exception e) { throw new IllegalStateException("Posture client probe failed", e); }
    }
}
